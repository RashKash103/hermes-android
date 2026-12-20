package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.GatewayJson
import io.github.rashkash103.hermes.core.rpc.RpcException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ThreadArchiveTest {
  @Test
  fun archivesAndUnarchivesByIdOnly() = runTest {
    val g = ThreadRepositoryTest.FakeGateway().apply { handlers["session.archive"] = { buildJsonObject { put("archived", true) } } }
    ThreadArchive(g).archive("s1")
    ThreadArchive(g).archive("s1", archived = false)
    assertEquals(
      listOf("""{"session_id":"s1","archived":true}""", """{"session_id":"s1","archived":false}"""),
      g.calls.map { it.second.toString() },
    )
  }

  @Test
  fun listsArchivedThreadsAndWhetherThereAreMore() = runTest {
    val g = ThreadRepositoryTest.FakeGateway().apply {
      handlers[ThreadArchive.LIST_METHOD] = {
        GatewayJson.parseToJsonElement(
          """{"sessions":[{"session_id":"s1","title":"Trip","preview":"Plan Lisbon","source":"tui","started_at":10.0,"last_active_at":20.0}],"more":true}""",
        )
      }
    }
    val page = ThreadArchive(g).archived(offset = 50)
    assertEquals(listOf("s1"), page.threads.map { it.id })
    assertEquals("Trip", page.threads[0].label)
    assertEquals(20.0, page.threads[0].lastActive)
    assertTrue(page.more)
    assertEquals("""{"limit":50,"offset":50}""", g.calls.single().second.toString())
  }

  @Test
  fun explainsARefusedDelete() = runTest {
    suspend fun deleting(e: RpcException): String? {
      val g = ThreadRepositoryTest.FakeGateway().apply { handlers["session.delete"] = { throw e } }
      return try {
        ThreadArchive(g).delete("s1")
        fail("expected a failure")
        null
      } catch (x: ThreadArchiveException) {
        x.message
      }
    }
    assertEquals("Hermes still has that thread open. Try again in a few minutes.", deleting(RpcException(4023, "cannot delete an active session", null)))
    assertEquals("That thread is already gone.", deleting(RpcException(4007, "session not found", null)))
  }

  @Test
  fun saysWhatIsMissingWhenThePluginOrBridgeIsOld() = runTest {
    suspend fun listing(e: RpcException): String? {
      val g = ThreadRepositoryTest.FakeGateway().apply { handlers[ThreadArchive.LIST_METHOD] = { throw e } }
      return try {
        ThreadArchive(g).archived()
        fail("expected a failure")
        null
      } catch (x: ThreadArchiveException) {
        x.message
      }
    }
    assertEquals(ThreadArchive.NEEDS_PLUGIN, listing(RpcException(-32601, "unknown method", null)))
    assertEquals(ThreadArchive.NEEDS_BRIDGE, listing(RpcException(4003, "no", buildJsonObject { put("reason", "method_not_allowed") })))
  }
}
