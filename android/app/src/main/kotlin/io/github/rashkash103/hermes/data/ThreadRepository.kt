package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.ConnectionState
import io.github.rashkash103.hermes.core.rpc.GatewayConnection
import io.github.rashkash103.hermes.core.rpc.GatewayEvent
import io.github.rashkash103.hermes.core.rpc.RpcException
import io.github.rashkash103.hermes.core.rpc.ServerRequest
import io.github.rashkash103.hermes.core.rpc.bool
import io.github.rashkash103.hermes.core.rpc.objects
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/** The gateway operations the repository needs. [GatewayConnection] provides them. */
interface Gateway {
  val state: StateFlow<ConnectionState>
  val events: SharedFlow<GatewayEvent>
  val serverRequests: SharedFlow<ServerRequest>
  /** Increments each time a new socket finishes its handshake. */
  val connectedCount: StateFlow<Int>
  suspend fun call(method: String, params: JsonObject = JsonObject(emptyMap())): kotlinx.serialization.json.JsonElement

  /** Refuses a server request (sudo, secret) that the app cannot answer yet. */
  fun decline(request: ServerRequest)
}

/** Adapts [GatewayConnection] to [Gateway]. */
class ConnectionGateway(private val c: GatewayConnection) : Gateway {
  override val state get() = c.state
  override val events get() = c.events
  override val serverRequests get() = c.serverRequests
  override val connectedCount get() = c.connectedCount
  override suspend fun call(method: String, params: JsonObject) = c.call(method, params)
  override fun decline(request: ServerRequest) {
    c.engine.decline(request.id, message = "${request.method} is not supported by the Android app yet")
  }
}

/**
 * Holds the open thread: subscribes to its session, folds events into a [Transcript],
 * and catches up after reconnects with session.events.since.
 */
