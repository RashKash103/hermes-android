package io.github.rashkash103.hermes.core.rpc

import io.github.rashkash103.hermes.core.auth.AuthorizationSource
import io.github.rashkash103.hermes.core.auth.SignInRequiredException
import io.github.rashkash103.hermes.core.bridge.BridgeCredentials
import io.github.rashkash103.hermes.core.bridge.isSignInRejection
import java.io.IOException
import kotlinx.serialization.json.jsonObject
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
import kotlinx.coroutines.selects.select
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

  /** The sign-in in front of the bridge was refused and couldn't be renewed. Sign in again. */
  data object SignInRequired : ConnectionState

  /**
   * The bridge said Hermes is going down (a status push): out of reach on purpose, so not an
   * error. It keeps trying, and tries at once when the bridge says it's back.
   */
  data object Restarting : ConnectionState
}

/** When the bridge last said Hermes went down, kept across the app's restarts; null once it's back. */
interface BridgeStatusStore {
  var downSince: Long?
}

/**
 * The app's socket to the bridge, which relays the Hermes gateway's JSON-RPC.
 * [start] keeps it connected with backoff; [stop] closes it.
 */
class GatewayConnection(
  client: OkHttpClient,
  private val credentials: suspend () -> BridgeCredentials?,
  private val authenticator: RequestAuthenticator,
  private val auth: AuthorizationSource,
  private val scope: CoroutineScope,
  private val appVersion: String,
  private val heartbeat: Duration = 15.seconds,
  private val status: BridgeStatusStore? = null,
  private val now: () -> Long = System::currentTimeMillis,
) {
  // A proxy's redirect to its login page must surface as a refused sign-in, not be followed.
  private val client = client.newBuilder().followRedirects(false).followSslRedirects(false).build()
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

  /** Cuts a retry's wait short: the bridge said it's back. */
  private val wake = Channel<Unit>(Channel.CONFLATED)

  /** Whether the bridge said Hermes went down, not long enough ago to have been forgotten. */
  private fun restarting(): Boolean = status?.downSince?.let { now() - it < RESTART_FORGOTTEN_MS } == true

  /** What the bridge said in a status push: Hermes is going down ([up] false), or is back. */
  fun bridgeSaid(up: Boolean) {
    if (up) {
      status?.downSince = null
      if (_state.value == ConnectionState.Restarting) _state.value = ConnectionState.Connecting(1)
      wake.trySend(Unit)
    } else {
      status?.downSince = now()
      if (_state.value is ConnectionState.Connecting || _state.value is ConnectionState.Waiting) _state.value = ConnectionState.Restarting
    }
  }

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

  suspend fun call(method: String, params: JsonObject = JsonObject(emptyMap()), timeoutMs: Long = 30_000): JsonElement =
    engine.call(method, params, timeoutMs)

  private suspend fun runLoop() {
    var attempt = 0
    // Set after a renewed sign-in, so a bridge that refuses that one too stops the loop.
    var renewedSignIn = false
    while (scope.isActive) {
      attempt++
      _state.value = if (restarting()) ConnectionState.Restarting else ConnectionState.Connecting(attempt)
      val creds = credentials()
      if (creds == null) {
        _state.value = ConnectionState.Unauthorized
        return
      }
      val outcome = try {
        connectOnce(creds)
      } catch (_: SignInRequiredException) {
        Outcome.SignInRejected
      } catch (e: IOException) {
        Outcome.Failed(e.message ?: e.javaClass.simpleName)
      }
      engine.failAll()
      socket = null
      when (outcome) {
        Outcome.Unauthorized -> {
          _state.value = ConnectionState.Unauthorized
          return
        }
        Outcome.SignInRejected -> {
          // A renewed sign-in is tried straight away and a refused one needs the user. If the
          // provider can't be reached, back off and try again.
          val renewed = try {
            if (renewedSignIn) false.also { auth.refused() } else auth.rejected()
          } catch (_: IOException) {
            null
          }
          renewedSignIn = renewed == true
          when (renewed) {
            true -> continue
            false -> {
              _state.value = ConnectionState.SignInRequired
              return
            }
            null -> Unit
          }
        }
        Outcome.WasConnected -> {
          attempt = 0
          renewedSignIn = false
        }
        is Outcome.Failed -> Unit
      }
      val wait = backoff(attempt)
      _state.value = if (restarting()) ConnectionState.Restarting else ConnectionState.Waiting(wait, (outcome as? Outcome.Failed)?.reason ?: "disconnected")
      // Until the wait is over, or the bridge says it's back.
      withTimeoutOrNull(wait) { wake.receive() }
    }
  }

  /**
   * The bridge's `error` code from a refused upgrade. Only a body with a Content-Length is read, and
   * only that many bytes: on an upgrade OkHttp's body can be the raw connection, and asking for more
   * than was sent waits until the server closes it, which a keep-alive server or proxy never does.
   */
  private fun errorCode(r: Response): String? {
    val length = r.header("Content-Length")?.toLongOrNull() ?: return null
    if (length !in 1..MAX_ERROR_BODY) return null
    return runCatching { GatewayJson.parseToJsonElement(r.peekBody(length).string()).jsonObject.string("error") }.getOrNull()
  }

  private sealed interface Outcome {
    data object Unauthorized : Outcome
    data object SignInRejected : Outcome
    data object WasConnected : Outcome
    data class Failed(val reason: String) : Outcome
  }

  private suspend fun connectOnce(creds: BridgeCredentials): Outcome {
    val path = "/v1/ws"
    val authorization = auth.header()
    val headers = authenticator.headers(creds.deviceId, "GET", path, ByteArray(0))
    val request = Request.Builder()
      .url(creds.bridgeUrl.trimEnd('/') + path)
      .header("Sec-WebSocket-Protocol", SUBPROTOCOL)
      .apply { headers.forEach { (k, v) -> header(k, v) } }
      .apply { authorization?.let { header("Authorization", it) } }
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
          val code = response?.code
          val error = response?.let(::errorCode)
          val outcome = when {
            code != null && isSignInRejection(code, error) -> Outcome.SignInRejected
            code == 401 -> Outcome.Unauthorized
            else -> Outcome.Failed(code?.let { "HTTP $it" } ?: (t.message ?: t.javaClass.simpleName))
          }
          // closed first: a waiter woken by opened must already see why the socket failed.
          closed.complete(outcome)
          opened.complete(Unit)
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
      // Wait for gateway.ready, but stop as soon as the socket closes instead of sitting out the timeout.
      val early: Outcome? = withTimeoutOrNull(15.seconds) {
        select<Outcome?> {
          ready.onAwait { null }
          closed.onAwait { it }
        }
      }.let { result ->
        when {
          result != null -> result // closed before ready
          ready.isCompleted -> null // ready: go on
          else -> Outcome.Failed("no gateway.ready") // timed out
        }
      }
      if (early != null) return early
      if (!handshake()) {
        ws.close(1002, "handshake failed")
        return Outcome.Failed("handshake failed")
      }
      // Count first: whoever sees Connected must also see this socket counted.
      _connectedCount.value++
      status?.downSince = null
      _state.value = ConnectionState.Connected
      val pinger = scope.launch {
        while (isActive) {
          delay(heartbeat)
          runCatching { engine.call("gateway.ping", timeoutMs = heartbeat.inWholeMilliseconds * 2) }
            .onFailure { ws.cancel() }
        }
      }
      val result = closed.await()
      pinger.cancel()
      return if (result is Outcome.Unauthorized || result is Outcome.SignInRejected) result else Outcome.WasConnected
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
    private const val MAX_ERROR_BODY = 4096L

    /** A "down" older than this is forgotten: what it said no longer explains a failure. */
    const val RESTART_FORGOTTEN_MS = 15 * 60_000L

    fun backoff(attempt: Int): Duration =
      (500.milliseconds * (1 shl (attempt - 1).coerceIn(0, 6))).coerceAtMost(30.seconds)
  }
}
