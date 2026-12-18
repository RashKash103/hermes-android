package io.github.rashkash103.hermes.core.rpc

import io.github.rashkash103.hermes.core.bridge.BridgeCredentials
import io.github.rashkash103.hermes.core.signing.RequestAuthenticator
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

/** Connection state shown in the UI. */
sealed interface ConnectionState {
  data object Idle : ConnectionState
  data class Connecting(val attempt: Int) : ConnectionState
  data object Connected : ConnectionState
  data class Waiting(val retryIn: Duration, val reason: String) : ConnectionState

  /** The bridge rejected this device: it was revoked or the keys are gone. Re-pair. */
  data object Unauthorized : ConnectionState
}

/**
 * The app's socket to the bridge, which relays the Hermes gateway's JSON-RPC.
 * [start] keeps it connected with backoff; [stop] closes it.
 */
class GatewayConnection(
  private val client: OkHttpClient,
  private val credentials: suspend () -> BridgeCredentials?,
  private val authenticator: RequestAuthenticator,
  private val scope: CoroutineScope,
  private val appVersion: String,
  private val heartbeat: Duration = 15.seconds,
) {
  private var socket: WebSocket? = null
  val engine = RpcEngine { text -> socket?.send(text) ?: false }

  private val _state = MutableStateFlow<ConnectionState>(ConnectionState.Idle)
  val state: StateFlow<ConnectionState> = _state.asStateFlow()

  val events: SharedFlow<GatewayEvent> get() = engine.events
  val serverRequests: SharedFlow<ServerRequest> get() = engine.serverRequests

  /** Emits each time a fresh socket finishes its handshake, so callers can re-resume sessions. */
  private val _connectedCount = MutableStateFlow(0)
  val connectedCount: StateFlow<Int> = _connectedCount.asStateFlow()

  private var job: Job? = null

  fun start() {
    if (job?.isActive == true) return
    job = scope.launch { runLoop() }
  }

  fun stop() {
    job?.cancel()
    job = null
    socket?.close(1000, "app background")
    socket = null
    engine.failAll()
    _state.value = ConnectionState.Idle
  }

  suspend fun call(method: String, params: JsonObject = JsonObject(emptyMap())): JsonElement =
    engine.call(method, params)

  private suspend fun runLoop() {
    var attempt = 0
    while (scope.isActive) {
      attempt++
      _state.value = ConnectionState.Connecting(attempt)
      val creds = credentials()
      if (creds == null) {
        _state.value = ConnectionState.Unauthorized
        return
      }
      val outcome = connectOnce(creds)
      engine.failAll()
      socket = null
      when (outcome) {
        Outcome.Unauthorized -> {
          _state.value = ConnectionState.Unauthorized
          return
        }
        Outcome.WasConnected -> attempt = 0
        is Outcome.Failed -> Unit
      }
      val wait = backoff(attempt)
      _state.value = ConnectionState.Waiting(wait, (outcome as? Outcome.Failed)?.reason ?: "disconnected")
      delay(wait)
    }
  }

  private sealed interface Outcome {
    data object Unauthorized : Outcome
    data object WasConnected : Outcome
    data class Failed(val reason: String) : Outcome
  }

  private suspend fun connectOnce(creds: BridgeCredentials): Outcome {
    val path = "/v1/ws"
    val headers = authenticator.headers(creds.deviceId, "GET", path, ByteArray(0))
    val request = Request.Builder()
      .url(creds.bridgeUrl.trimEnd('/') + path)
      .header("Sec-WebSocket-Protocol", SUBPROTOCOL)
      .apply { headers.forEach { (k, v) -> header(k, v) } }
      .build()
    val frames = Channel<String>(Channel.UNLIMITED)
    val closed = CompletableDeferred<Outcome>()
    val opened = CompletableDeferred<Unit>()
    val ws = client.newWebSocket(
      request,
      object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
          opened.complete(Unit)
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
          frames.trySend(text)
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
          webSocket.close(1000, null)
          closed.complete(Outcome.Failed("closed $code ${reason.ifEmpty { "" }}".trim()))
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
          closed.complete(Outcome.Failed("closed $code"))
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
          val outcome = if (response?.code == 401) Outcome.Unauthorized
          else Outcome.Failed(response?.let { "HTTP ${it.code}" } ?: (t.message ?: t.javaClass.simpleName))
          opened.complete(Unit)
          closed.complete(outcome)
        }
      },
    )
    socket = ws
    val ready = CompletableDeferred<Unit>()
    val reader = scope.launch {
      for (text in frames) {
        val event = engine.receive(text)
        if (event?.type == "gateway.ready") ready.complete(Unit)
      }
    }
    try {
      opened.await()
      if (closed.isCompleted) return closed.await()
      withTimeoutOrNull(15.seconds) { ready.await() }
        ?: return closed.takeIf { it.isCompleted }?.await() ?: Outcome.Failed("no gateway.ready")
      if (!handshake()) {
        ws.close(1002, "handshake failed")
        return Outcome.Failed("handshake failed")
      }
      _state.value = ConnectionState.Connected
      _connectedCount.value++
      val pinger = scope.launch {
        while (isActive) {
          delay(heartbeat)
          runCatching { engine.call("gateway.ping", timeoutMs = heartbeat.inWholeMilliseconds * 2) }
            .onFailure { ws.cancel() }
        }
      }
      val result = closed.await()
      pinger.cancel()
      return if (result is Outcome.Unauthorized) result else Outcome.WasConnected
    } finally {
      reader.cancel()
      frames.close()
      ws.cancel()
    }
  }

  /** client.hello, falling back to client.capabilities on gateways that lack it. */
  private suspend fun handshake(): Boolean {
    val hello = buildJsonObject {
      putJsonObject("capabilities") {
        put("server_requests", true)
        putJsonObject("client") {
          put("name", "hermes-android")
          put("version", appVersion)
          put("kind", "mobile")
        }
      }
    }
    return runCatching { engine.call("client.hello", hello) }.isSuccess ||
      runCatching { engine.call("client.capabilities", buildJsonObject { put("server_requests", true) }) }.isSuccess
  }

  companion object {
    const val SUBPROTOCOL = "hermes-gateway-v1"

    fun backoff(attempt: Int): Duration =
      (500.milliseconds * (1 shl (attempt - 1).coerceIn(0, 6))).coerceAtMost(30.seconds)
  }
}
