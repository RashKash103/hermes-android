package io.github.rashkash103.hermes.core.rpc

import app.cash.turbine.test
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class RpcEngineTest {
  private val sent = mutableListOf<String>()
  private var open = true
  private val engine = RpcEngine { text -> if (open) sent.add(text) else false }

  private fun lastSentId(): String = GatewayJson.parseToJsonElement(sent.last()).jsonObject.string("id")
    ?: GatewayJson.parseToJsonElement(sent.last()).jsonObject["id"].toString()

  @Test
  fun callCorrelatesResponseById() = runTest {
    val a = async { engine.call("session.list", buildJsonObject { put("scope", "stored") }) }
    val b = async { engine.call("gateway.ping") }
    yield()
    assertEquals(2, sent.size)
    val first = GatewayJson.parseToJsonElement(sent[0]).jsonObject
    assertEquals("2.0", first.string("jsonrpc"))
    assertEquals("session.list", first.string("method"))
    // Answer out of order, as the gateway may.
    engine.receive("""{"jsonrpc":"2.0","id":2,"result":{"ok":true}}""")
    engine.receive("""{"jsonrpc":"2.0","id":1,"result":{"sessions":[]}}""")
    assertEquals("""{"sessions":[]}""", a.await().toString())
    assertEquals("""{"ok":true}""", b.await().toString())
    assertEquals(0, engine.pendingCount)
  }

  @Test
  fun errorResponseThrowsWithReason() = runTest {
    val call = async { runCatching { engine.call("approval.respond") } }
    yield()
    engine.receive(
      """{"jsonrpc":"2.0","id":1,"error":{"code":4003,"message":"approval_requires_signature","data":{"reason":"approval_requires_signature"}}}""",
    )
    val e = call.await().exceptionOrNull() as RpcException
    assertEquals(4003, e.code)
    assertEquals("approval_requires_signature", e.reason)
  }

  @Test
  fun eventsAreEmitted() = runTest {
    engine.events.test {
      engine.receive(
        """{"jsonrpc":"2.0","method":"event","params":{"execution_generation":7,"type":"message.delta","session_id":"s1","payload":{"text":"Hi"},"replay_epoch":"e1","seq":18}}""",
      )
      val e = awaitItem()
      assertEquals("message.delta", e.type)
      assertEquals("s1", e.sessionId)
      assertEquals(18L, e.seq)
      assertEquals(7L, e.executionGeneration)
      assertEquals("Hi", e.payload.string("text"))
    }
  }

  @Test
  fun readyEventHasNoSession() = runTest {
    val e = engine.receive("""{"jsonrpc":"2.0","method":"event","params":{"type":"gateway.ready","payload":{"session_authority":true}}}""")
    assertEquals("gateway.ready", e?.type)
    assertNull(e?.sessionId)
    assertNull(e?.seq)
  }

  @Test
  fun serverRequestsAreEmittedAndAnswered() = runTest {
    engine.serverRequests.test {
      engine.receive("""{"jsonrpc":"2.0","id":"srq-1a2b","method":"sudo","params":{"session_id":"s1","command":"apt install x"}}""")
      val r = awaitItem()
      assertEquals("srq-1a2b", r.id)
      assertEquals("sudo", r.method)
      assertEquals("s1", r.sessionId)
    }
    engine.respond("srq-1a2b", buildJsonObject { put("value", "pw") })
    assertEquals("""{"jsonrpc":"2.0","id":"srq-1a2b","result":{"value":"pw"}}""", sent.last())
    engine.decline("srq-9")
    assertTrue(sent.last().contains(""""code":-32601"""))
  }

  @Test
  fun garbageAndUnknownResponsesAreIgnored() = runTest {
    assertNull(engine.receive("not json"))
    assertNull(engine.receive("""{"jsonrpc":"2.0","id":99,"result":{}}"""))
    assertNull(engine.receive("""[1,2]"""))
  }

  @Test
  fun closedSocketFailsCall() = runTest {
    open = false
    try {
      engine.call("gateway.ping")
      fail("expected failure")
    } catch (e: ConnectionClosedException) {
      assertEquals(0, engine.pendingCount)
    }
  }

  @Test
  fun failAllCompletesPending() = runTest {
    val call = async { runCatching { engine.call("session.list") } }
    yield()
    engine.failAll()
    assertTrue(call.await().exceptionOrNull() is ConnectionClosedException)
  }

  @Test
  fun numericAndStringIdsBothWork() = runTest {
    val call = async { engine.call("x") }
    yield()
    engine.receive("""{"jsonrpc":"2.0","id":"1","result":1}""")
    assertEquals(JsonPrimitive(1), call.await())
  }
}
