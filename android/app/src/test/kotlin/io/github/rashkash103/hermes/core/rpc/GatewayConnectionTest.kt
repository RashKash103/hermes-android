package io.github.rashkash103.hermes.core.rpc

import io.github.rashkash103.hermes.core.auth.FakeAuth
import io.github.rashkash103.hermes.core.bridge.BridgeCredentials
import io.github.rashkash103.hermes.core.signing.KeyKind
import io.github.rashkash103.hermes.core.signing.RequestAuthenticator
import io.github.rashkash103.hermes.core.signing.SigningScheme
import io.github.rashkash103.hermes.core.signing.SoftwareSigner
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class GatewayConnectionTest {
  private val server = MockWebServer()
  private val signer = SoftwareSigner().apply { ensureKeys() }
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private lateinit var connection: GatewayConnection
  private var auth = FakeAuth(listOf("Bearer t1", "Bearer t2"), renews = true)

  /** Frames each fake gateway socket received, across reconnects. */
  private val received = CopyOnWriteArrayList<String>()
  private val sockets = LinkedBlockingQueue<WebSocket>()
  private val allSockets = CopyOnWriteArrayList<WebSocket>()

  /** Plays the bridge's side: sends gateway.ready, answers hello, ping and session.list. */
  private fun gateway(answerHello: Boolean = true) = object : WebSocketListener() {
    override fun onOpen(webSocket: WebSocket, response: Response) {
      sockets.add(webSocket)
      allSockets.add(webSocket)
      webSocket.send("""{"jsonrpc":"2.0","method":"event","params":{"type":"gateway.ready","payload":{"session_authority":true}}}""")
    }

    override fun onMessage(webSocket: WebSocket, text: String) {
      received.add(text)
      val frame = GatewayJson.parseToJsonElement(text).jsonObject
      val id = frame["id"].toString()
      when (frame.string("method")) {
        "client.hello" -> if (answerHello) webSocket.send("""{"jsonrpc":"2.0","id":$id,"result":{"accepted":true}}""")
        else webSocket.send("""{"jsonrpc":"2.0","id":$id,"error":{"code":-32601,"message":"unknown method"}}""")
        "client.capabilities" -> webSocket.send("""{"jsonrpc":"2.0","id":$id,"result":{}}""")
        "gateway.ping" -> webSocket.send("""{"jsonrpc":"2.0","id":$id,"result":{"pong":true}}""")
        "session.list" -> webSocket.send("""{"jsonrpc":"2.0","id":$id,"result":{"sessions":[{"session_id":"s1"}]}}""")
      }
    }

    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
      webSocket.close(1000, null)
    }
  }

  @Before
  fun setUp() {
    server.start()
    connect()
  }

  private val status = object : BridgeStatusStore {
    override var downSince: Long? = null
  }

  private fun connect() {
    val creds = BridgeCredentials(server.url("/").toString().trimEnd('/'), "dev_test")
    connection = GatewayConnection(
      client = OkHttpClient.Builder().readTimeout(0, TimeUnit.SECONDS).build(),
      credentials = { creds },
      authenticator = RequestAuthenticator(signer),
      auth = auth,
      scope = scope,
      appVersion = "test",
      heartbeat = 200.milliseconds,
      status = status,
    )
  }

  @After
  fun tearDown() {
    connection.stop()
    scope.cancel()
    allSockets.forEach { it.close(1001, null) }
    server.close()
  }

  private fun awaitState(predicate: (ConnectionState) -> Boolean) = runBlocking {
    // On timeout, say where it got stuck: CI runners are slower and this has flaked there.
    withTimeoutOrNull(10.seconds) { connection.state.first(predicate) }
      ?: throw AssertionError(
        "still ${connection.state.value} after 10 s; the server saw ${server.requestCount} request(s)\n" + threadDump(),
      )
  }

  /** Stacks of the threads that touch OkHttp or the connection, to see what is blocked. */
  private fun threadDump(): String = Thread.getAllStackTraces().entries
    .filter { (_, stack) -> stack.any { it.className.startsWith("okhttp3") || it.className.contains("GatewayConnection") || it.className.startsWith("mockwebserver3") } }
    .joinToString("\n\n") { (thread, stack) ->
      "${thread.name} ${thread.state}\n" + stack.take(40).joinToString("\n") { "  at $it" }
    }

  @Test
  fun connectsWithSignedUpgradeAndHello() {
    server.enqueue(MockResponse.Builder().webSocketUpgrade(gateway()).build())
    connection.start()
    awaitState { it == ConnectionState.Connected }

    val upgrade = server.takeRequest()
    assertEquals("/v1/ws", upgrade.url.encodedPath)
    assertEquals("Bearer t1", upgrade.headers["Authorization"])
    assertEquals(GatewayConnection.SUBPROTOCOL, upgrade.headers["Sec-WebSocket-Protocol"])
    val toSign = SigningScheme.stringToSign(
      "GET", "/v1/ws", upgrade.headers[SigningScheme.HEADER_TIMESTAMP]!!, upgrade.headers[SigningScheme.HEADER_NONCE]!!, ByteArray(0),
    )
    assertTrue(
      signer.verify(KeyKind.Device, toSign.toByteArray(), SigningScheme.decode(upgrade.headers[SigningScheme.HEADER_SIGNATURE]!!)),
    )

    val hello = GatewayJson.parseToJsonElement(received.first()).jsonObject
    assertEquals("client.hello", hello.string("method"))
    val client = hello.obj("params")!!.obj("capabilities")!!.obj("client")!!
    assertEquals("mobile", client.string("kind"))
    assertEquals(true, hello.obj("params")!!.obj("capabilities")!!.bool("server_requests"))

    val result = runBlocking { connection.call("session.list", buildJsonObject { put("scope", "stored") }) }
    assertEquals("s1", result.jsonObject.objects("sessions").single().string("session_id"))
  }

  @Test
  fun fallsBackToCapabilitiesOnOlderGateways() {
    server.enqueue(MockResponse.Builder().webSocketUpgrade(gateway(answerHello = false)).build())
    connection.start()
    awaitState { it == ConnectionState.Connected }
    assertTrue(received.any { it.contains("client.capabilities") })
  }

  @Test
  fun sendsHeartbeat() {
    server.enqueue(MockResponse.Builder().webSocketUpgrade(gateway()).build())
    connection.start()
    awaitState { it == ConnectionState.Connected }
    runBlocking {
      withTimeout(5.seconds) { while (received.none { it.contains("gateway.ping") }) kotlinx.coroutines.delay(50) }
    }
  }

  @Test
  fun unauthorizedStopsRetrying() {
    server.enqueue(MockResponse.Builder().code(401).body("""{"error":"unauthorized"}""").build())
    connection.start()
    awaitState { it == ConnectionState.Unauthorized }
    Thread.sleep(1500)
    assertEquals(1, server.requestCount)
  }

  @Test
  fun reconnectsAfterGatewayCloses() {
    server.enqueue(MockResponse.Builder().webSocketUpgrade(gateway()).build())
    server.enqueue(MockResponse.Builder().webSocketUpgrade(gateway()).build())
    connection.start()
    awaitState { it == ConnectionState.Connected }
    assertEquals(1, connection.connectedCount.value)

    // The bridge closes with 1013 when Hermes restarts.
    sockets.take().close(1013, "gateway restarting")
    awaitState { it is ConnectionState.Waiting }
    runBlocking { withTimeout(10.seconds) { connection.connectedCount.first { it == 2 } } }
    // The count moves just before the state does.
    awaitState { it == ConnectionState.Connected }
    assertEquals(ConnectionState.Connected, connection.state.value)
  }

  @Test
  fun aBridgeThatSaidItWasGoingIsRestartingNotFailingAndIsTriedAtOnceWhenBack() {
    // Out of reach for a while: backoff grows past what this test waits.
    repeat(4) { server.enqueue(MockResponse.Builder().code(502).body("""{"error":"gateway_unavailable"}""").build()) }
    connection.start()
    awaitState { it is ConnectionState.Waiting }
    connection.bridgeSaid(up = false)
    awaitState { it == ConnectionState.Restarting }
    assertNotNull(status.downSince)
    // Still restarting through further failures, not "can't reach".
    runBlocking { withTimeout(10.seconds) { while (server.requestCount < 4) delay(20) } }
    assertEquals(ConnectionState.Restarting, connection.state.value)

    // Back: it tries straight away, rather than at the end of its wait.
    server.enqueue(MockResponse.Builder().webSocketUpgrade(gateway()).build())
    val said = System.nanoTime()
    connection.bridgeSaid(up = true)
    awaitState { it == ConnectionState.Connected }
    assertNull(status.downSince)
    assertTrue("reconnected ${(System.nanoTime() - said) / 1_000_000} ms after up", System.nanoTime() - said < 3_000_000_000)
  }

  @Test
  fun aDownSaidLongAgoIsForgotten() {
    status.downSince = System.currentTimeMillis() - GatewayConnection.RESTART_FORGOTTEN_MS - 1
    server.enqueue(MockResponse.Builder().code(502).body("""{"error":"gateway_unavailable"}""").build())
    connection.start()
    awaitState { it is ConnectionState.Waiting }
  }

  @Test
  fun failedHandshakeRetries() {
    server.enqueue(MockResponse.Builder().code(502).body("""{"error":"gateway_unavailable"}""").build())
    server.enqueue(MockResponse.Builder().webSocketUpgrade(gateway()).build())
    connection.start()
    awaitState { it is ConnectionState.Waiting }
    awaitState { it == ConnectionState.Connected }
  }

  @Test
  fun backoffGrowsAndCaps() {
    assertEquals(500.milliseconds, GatewayConnection.backoff(1))
    assertEquals(1.seconds, GatewayConnection.backoff(2))
    assertEquals(4.seconds, GatewayConnection.backoff(4))
    assertEquals(30.seconds, GatewayConnection.backoff(20))
  }

  @Test
  fun renewsARefusedSignInAndReconnectsAtOnce() {
    server.enqueue(MockResponse.Builder().code(401).body("""{"error":"sign_in_rejected"}""").build())
    server.enqueue(MockResponse.Builder().webSocketUpgrade(gateway()).build())
    connection.start()
    awaitState { it == ConnectionState.Connected }
    assertEquals("Bearer t1", server.takeRequest().headers["Authorization"])
    assertEquals("Bearer t2", server.takeRequest().headers["Authorization"])
  }

  @Test
  fun stopsWhenTheSignInCannotBeRenewed() {
    connection.stop()
    auth = FakeAuth(listOf("Bearer t1"), renews = false)
    connect()
    server.enqueue(MockResponse.Builder().code(302).setHeader("Location", "https://auth.example/").build())
    connection.start()
    awaitState { it == ConnectionState.SignInRequired }
    assertEquals(1, server.requestCount)
  }

  @Test
  fun stopsWhenTheRenewedSignInIsRefusedToo() {
    repeat(2) { server.enqueue(MockResponse.Builder().code(401).body("""{"error":"sign_in_rejected"}""").build()) }
    connection.start()
    awaitState { it == ConnectionState.SignInRequired }
    assertEquals(2, server.requestCount)
    assertTrue(auth.refusedCalled)
  }
}
