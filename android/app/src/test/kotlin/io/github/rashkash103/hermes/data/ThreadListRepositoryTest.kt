package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.GatewayJson
import io.github.rashkash103.hermes.core.rpc.string
import io.github.rashkash103.hermes.ui.threads.relativeTime
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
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
    val params = g.calls.single().second
    assertEquals("stored", params.string("scope"))
    assertTrue(params["picker"]!!.jsonPrimitive.boolean)
    assertEquals(ThreadListRepository.PAGE, params["limit"]!!.jsonPrimitive.int)
    assertNull(params["query"])
  }

  @Test
  fun mainOutsideThePageStillShows() = runTest {
    val result = ThreadListRepository(gateway()) { "older" }.load()
    assertEquals("older", result.main?.id)
    assertEquals(3, result.threads.size)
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
    assertEquals(JsonPrimitive("plan"), g.calls.single().second["query"])
  }

  @Test
  fun nextPageSendsTheCursor() = runTest {
    val g = gateway()
    ThreadListRepository(g) { "dm" }.load(cursor = "c2")
    assertEquals(JsonPrimitive("c2"), g.calls.single().second["cursor"])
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
}
