package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.GatewayJson
import io.github.rashkash103.hermes.core.rpc.RpcException
import io.github.rashkash103.hermes.core.rpc.string
import java.time.Instant
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class RoutineRunsTest {
  private fun transcript(vararg rows: Pair<String, String>) = GatewayJson.parseToJsonElement(
    """{"rows":[${rows.mapIndexed { i, (role, text) -> """{"role":"$role","text":${JsonPrimitive(text)},"row_id":${i + 1},"row_kind":"message"}""" }.joinToString(",")}],"next_cursor":null}""",
  )

  private fun gateway() = ThreadRepositoryTest.FakeGateway().apply {
    handlers[RoutineRuns.METHOD] = {
      GatewayJson.parseToJsonElement(
        """{"runs":[{"session_id":"r2","started_at":1766149200.5,"ended_at":1766149260.0,"execution_id":"x2"},
          {"session_id":"r1","started_at":1766062800.0,"ended_at":null,"execution_id":null}],"more":true}""",
      )
    }
    handlers["session.transcript"] = { params ->
      when (params.string("session_id")) {
        "r2" -> transcript("user" to "brief me", "assistant" to "Looking…", "assistant" to "Rain after **4pm**.")
        "r1" -> transcript("user" to "brief me", "assistant" to "[SILENT]")
        else -> throw RpcException(4004, "gone", buildJsonObject { put("reason", "not_found") })
      }
    }
  }

  @Test
  fun eachRunWithItsLastReplyNewestFirst() = runTest {
    val g = gateway()
    val page = RoutineRuns(g).page("a1b2c3")
    assertEquals(listOf("r2", "r1"), page.runs.map { it.sessionId })
    assertEquals("Rain after **4pm**.", page.runs[0].reply)
    assertEquals(Instant.ofEpochMilli(1766149200500), page.runs[0].startedAt)
    assertFalse(page.runs[0].silent)
    assertTrue(page.runs[1].silent)
    assertTrue(page.more)
    val asked = g.calls.first { it.first == RoutineRuns.METHOD }.second
    assertEquals("a1b2c3", asked.string("job_id"))
    assertEquals(RoutineRuns.PAGE, asked["limit"]!!.jsonPrimitive.int)
    assertNull(asked["offset"])
    // Each run's newest rows, not its whole history.
    assertTrue(g.calls.filter { it.first == "session.transcript" }.all { it.second.string("order") == "latest" })
  }

  @Test
  fun aRunThatCantBeReadStillShows() = runTest {
    val g = gateway().apply {
      handlers[RoutineRuns.METHOD] = { GatewayJson.parseToJsonElement("""{"runs":[{"session_id":"gone","started_at":1.0}],"more":false}""") }
    }
    val run = RoutineRuns(g).page("a1b2c3", offset = 10).runs.single()
    assertNull(run.reply)
    assertFalse(run.silent)
    assertEquals(10, g.calls.first { it.first == RoutineRuns.METHOD }.second["offset"]!!.jsonPrimitive.int)
  }

  @Test
  fun saysWhatIsMissingWhenThePluginOrBridgeIsOld() = runTest {
    suspend fun failing(e: RpcException): String? {
      val g = ThreadRepositoryTest.FakeGateway().apply { handlers[RoutineRuns.METHOD] = { throw e } }
      return try {
        RoutineRuns(g).page("a1")
        fail("expected a failure")
        null
      } catch (u: RoutineRunsUnavailable) {
        u.message
      }
    }
    assertEquals(RoutineRuns.NEEDS_PLUGIN, failing(RpcException(-32601, "unknown method", null)))
    assertEquals(
      RoutineRuns.NEEDS_BRIDGE,
      failing(RpcException(4003, "not available", buildJsonObject { put("reason", "method_not_allowed") })),
    )
    val g = ThreadRepositoryTest.FakeGateway().apply {
      handlers[RoutineRuns.METHOD] = { GatewayJson.parseToJsonElement("""{"error":"Hermes' session store can't be read right now"}""") }
    }
    try {
      RoutineRuns(g).page("a1")
      fail("expected a failure")
    } catch (u: RoutineRunsUnavailable) {
      assertEquals("Hermes' session store can't be read right now", u.message)
    }
  }

  @Test
  fun namesTheRoutineARunBelongsTo() = runTest {
    val g = ThreadRepositoryTest.FakeGateway().apply {
      handlers[RoutineRuns.RUN_OF] = { params ->
        val id = params["session_id"].toString().trim('"')
        GatewayJson.parseToJsonElement(if (id == "cron_a1_0") """{"job_id":"a1","execution_id":null}""" else """{"job_id":null}""")
      }
    }
    assertEquals("a1", RoutineRuns(g).jobOf("cron_a1_0"))
    assertEquals(null, RoutineRuns(g).jobOf("20261223_120000_ab12"))
    // No plugin's cron_run_of (an older bridge or plugin): not a routine, so the thread opens.
    assertEquals(null, RoutineRuns(ThreadRepositoryTest.FakeGateway()).jobOf("cron_a1_0"))
  }
}
