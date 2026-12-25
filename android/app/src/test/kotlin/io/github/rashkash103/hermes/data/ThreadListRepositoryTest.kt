package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.RpcException
import io.github.rashkash103.hermes.core.rpc.GatewayJson
import io.github.rashkash103.hermes.core.rpc.string
import io.github.rashkash103.hermes.ui.threads.relativeTime
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThreadListRepositoryTest {
  // Picker rows as session.list returns them (docs/spikes/protocol.md §2.5).
  private val page = """{"scope":"stored","next_cursor":"c2","sessions":[
    {"session_id":"s1","id":"s1","title":"Garden","source":"gui","started_at":100.0,"message_count":4,"running":false,
     "preview":"plan the beds","last_reply":"Here is a plan.","last_active_at":200.0,"pinned":false},
    {"session_id":"dm","id":"dm","title":null,"source":"matrix","started_at":50.0,"message_count":9,"running":true,
     "preview":"morning","last_reply":"On it.","last_active_at":300.0},
    {"session_id":"s3","id":"s3","title":null,"source":"cli","started_at":10.0,"message_count":1,"running":false,
     "preview":"","last_reply":""}]}"""

  private fun gateway() = ThreadRepositoryTest.FakeGateway().apply {
    handlers["session.list"] = { GatewayJson.parseToJsonElement(page) }
  }

  @Test
  fun pinsMainAndAsksForPickerRows() = runTest {
    val g = gateway()
    val result = ThreadListRepository(g) { "dm" }.load()
    assertEquals("dm", result.main?.id)
    assertTrue(result.main!!.running)
    assertEquals(listOf("s1", "s3"), result.threads.map { it.id })
    assertEquals("c2", result.nextCursor)
    val params = g.calls.first { it.first == "session.list" }.second
    assertEquals("stored", params.string("scope"))
    assertTrue(params["picker"]!!.jsonPrimitive.boolean)
    assertEquals(ThreadListRepository.PAGE, params["limit"]!!.jsonPrimitive.int)
    assertNull(params["query"])
  }

  @Test
  fun hiddenAndUnreadComeFromThePlugin() = runTest {
    val g = gateway().apply {
      handlers[ThreadListRepository.FLAGS_METHOD] = {
        GatewayJson.parseToJsonElement("""{"flags":{"s1":{"hidden":true,"unread":false},"dm":{"hidden":false,"unread":true}}}""")
      }
    }
    val repo = ThreadListRepository(g) { "dm" }
    val result = repo.load()
    assertTrue(result.threads.single { it.id == "s1" }.hidden)
    assertFalse(result.threads.single { it.id == "s3" }.hidden)
    assertTrue(result.main!!.unread)
    val list = g.calls.single { it.first == "session.list" }.second
    assertTrue(list["include_hidden"]!!.jsonPrimitive.boolean)
    val asked = g.calls.single { it.first == ThreadListRepository.FLAGS_METHOD }.second
    assertEquals(listOf("dm", "s1", "s3"), asked["session_ids"]!!.jsonArray.map { it.jsonPrimitive.content }.sorted())
    assertTrue(repo.flagsAvailable)
  }

  @Test
  fun aHiddenThreadHermesIsWorkingOnStaysInTheHiddenSection() = runTest {
    // Open, it's out of the stored listing; hidden, it's out of the tree. The live list has it.
    val g = gateway().apply {
      handlers["projects.tree"] = { GatewayJson.parseToJsonElement("""{"projects":[]}""") }
      handlers["session.active_list"] = {
        GatewayJson.parseToJsonElement(
          """{"sessions":[
          {"id":"rel","title":"Releases","preview":"track new movies","status":"working","message_count":12,"last_active":400.0,"source":"gui","current":false,"model":"m","session_key":"k","started_at":1.0},
          {"id":"open","title":"Shown","preview":"","status":"idle","message_count":3,"last_active":390.0,"source":"gui","current":false,"model":"m","session_key":"k2","started_at":1.0},
          {"id":"s1","title":"Garden","preview":"","status":"idle","message_count":4,"last_active":200.0,"source":"gui","current":false,"model":"m","session_key":"k3","started_at":1.0}]}""",
        )
      }
      handlers[ThreadListRepository.FLAGS_METHOD] = {
        GatewayJson.parseToJsonElement("""{"flags":{"rel":{"hidden":true,"unread":false},"open":{"hidden":false,"unread":false}}}""")
      }
    }
    val result = ThreadListRepository(g) { "dm" }.load()
    val rel = result.threads.single { it.id == "rel" }
    assertTrue(rel.hidden)
    assertTrue(rel.running)
    assertEquals("Releases", rel.title)
    // One that isn't hidden is the tree's to list; one listed already isn't listed twice.
    assertFalse(result.threads.any { it.id == "open" })
    assertEquals(1, result.threads.count { it.id == "s1" })
  }

  @Test
  fun aFailedFlagsLookupKeepsTheLastAnswer() = runTest {
    var fail = false
    val g = gateway().apply {
      handlers[ThreadListRepository.FLAGS_METHOD] = {
        if (fail) throw RpcException(-32000, "timed out", null)
        GatewayJson.parseToJsonElement("""{"flags":{"s1":{"hidden":true,"unread":false}}}""")
      }
    }
    val repo = ThreadListRepository(g) { "dm" }
    assertTrue(repo.load().threads.single { it.id == "s1" }.hidden)
    fail = true
    assertTrue(repo.load().threads.single { it.id == "s1" }.hidden)
  }

  @Test
  fun aTemporaryThreadIsListedNowhere() = runTest {
    val g = gateway().apply {
      handlers[ThreadListRepository.FLAGS_METHOD] = {
        GatewayJson.parseToJsonElement("""{"flags":{"s1":{"hidden":false,"unread":false,"temporary":true}}}""")
      }
    }
    val repo = ThreadListRepository(g) { "dm" }
    assertTrue(repo.load().threads.none { it.id == "s1" })
    assertTrue(repo.load("s").threads.none { it.id == "s1" })
  }

  @Test
  fun everyRowSaysHermesOwnLastReply() = runTest {
    // An open hidden thread (live list, no reply) and an open one from the tree (no reply) take
    // Hermes' reply from the plugin; a listed row's own reply stays as Hermes gave it.
    val g = gateway().apply {
      handlers["projects.tree"] = {
        GatewayJson.parseToJsonElement("""{"projects":[{"shelfSessions":[{"id":"tree","title":"Tree","preview":"x","message_count":2,"last_active":250.0}]}]}""")
      }
      handlers["session.active_list"] = {
        GatewayJson.parseToJsonElement("""{"sessions":[{"id":"rel","title":"Releases","preview":"","status":"idle","message_count":12,"last_active":400.0,"source":"gui"}]}""")
      }
      handlers[ThreadListRepository.FLAGS_METHOD] = {
        GatewayJson.parseToJsonElement(
          """{"flags":{"rel":{"hidden":true,"unread":false,"reply":"Tracking Dune."},"tree":{"hidden":false,"unread":false,"reply":"From the tree."},
          "s1":{"hidden":false,"unread":false,"reply":"Here is a plan."}}}""",
        )
      }
    }
    val result = ThreadListRepository(g) { "dm" }.load()
    assertEquals("Tracking Dune.", result.threads.single { it.id == "rel" }.lastReply)
    assertEquals("From the tree.", result.threads.single { it.id == "tree" }.lastReply)
    assertEquals("Here is a plan.", result.threads.single { it.id == "s1" }.lastReply)
  }

  @Test
  fun aHiddenThreadHermesListsOnlySometimesStaysListed() = runTest {
    // Hermes' Bot Chat: hidden by Hermes, open in it, so the stored listing and the tree leave it
    // out, and the live list only sometimes has it.
    var live = """{"sessions":[{"id":"bot","title":"Bot Chat","preview":"","status":"idle","message_count":5,"last_active":400.0,"source":"api_server"}]}"""
    var botFlags = """"bot":{"hidden":true,"unread":false,"reply":"Queued the digest."}"""
    val g = gateway().apply {
      handlers["projects.tree"] = { GatewayJson.parseToJsonElement("""{"projects":[]}""") }
      handlers["session.active_list"] = { GatewayJson.parseToJsonElement(live) }
      handlers[ThreadListRepository.FLAGS_METHOD] = { GatewayJson.parseToJsonElement("""{"flags":{$botFlags}}""") }
    }
    val repo = ThreadListRepository(g) { "dm" }
    assertTrue(repo.load().threads.single { it.id == "bot" }.hidden)

    live = """{"sessions":[]}"""
    val again = repo.load().threads.single { it.id == "bot" }
    assertTrue(again.hidden)
    assertEquals("Bot Chat", again.title)
    assertEquals("Queued the digest.", again.lastReply)

    // Archived, or gone from Hermes, it goes.
    botFlags = """"bot":{"hidden":true,"unread":false,"archived":true}"""
    assertFalse(repo.load().threads.any { it.id == "bot" })
    botFlags = """"x":{"hidden":false,"unread":false}"""
    assertFalse(repo.load().threads.any { it.id == "bot" })
  }

  @Test
  fun withoutThePluginHermesLeavesHiddenThreadsOut() = runTest {
    val g = gateway() // no thread_flags: Hermes answers "unknown method"
    val repo = ThreadListRepository(g) { "dm" }
    assertEquals(listOf("s1", "s3"), repo.load().threads.map { it.id })
    val lists = g.calls.filter { it.first == "session.list" }.map { it.second }
    assertEquals(listOf(true, false), lists.map { it["include_hidden"] != null })
    assertFalse(repo.flagsAvailable)
    // From then on it asks Hermes to leave them out straight away.
    repo.load()
    assertNull(g.calls.last { it.first == "session.list" }.second["include_hidden"])
    assertEquals(1, g.calls.count { it.first == ThreadListRepository.FLAGS_METHOD })
  }

  @Test
  fun anOlderBridgeThatRefusesHiddenThreadsStillLists() = runTest {
    val g = gateway().apply {
      handlers["session.list"] = { p ->
        if (p["include_hidden"] != null) {
          throw io.github.rashkash103.hermes.core.rpc.RpcException(4003, "invalid_params", GatewayJson.parseToJsonElement("""{"reason":"invalid_params"}""").jsonObject)
        }
        GatewayJson.parseToJsonElement(page)
      }
    }
    val repo = ThreadListRepository(g) { "dm" }
    assertEquals(listOf("s1", "s3"), repo.load().threads.map { it.id })
    assertFalse(repo.flagsAvailable)
  }

  @Test
  fun pinnedThreadsComeFirstInTheirOwnOrder() {
    fun t(id: String, at: Double, pinned: Boolean = false) = ThreadSummary(id, id, "", "", at, running = false, source = "gui", pinned = pinned)
    val listed = listOf(t("a", 5.0), t("b", 4.0, pinned = true), t("c", 3.0))
    // The tree adds a pinned thread the stored list left out (it's open somewhere).
    val tree = listOf(t("d", 1.0, pinned = true), t("a", 5.0))
    assertEquals(listOf("b", "d", "a", "c"), ThreadListRepository.merge(listed, tree).map { it.id })
    // Hermes' rows say whether they're pinned.
    val rows = ThreadListRepository.parse(GatewayJson.parseToJsonElement(page.replace("\"pinned\":false", "\"pinned\":true")) as kotlinx.serialization.json.JsonObject)
    assertEquals(listOf(true, false, false), rows.map { it.pinned })
  }

  @Test
  fun mainOutsideThePageStillShows() = runTest {
    val result = ThreadListRepository(gateway()) { "older" }.load()
    assertEquals("older", result.main?.id)
    assertEquals(3, result.threads.size)
  }

  @Test
  fun aFailedMainLookupKeepsTheLastAnswer() = runTest {
    var fail = false
    val repo = ThreadListRepository(gateway()) { if (fail) error("timed out") else "dm" }
    assertEquals("dm", repo.load().main?.id)
    fail = true
    val again = repo.load()
    assertEquals("dm", again.main?.id)
    assertEquals(listOf("s1", "s3"), again.threads.map { it.id })
  }

  @Test
  fun anEmptyOpenSessionIsNotListed() = runTest {
    val g = gateway().apply {
      handlers["projects.tree"] = {
        GatewayJson.parseToJsonElement(
          """{"projects":[{"previewSessions":[{"id":"e1","source":"tui","title":null,"preview":"","last_active":900.0},
            {"id":"t1","source":"gui","title":"Open elsewhere","last_active":360.0}]}]}""",
        )
      }
    }
    assertEquals(listOf("t1", "s1", "s3"), ThreadListRepository(g) { "dm" }.load().threads.map { it.id })
  }

  @Test
  fun aThreadLeftBeforeAnythingWasSentIsNotListed() = runTest {
    val g = ThreadRepositoryTest.FakeGateway().apply {
      handlers["session.list"] = {
        GatewayJson.parseToJsonElement(
          """{"sessions":[{"id":"c1","session_id":"c1","title":"","source":"tui","started_at":5.0,"message_count":0,"running":false},
            {"session_id":"s1","title":"Garden","source":"gui","message_count":2,"preview":"plan","last_reply":"ok"}]}""",
        )
      }
    }
    assertEquals(listOf("s1"), ThreadListRepository(g) { null }.load().threads.map { it.id })
  }

  @Test
  fun aThreadOpenedHereKeepsItsReplyWhenOnlyTheTreeHasIt() = runTest {
    var listed = page
    val g = gateway().apply {
      handlers["session.list"] = { GatewayJson.parseToJsonElement(listed) }
      handlers["projects.tree"] = {
        GatewayJson.parseToJsonElement(
          """{"projects":[{"previewSessions":[{"id":"s1","source":"gui","title":"Garden","preview":"plan the beds","message_count":4,"last_active":200.0}]}]}""",
        )
      }
    }
    val repo = ThreadListRepository(g) { "dm" }
    assertEquals("Here is a plan.", repo.load().threads.first { it.id == "s1" }.lastReply)
    // Opened on this phone: session.list leaves it out while it's open, the tree still has it.
    listed = page.replace("\"session_id\":\"s1\",\"id\":\"s1\"", "\"session_id\":\"gone\",\"id\":\"gone\"")
    assertEquals("Here is a plan.", repo.load().threads.first { it.id == "s1" }.lastReply)
  }

  @Test
  fun mainLookupFailureLeavesTheList() = runTest {
    val result = ThreadListRepository(gateway()) { error("bridge down") }.load()
    assertNull(result.main)
    assertEquals(3, result.threads.size)
  }

  @Test
  fun searchSendsTheQueryAndDoesNotPin() = runTest {
    val g = gateway()
    val result = ThreadListRepository(g) { "dm" }.load(query = "  plan ")
    assertNull(result.main)
    assertEquals(3, result.threads.size)
    assertEquals(JsonPrimitive("plan"), g.calls.first { it.first == "session.list" }.second["query"])
  }

  @Test
  fun nextPageSendsTheCursor() = runTest {
    val g = gateway()
    ThreadListRepository(g) { "dm" }.load(cursor = "c2")
    assertEquals(JsonPrimitive("c2"), g.calls.first { it.first == "session.list" }.second["cursor"])
  }

  @Test
  fun silentAutomatedRunsAreLeftOut() = runTest {
    val rows = """{"sessions":[
      {"session_id":"c1","source":"cron","title":"Release tracker","last_reply":"[SILENT]","last_active_at":400.0},
      {"session_id":"c2","source":"cron","title":"Heads-up","last_reply":"Early meetings tomorrow: 10:00","last_active_at":390.0},
      {"session_id":"w1","source":"webhook","title":"Deploy hook","last_reply":"[SILENT] nothing new","last_active_at":380.0},
      {"session_id":"u1","source":"gui","title":"Mine","last_reply":"[SILENT]","last_active_at":370.0}]}"""
    val g = ThreadRepositoryTest.FakeGateway().apply {
      handlers["session.list"] = { GatewayJson.parseToJsonElement(rows) }
      // The tree's rows carry no reply: an automated one there is left to the list.
      handlers["projects.tree"] = {
        GatewayJson.parseToJsonElement(
          """{"projects":[{"previewSessions":[{"id":"c9","source":"cron","title":"Old run","last_active":500.0},
            {"id":"t1","source":"gui","title":"Open elsewhere","last_active":360.0}]}]}""",
        )
      }
    }
    val result = ThreadListRepository(g) { null }.load()
    // Scheduled runs go under Routines; a person's thread that says [SILENT] is just a reply.
    assertEquals(listOf("u1", "t1"), result.threads.map { it.id })
    // The Routines row shows the newest run with something to say.
    assertEquals("c2", result.routine?.id)
    // A search finds runs too, but not the silent ones.
    val found = ThreadListRepository(g) { null }.load(query = "x").threads.map { it.id }
    assertEquals(listOf("c2", "u1"), found)
  }

  @Test
  fun withOnlySilentRunsTheRoutinesRowShowsTheNewest() = runTest {
    val g = ThreadRepositoryTest.FakeGateway().apply {
      handlers["session.list"] = {
        GatewayJson.parseToJsonElement(
          """{"sessions":[{"session_id":"c1","source":"cron","last_reply":"[SILENT]","last_active_at":9.0},
            {"session_id":"c0","source":"cron","last_reply":"NO_REPLY","last_active_at":8.0},
            {"session_id":"m","source":"gui","title":"Mine","last_reply":"ok","last_active_at":7.0}]}""",
        )
      }
    }
    val page = ThreadListRepository(g) { null }.load()
    assertEquals("c1", page.routine?.id)
    assertEquals(listOf("m"), page.threads.map { it.id })
  }

  @Test
  fun aPageOfOnlySilentRunsReadsOn() = runTest {
    val g = ThreadRepositoryTest.FakeGateway().apply {
      handlers["session.list"] = { params ->
        GatewayJson.parseToJsonElement(
          if (params.string("cursor") == "p2") {
            """{"sessions":[{"session_id":"a","source":"gui","title":"Kept","last_reply":"Hi"}]}"""
          } else {
            """{"next_cursor":"p2","sessions":[{"session_id":"c","source":"cron","last_reply":"[SILENT]"}]}"""
          },
        )
      }
    }
    val result = ThreadListRepository(g) { null }.load(cursor = "p1")
    assertEquals(listOf("a"), result.threads.map { it.id })
    assertNull(result.nextCursor)
  }

  @Test
  fun labels() = runTest {
    val rows = ThreadListRepository(gateway()) { null }.load().threads
    assertEquals(listOf("Garden", "morning", "Untitled thread"), rows.map { it.label })
    assertEquals(200.0, rows[0].lastActive)
    assertEquals(10.0, rows[2].lastActive) // falls back to started_at
  }

  @Test
  fun relativeTimes() {
    val now = Instant.parse("2026-12-18T12:00:00Z")
    fun at(s: String) = Instant.parse(s).epochSecond.toDouble()
    val utc = ZoneOffset.UTC
    assertEquals("now", relativeTime(at("2026-12-18T11:59:30Z"), now, utc))
    assertEquals("12m", relativeTime(at("2026-12-18T11:48:00Z"), now, utc))
    assertEquals("3h", relativeTime(at("2026-12-18T09:00:00Z"), now, utc))
    assertEquals("Tue", relativeTime(at("2026-12-15T09:00:00Z"), now, utc))
    assertTrue(relativeTime(at("2026-11-02T09:00:00Z"), now, utc).let { it.contains("Nov") && !it.contains("2026") })
  }

  @Test
  fun treeAddsThreadsTheStoredListLeavesOut() = runTest {
    // Real Hermes v1.0.7 after an unclean restart: the stored list is empty, the tree still has them.
    val g = ThreadRepositoryTest.FakeGateway().apply {
      handlers["session.list"] = { GatewayJson.parseToJsonElement("""{"scope":"stored","next_cursor":null,"sessions":[
        {"session_id":"s1","title":"Garden","last_reply":"Here is a plan.","last_active_at":200.0,"running":true}]}""") }
      handlers["projects.tree"] = { GatewayJson.parseToJsonElement("""{"projects":[
        {"id":"p_g","label":"Garden","previewSessions":[{"id":"s1","title":"Garden","last_active":200.0},{"id":"s4","title":"Hello","last_active":400.0}]},
        {"id":"/src/app","label":"app","isAuto":true,"previewSessions":[{"id":"s5","title":"Fix the build","last_active":150.0}]},
        {"id":"__no_project__","label":"Home","isNoProject":true,"previewSessions":[{"id":"s6","preview":"Run rm","last_active":300.0}]}]}""") }
    }
    val result = ThreadListRepository(g) { null }.load()
    assertEquals(listOf("s4", "s6", "s1", "s5"), result.threads.map { it.id })
    // The listed row wins: it knows the last reply and that it's running.
    assertTrue(result.threads.single { it.id == "s1" }.running)
    assertEquals(ThreadListRepository.PAGE, g.calls.last { it.first == "projects.tree" }.second["preview_limit"]!!.jsonPrimitive.int)

    // Search and later pages are session.list's alone.
    ThreadListRepository(g) { null }.load(query = "garden")
    ThreadListRepository(g) { null }.load(cursor = "c2")
    assertEquals(1, g.calls.count { it.first == "projects.tree" })
  }
}