class ThreadRepository(
  private val gateway: Gateway,
  private val scope: CoroutineScope,
  private val onSessionOpened: suspend (String) -> Unit = {},
) {
  private val _transcript = MutableStateFlow<Transcript?>(null)
  val transcript: StateFlow<Transcript?> = _transcript.asStateFlow()

  private val _error = MutableStateFlow<String?>(null)
  val error: StateFlow<String?> = _error.asStateFlow()

  val connection: StateFlow<ConnectionState> get() = gateway.state

  private val lock = Mutex()
  private var wantedSession: String? = null
  private var wantNew = false

  /** Live events that arrive while a subscribe or catch-up is in flight; null when not buffering. */
  private var buffer: MutableList<GatewayEvent>? = null
  private val bufferLock = Any()

  init {
    scope.launch {
      gateway.events.collect { e ->
        val buffered = synchronized(bufferLock) { buffer?.add(e) != null }
        if (!buffered) _transcript.update { t -> t?.let { TranscriptReducer.apply(it, e) } }
      }
    }
    scope.launch {
      // Password and secret prompts get a UI in a later milestone; refuse them now so the
      // agent fails fast instead of waiting out the gateway's timeout.
      gateway.serverRequests.collect { gateway.decline(it) }
    }
    scope.launch {
      // Each new socket must re-subscribe: the old subscription died with the old socket.
      gateway.connectedCount.drop(1).collect { resubscribe() }
    }
  }

  /** Opens an existing session, or a new one when [sessionId] is null. */
  fun open(sessionId: String?) {
    wantedSession = sessionId
    wantNew = sessionId == null
    _transcript.value = null
    if (gateway.state.value == ConnectionState.Connected) scope.launch { resubscribe() }
  }

  private suspend fun resubscribe() = lock.withLock {
    _error.value = null
    val current = _transcript.value
    synchronized(bufferLock) { buffer = mutableListOf() }
    try {
      if (current != null) {
        catchUp(current)
      } else if (wantNew) {
        val snapshot = gateway.call("session.create", buildJsonObject { put("source", "gui") }).jsonObject
        wantNew = false
        adopt(snapshot)
      } else {
        val id = wantedSession ?: return@withLock
        try {
          adopt(gateway.call("session.resume", resumeParams(id)).jsonObject)
        } catch (e: RpcException) {
          if (e.reason != "not_found") throw e
          // The remembered thread was deleted elsewhere: start a fresh one.
          adopt(gateway.call("session.create", buildJsonObject { put("source", "gui") }).jsonObject)
        }
      }
    } catch (e: RpcException) {
      _error.value = e.describe()
    } catch (e: Exception) {
      // Connection dropped mid-call; the next connect retries.
    } finally {
      // Replay what arrived meanwhile, in order. Already-applied sequence numbers are skipped.
      val pending = synchronized(bufferLock) { buffer.also { buffer = null } }.orEmpty()
      _transcript.update { t -> t?.let { pending.fold(it) { acc, e -> TranscriptReducer.apply(acc, e) } } }
    }
  }

  private suspend fun adopt(snapshot: JsonObject) {
    val t = TranscriptReducer.fromSnapshot(snapshot)
    wantedSession = t.sessionId
    _transcript.value = t
    onSessionOpened(t.sessionId)
  }

  /** Resubscribes and replays what was missed; falls back to a fresh snapshot. */
  private suspend fun catchUp(t: Transcript) {
    val snapshot = gateway.call("session.resume", resumeParams(t.sessionId)).jsonObject
    val since = runCatching {
      gateway.call(
        "session.events.since",
        buildJsonObject {
          put("session_id", t.sessionId)
          put("last_sequence", t.lastSequence)
          t.replayEpoch?.let { put("replay_epoch", it) }
        },
      ).jsonObject
    }.getOrNull()
    if (since == null || since.bool("snapshot_required") == true) {
      adopt(snapshot)
      return
    }
    _transcript.update { current ->
      val base = current ?: t
      since.objects("events").mapNotNull { GatewayEvent.parse(it) }.fold(base) { acc, e -> TranscriptReducer.apply(acc, e) }
    }
  }

  /** Sends a prompt. The message shows immediately and is marked sent when the turn starts. */
  fun submit(text: String) {
    val t = _transcript.value ?: return
    val submissionId = "app-" + UUID.randomUUID()
    _transcript.value = TranscriptReducer.localSubmit(t, submissionId, text)
    scope.launch {
      try {
        gateway.call(
          "prompt.submit",
          buildJsonObject {
            put("session_id", t.sessionId)
            put("text", text)
            put("submission_id", submissionId)
          },
        )
      } catch (e: Exception) {
        _transcript.update { it?.let { cur -> TranscriptReducer.submitFailed(cur, submissionId, (e as? RpcException)?.describe() ?: "offline") } }
      }
    }
  }

  /** Stops the running turn. */
  fun interrupt() {
    val t = _transcript.value ?: return
    scope.launch {
      runCatching {
        gateway.call(
          "session.interrupt",
          buildJsonObject {
            put("session_id", t.sessionId)
            put("execution_generation", t.executionGeneration)
          },
        )
      }.onFailure { _error.value = (it as? RpcException)?.describe() ?: "Couldn't reach Hermes." }
    }
  }

  /** Answers a clarify question; an empty answer skips it. */
  fun answerQuestion(promptId: String, generation: Long, answer: String) {
    val t = _transcript.value ?: return
    _transcript.update { it?.let { cur -> TranscriptReducer.answered(cur, promptId, answer.ifEmpty { "Skipped" }) } }
    scope.launch {
      runCatching {
        gateway.call(
          "clarify.respond",
          buildJsonObject {
            put("session_id", t.sessionId)
            put("execution_generation", generation)
            put("prompt_id", promptId)
            put("answer", answer)
          },
        )
      }.onFailure { e ->
        // Reopen the card so the user can try again.
        _transcript.update { cur ->
          cur?.copy(items = cur.items.map {
            if (it is TranscriptItem.Question && it.promptId == promptId) it.copy(open = true, answer = null) else it
          })
        }
        _error.value = (e as? RpcException)?.describe() ?: "Couldn't reach Hermes."
      }
    }
  }

  fun clearError() {
    _error.value = null
  }
}

/** Asks for Hermes' display rows, so tool cards and reasoning come back with the history. */
internal fun resumeParams(sessionId: String) = buildJsonObject {
  put("session_id", sessionId)
  put("display_projection", true)
}
