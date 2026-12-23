package io.github.rashkash103.hermes.ui.threads

import io.github.rashkash103.hermes.core.rpc.GatewayEvent
import io.github.rashkash103.hermes.core.rpc.GatewayJson
import io.github.rashkash103.hermes.data.FolderRepository
import io.github.rashkash103.hermes.data.ThreadActivity
import io.github.rashkash103.hermes.data.ThreadListRepository
import io.github.rashkash103.hermes.data.ThreadRepositoryTest.FakeGateway
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import io.github.rashkash103.hermes.core.rpc.string
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ThreadListViewModelTest {
  private val dispatcher = StandardTestDispatcher()

  @Before fun setUp() = Dispatchers.setMain(dispatcher)

  @After fun tearDown() = Dispatchers.resetMain()

  private fun page(vararg ids: String) = GatewayJson.parseToJsonElement(
    """{"sessions":[${ids.joinToString(",") { """{"session_id":"$it","title":"$it","last_active_at":1}""" }}]}""",
  )

  private fun signal(type: String) = GatewayEvent(type, null, JsonObject(emptyMap()), null, null, null)

  @Test
  fun changeBroadcastsReloadOnceAfterABurst() = runTest(dispatcher) {
    val gw = FakeGateway()
    var ids = arrayOf("a")
    gw.handlers["session.list"] = { page(*ids) }
    val vm = ThreadListViewModel(ThreadListRepository(gw) { null }, gw)
    advanceUntilIdle()
    assertEquals(listOf("a"), vm.state.value.threads.map { it.id })
    val before = gw.calls.count { it.first == "session.list" }

    ids = arrayOf("b", "a")
    repeat(5) { gw.events.emit(signal("sessions.changed")) }
    gw.events.emit(signal("projects.changed"))
    gw.events.emit(signal("cron.changed")) // not a list signal
    advanceTimeBy(200)
    assertEquals(before, gw.calls.count { it.first == "session.list" })
    advanceUntilIdle()
    assertEquals(before + 1, gw.calls.count { it.first == "session.list" })
    assertEquals(listOf("b", "a"), vm.state.value.threads.map { it.id })
  }


  @Test
  fun aThreadMadeTemporaryLeavesTheListAtOnceAndStaysOut() = runTest(dispatcher) {
    val gw = FakeGateway()
    gw.handlers["session.list"] = { page("tmp", "a") }
    val temporaries = io.github.rashkash103.hermes.data.TemporaryThreads()
    val vm = ThreadListViewModel(ThreadListRepository(gw, temporaries = temporaries) { null }, gw)
    advanceUntilIdle()
    assertEquals(listOf("tmp", "a"), vm.state.value.threads.map { it.id })
    temporaries.add("tmp")
    advanceUntilIdle()
    assertEquals(listOf("a"), vm.state.value.threads.map { it.id })
    // A reload whose list still has it, from before Hermes deleted it, and whose flags no longer do.
    gw.events.emit(signal("sessions.changed"))
    advanceUntilIdle()
    assertEquals(listOf("a"), vm.state.value.threads.map { it.id })
  }

  @Test
  fun anOpenThreadShowsWhatItIsDoingThoughTheListCannotSay() = runTest(dispatcher) {
    val gw = FakeGateway()
    var status = "working"
    gw.handlers["session.list"] = { page("a", "b", "c") }
    gw.handlers["session.active_list"] = {
      GatewayJson.parseToJsonElement("""{"sessions":[{"id":"a","status":"$status"},{"id":"b","status":"idle"}]}""")
    }
    val vm = ThreadListViewModel(ThreadListRepository(gw) { null }, gw)
    advanceUntilIdle()
    fun shown() = vm.state.value.run { threads.associate { it.id to activityOf(it) } }
    assertEquals(ThreadActivity.Idle, shown()["a"])

    val watch = launch { vm.watchActivity() }
    advanceTimeBy(100)
    assertEquals(mapOf("a" to ThreadActivity.Working, "b" to ThreadActivity.Idle, "c" to ThreadActivity.Idle), shown())
    status = "waiting"
    advanceTimeBy(5_000)
    assertEquals(ThreadActivity.Waiting, shown()["a"])
    status = "idle"
    gw.events.emit(signal("message.complete"))
    advanceTimeBy(1_000)
    assertEquals(ThreadActivity.Idle, shown()["a"])

    // Off screen, nothing is asked.
    watch.cancel()
    val asked = gw.calls.count { it.first == "session.active_list" }
    advanceTimeBy(60_000)
    assertEquals(asked, gw.calls.count { it.first == "session.active_list" })
  }

  @Test
  fun aThreadOpenHereShowsTheReplyThisPhoneSawLast() = runTest(dispatcher) {
    val dir = java.nio.file.Files.createTempDirectory("threads").toFile()
    try {
      var clock = 1_000L
      fun said(vararg replies: String, running: Boolean = false) = io.github.rashkash103.hermes.data.Transcript(
        "a", items = replies.mapIndexed { i, r -> io.github.rashkash103.hermes.data.TranscriptItem.Assistant("r$i", r, streaming = false) }, running = running,
      )
      val gw = FakeGateway()
      var listed: String? = "First"
      gw.handlers["session.list"] = {
        GatewayJson.parseToJsonElement(if (listed == null) """{"sessions":[]}""" else """{"sessions":[{"session_id":"a","title":"A","last_reply":"$listed","last_active_at":1}]}""")
      }
      gw.handlers["projects.tree"] = {
        GatewayJson.parseToJsonElement("""{"projects":[{"id":"home","previewSessions":[{"id":"a","title":"A","preview":"Hello","last_active":2}]}]}""")
      }
      val cache = io.github.rashkash103.hermes.data.ThreadCache(dir, { clock }, dispatcher)
      val vm = ThreadListViewModel(ThreadListRepository(gw, cache, { clock }) { null }, gw)
      advanceUntilIdle()
      fun row() = vm.state.value.threads.single().lastReply
      assertEquals("First", row())

      // Opened here, it leaves Hermes' list. A reply still being written isn't shown; its end is, at once.
      listed = null
      clock = 2_000
      cache.remember(said("First", "Sec", running = true))
      vm.refresh()
      advanceUntilIdle()
      assertEquals("First", row())
      cache.remember(said("First", "Second"))
      advanceUntilIdle()
      assertEquals("Second", row())
      vm.refresh()
      advanceUntilIdle()
      assertEquals("Second", row())

      // Continued elsewhere: what Hermes lists since is newer than this phone's copy, also once it's open again.
      clock = 3_000
      listed = "Third"
      vm.refresh()
      advanceUntilIdle()
      listed = null
      vm.refresh()
      advanceUntilIdle()
      assertEquals("Third", row())
    } finally {
      dir.deleteRecursively()
    }
  }

  @Test
  fun theLastListShowsAtOnceUntilHermesAnswers() = runTest(dispatcher) {
    val dir = java.nio.file.Files.createTempDirectory("threads").toFile()
    try {
      val gw = FakeGateway()
      gw.handlers["session.list"] = { page("a", "b") }
      val cache = io.github.rashkash103.hermes.data.ThreadCache(dir, disk = dispatcher)
      ThreadListViewModel(ThreadListRepository(gw, cache) { null }, gw)
      advanceUntilIdle()

      // Next launch, offline at first: the saved rows, not an empty list, and none shown as running.
      gw.state.value = io.github.rashkash103.hermes.core.rpc.ConnectionState.Connecting(1)
      gw.connectedCount.value = 0
      gw.handlers["session.list"] = { page("c") }
      val next = ThreadListViewModel(ThreadListRepository(gw, cache) { null }, gw)
      advanceUntilIdle()
      assertEquals(false, next.state.value.loading)
      assertEquals(listOf("a", "b"), next.state.value.threads.map { it.id })
      assertTrue(next.state.value.threads.none { it.running })

      // Connected: Hermes' list replaces them all, even on a refresh that keeps rows scrolled to.
      gw.state.value = io.github.rashkash103.hermes.core.rpc.ConnectionState.Connected
      gw.connectedCount.value = 1
      advanceUntilIdle()
      next.reload()
      advanceUntilIdle()
      assertEquals(listOf("c"), next.state.value.threads.map { it.id })
    } finally {
      dir.deleteRecursively()
    }
  }

  @Test
  fun hiddenThreadsLeaveTheListButSearchStillFindsThem() {
    fun t(id: String) = io.github.rashkash103.hermes.data.ThreadSummary(id, id, "", "", null, false, null)
    val state = ThreadListUiState(threads = listOf(t("a"), t("b"), t("c")), hidden = setOf("b"), loading = false)
    assertEquals(listOf("a", "c"), state.visibleThreads.map { it.id })
    assertEquals(listOf("b"), state.hiddenThreads.map { it.id })
    val searching = state.copy(query = "b")
    assertEquals(listOf("a", "b", "c"), searching.visibleThreads.map { it.id })
    assertEquals(emptyList<String>(), searching.hiddenThreads.map { it.id })
    val inFolder = state.copy(folderId = "f", folderThreads = listOf(t("b"), t("c")))
    assertEquals(listOf("c"), inFolder.visibleThreads.map { it.id })
  }

  @Test
  fun archivingDropsTheThreadAndUndoBringsItBack() = runTest(dispatcher) {
    val gw = FakeGateway()
    val archived = mutableSetOf<String>()
    gw.handlers["session.list"] = { page(*arrayOf("a", "b").filterNot { it in archived }.toTypedArray()) }
    gw.handlers["session.archive"] = { p ->
      val id = p["session_id"].toString().trim('"')
      if (p["archived"].toString() == "true") archived += id else archived -= id
      GatewayJson.parseToJsonElement("{}")
    }
    val vm = ThreadListViewModel(ThreadListRepository(gw) { null }, gw, archive = io.github.rashkash103.hermes.data.ThreadArchive(gw))
    advanceUntilIdle()
    val a = vm.state.value.threads.first { it.id == "a" }

    vm.archiveThread(a)
    // Gone from the list before Hermes answers.
    assertEquals(listOf("b"), vm.state.value.threads.map { it.id })
    advanceUntilIdle()
    assertEquals(a, vm.state.value.archived)
    vm.archivedShown()

    vm.unarchiveThread(a)
    advanceUntilIdle()
    assertEquals(listOf("a", "b"), vm.state.value.threads.map { it.id }.sorted())
  }

  @Test
  fun aRefusedArchivePutsTheThreadBack() = runTest(dispatcher) {
    val gw = FakeGateway()
    gw.handlers["session.list"] = { page("a") }
    gw.handlers["session.archive"] = { throw io.github.rashkash103.hermes.core.rpc.RpcException(5007, "db locked", null) }
    val vm = ThreadListViewModel(ThreadListRepository(gw) { null }, gw, archive = io.github.rashkash103.hermes.data.ThreadArchive(gw))
    advanceUntilIdle()
    vm.archiveThread(vm.state.value.threads.single())
    advanceUntilIdle()
    assertEquals(listOf("a"), vm.state.value.threads.map { it.id })
    assertEquals(null, vm.state.value.archived)
    assertEquals(true, vm.state.value.error != null)
  }

  @Test
  fun foldersFilterTheListAndMovingSaysWhere() = runTest(dispatcher) {
    val gw = FakeGateway()
    gw.handlers["session.list"] = { page("a", "b") }
    gw.handlers["projects.tree"] = {
      GatewayJson.parseToJsonElement("""{"projects":[{"id":"p_1","label":"Work","sessionCount":1,"sessionIds":["a"]}]}""")
    }
    gw.handlers["projects.project_sessions"] = {
      GatewayJson.parseToJsonElement("""{"project":{"id":"p_1","label":"Work","repos":[{"id":"r","label":"r","groups":[{"id":"m","label":"m","sessions":[{"id":"a","title":"a","last_active":1}]}]}]}}""")
    }
    gw.handlers["session.resume"] = { GatewayJson.parseToJsonElement("""{"revision":1,"execution_generation":1,"subscription_id":"s"}""") }
    gw.handlers["session.mutate"] = { GatewayJson.parseToJsonElement("""{"applied":true}""") }
    gw.handlers["session.detach"] = { GatewayJson.parseToJsonElement("{}") }
    val vm = ThreadListViewModel(ThreadListRepository(gw) { null }, gw, null, FolderRepository(gw))
    advanceUntilIdle()
    assertEquals(listOf("Work"), vm.state.value.folders.map { it.name })
    assertEquals(listOf("a", "b"), vm.state.value.visibleThreads.map { it.id })

    vm.selectFolder("p_1")
    advanceUntilIdle()
    assertEquals(listOf("a"), vm.state.value.visibleThreads.map { it.id })

    vm.moveThread("b", "p_1")
    advanceUntilIdle()
    assertEquals("Moved to Work", vm.state.value.notice)
    vm.moveThread("b", null)
    advanceUntilIdle()
    assertEquals("Took it out of its folder", vm.state.value.notice)
  }

  @Test
  fun hidingAndUnreadAreHermesFlagsAndOldHidesMoveThere() = runTest(dispatcher) {
    val dir = java.nio.file.Files.createTempDirectory("hide").toFile()
    val disk = kotlinx.coroutines.CoroutineScope(Dispatchers.IO + kotlinx.coroutines.SupervisorJob())
    try {
      val settings = io.github.rashkash103.hermes.data.SettingsStore(
        androidx.datastore.preferences.core.PreferenceDataStoreFactory.create(scope = disk) { dir.resolve("s.preferences_pb") },
      )
      // Hidden on this phone, the old way, before Hermes kept the flag.
      kotlinx.coroutines.runBlocking { settings.setHidden("b", true) }
      val hermesHidden = mutableSetOf<String>()
      val gw = FakeGateway()
      gw.handlers["session.list"] = { page("a", "b", "c") }
      gw.handlers[ThreadListRepository.FLAGS_METHOD] = { p ->
        val ids = p["session_ids"]!!.jsonArray.map { it.jsonPrimitive.content }
        GatewayJson.parseToJsonElement(
          """{"flags":{${ids.joinToString(",") { """"$it":{"hidden":${it in hermesHidden},"unread":${it == "c"}}""" }}}}""",
        )
      }
      gw.handlers["session.resume"] = { GatewayJson.parseToJsonElement("""{"revision":1,"execution_generation":1,"subscription_id":"s"}""") }
      gw.handlers["session.detach"] = { GatewayJson.parseToJsonElement("{}") }
      gw.handlers["session.mutate"] = { p ->
        val payload = p["payload"]!!.jsonObject
        payload["hidden"]?.let { h -> if (h.jsonPrimitive.boolean) hermesHidden += p.string("session_id")!! else hermesHidden -= p.string("session_id")!! }
        GatewayJson.parseToJsonElement("""{"applied":true}""")
      }
      val vm = ThreadListViewModel(ThreadListRepository(gw) { null }, gw, null, FolderRepository(gw), settings = settings)
      // The settings store reads and writes off this test's dispatcher: let both run until it's done.
      repeat(40) {
        advanceUntilIdle()
        if (kotlinx.coroutines.runBlocking { settings.hiddenThreads.first() }.isEmpty() && "b" in vm.state.value.hidden) return@repeat
        kotlinx.coroutines.runBlocking { kotlinx.coroutines.delay(25) }
      }
      // b is hidden in Hermes now, and no longer on this phone alone.
      assertEquals(setOf("b"), hermesHidden)
      assertTrue(kotlinx.coroutines.runBlocking { settings.hiddenThreads.first() }.isEmpty())
      assertEquals(listOf("a", "c"), vm.state.value.visibleThreads.map { it.id })
      assertEquals(listOf("b"), vm.state.value.hiddenThreads.map { it.id })
      assertTrue(vm.state.value.threads.single { it.id == "c" }.unread)

      val a = vm.state.value.threads.single { it.id == "a" }
      vm.hideThread(a, true)
      advanceUntilIdle()
      assertEquals(setOf("a", "b"), hermesHidden)
      assertEquals(listOf("c"), vm.state.value.visibleThreads.map { it.id })

      vm.markUnread(a, true)
      advanceUntilIdle()
      val sent = gw.calls.last { it.first == "session.mutate" }.second
      assertEquals("sidebar", sent.string("operation"))
      assertTrue(sent["payload"]!!.jsonObject["unread"]!!.jsonPrimitive.boolean)
    } finally {
      disk.cancel()
      dir.deleteRecursively()
    }
  }
}
