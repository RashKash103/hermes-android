package io.github.rashkash103.hermes.data

import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.debounce
import io.github.rashkash103.hermes.BuildConfig
import io.github.rashkash103.hermes.core.rpc.ConnectionState
import io.github.rashkash103.hermes.core.rpc.GatewayConnection
import io.github.rashkash103.hermes.core.rpc.GatewayEvent
import io.github.rashkash103.hermes.core.rpc.RpcException
import io.github.rashkash103.hermes.core.rpc.ServerRequest
import io.github.rashkash103.hermes.core.rpc.bool
import kotlinx.coroutines.CancellationException
import io.github.rashkash103.hermes.core.rpc.long
import io.github.rashkash103.hermes.core.rpc.obj
import io.github.rashkash103.hermes.core.rpc.objects
import io.github.rashkash103.hermes.core.rpc.string
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.coroutines.flow.first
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

  /** [call] for one that may take minutes (a compression asks the model for a summary). */
  suspend fun callSlow(method: String, params: JsonObject, timeoutMs: Long): kotlinx.serialization.json.JsonElement = call(method, params)

  /** Refuses a server request (sudo, secret) that the app cannot answer yet. */
  fun decline(request: ServerRequest)

  /** Answers a device.* request for this phone (PhoneDevice) or a phone tool's (PhoneTools); the bridge forwards no other answer. */
  fun respond(request: ServerRequest, result: JsonObject) {}

  /** Refuses a device.* request with Hermes' [code] (4403: no such grant; 4404: not this phone). */
  fun refuse(request: ServerRequest, code: Int, message: String) {}
}

/** Adapts [GatewayConnection] to [Gateway]. */
class ConnectionGateway(private val c: GatewayConnection) : Gateway {
  override val state get() = c.state
  override val events get() = c.events
  override val serverRequests get() = c.serverRequests
  override val connectedCount get() = c.connectedCount
  override suspend fun call(method: String, params: JsonObject) = c.call(method, params)
  override suspend fun callSlow(method: String, params: JsonObject, timeoutMs: Long) = c.call(method, params, timeoutMs)
  override fun decline(request: ServerRequest) {
    c.engine.decline(request.id, message = "${request.method} is not supported by the Android app yet")
  }

  override fun respond(request: ServerRequest, result: JsonObject) {
    c.engine.respond(request.id, result)
  }

  override fun refuse(request: ServerRequest, code: Int, message: String) {
    c.engine.decline(request.id, code, message)
  }
}

/**
 * Holds the open thread: subscribes to its session, folds events into a [Transcript],
 * and catches up after reconnects with session.events.since.
 */
@OptIn(kotlinx.coroutines.FlowPreview::class)
class ThreadRepository(
  private val gateway: Gateway,
  private val scope: CoroutineScope,
  private val cache: ThreadCache? = null,
  /** Shared with the list, which leaves these out at once. */
  private val temporaries: TemporaryThreads? = null,
  private val onSessionOpened: suspend (String) -> Unit = {},
) {
  private val _transcript = MutableStateFlow<Transcript?>(null)
  val transcript: StateFlow<Transcript?> = _transcript.asStateFlow()

  private val _error = MutableStateFlow<String?>(null)
  val error: StateFlow<String?> = _error.asStateFlow()

  private val _temporary = MutableStateFlow<String?>(null)

  /**
   * The temporary thread open now, if it is one (docs/temporary.md): the plugin keeps Hermes from
   * saving memories or skills from it, and deletes it once the user leaves it.
   */
  val temporary: StateFlow<String?> = _temporary.asStateFlow()

  /** Temporary threads left while offline: ended on the next connect. */
  private val leftTemporary = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

  val connection: StateFlow<ConnectionState> get() = gateway.state

  /** Fires when Hermes' skills change, so the command palette reloads. */
  val commandCatalogChanged: Flow<Unit> get() = gateway.events.filter { it.type == "skills.changed" }.map { }

  /** Fires when Hermes' model catalog changes, so an open picker reloads. */
  val modelCatalogChanged: Flow<Unit> get() = gateway.events.filter { it.type == "model_catalog.changed" }.map { }

  private val lock = Mutex()

  /** Counts [open]s, so an answer for a thread left meanwhile isn't shown over the one opened since. */
  @Volatile private var opening = 0
  private var wantedSession: String? = null
  private var wantNew = false
  /** The folder a new thread goes in (session.create project_id). */
  private var wantedFolder: String? = null

  /** Live events that arrive while a subscribe or catch-up is in flight; null when not buffering. */
  private var buffer: MutableList<GatewayEvent>? = null
  private val bufferLock = Any()

  init {
    cache?.let { c ->
      scope.launch {
        // Once things settle: a turn streams many changes a second.
        // Never a temporary thread: nothing of it stays on the phone either.
        _transcript.filterNotNull().filter { !it.cached && it.sessionId != _temporary.value }.debounce(CACHE_AFTER)
          .collect { if (it.sessionId != _temporary.value) c.put(it) }
      }
    }
    scope.launch {
      gateway.events.collect { e ->
        val buffered = synchronized(bufferLock) { buffer?.add(e) != null }
        if (!buffered) _transcript.update { t -> t?.let { TranscriptReducer.apply(it, e) } }
        // The subscription overflowed (session.replay_gap) or Hermes reclaimed the session: start over.
        if (_transcript.value?.replayGap == true) scope.launch { resync() }
      }
    }
    scope.launch {
      // Sudo and secret requests get a card, answered through the bridge; never decline them, as
      // a decline from the only viewer ends the request at once (session_server_requests.py).
      // The rest have no UI here: declining lets the agent go on instead of waiting them out.
      gateway.serverRequests.collect { r ->
        if (r.method in TranscriptReducer.VALUE_REQUESTS) {
          _transcript.update { t -> t?.let { TranscriptReducer.serverRequest(it, r.id, r.method, r.params) } }
        } else if (r.method.startsWith("device.") || PhoneTools.isOurs(r)) {
          // This phone as Hermes' device, and the plugin's phone tools: PhoneDevice and PhoneTools answer those.
        } else {
          gateway.decline(r)
        }
      }
    }
    scope.launch {
      // Each new socket must re-subscribe: the old subscription died with the old socket.
      gateway.connectedCount.drop(1).collect {
        resubscribe()
        leftTemporary.toList().forEach { end(it) }
      }
    }
  }

  /** Opens an existing session, or a new one when [sessionId] is null. */
  fun open(sessionId: String?, folderId: String? = null) {
    if (_temporary.value != null && _temporary.value != sessionId) leaveTemporary()
    wantedSession = sessionId
    wantNew = sessionId == null
    wantedFolder = folderId
    val mine = ++opening
    _transcript.value?.takeIf { it.sessionId != _temporary.value }?.let { cache?.remember(it) }
    val copy = sessionId?.let { cache?.peek(it) }
    _transcript.value = copy
    if (copy == null && sessionId != null && cache != null) {
      scope.launch {
        val saved = cache.get(sessionId) ?: return@launch
        // Unless Hermes' own came first.
        _transcript.update { t -> t ?: saved.takeIf { opening == mine } }
      }
    }
    if (gateway.state.value == ConnectionState.Connected) scope.launch { resubscribe() }
  }

  /**
   * Makes the new thread open now temporary, before anything is said in it. False, with [error]
   * set, when it can't be: a thread already under way, or a Hermes without this app's plugin.
   */
  suspend fun makeTemporary(): Boolean {
    val t = _transcript.value ?: return false
    if (t.items.isNotEmpty()) return false
    val answer = try {
      gateway.call("plugin.hermes-android.set_temporary", buildJsonObject { put("session_id", t.sessionId) }) as? JsonObject
    } catch (e: RpcException) {
      _error.value = if (e.code == -32601) "Temporary threads need the hermes-android plugin in Hermes." else e.describe()
      return false
    } catch (e: kotlinx.coroutines.CancellationException) {
      throw e
    } catch (e: Exception) {
      _error.value = "Couldn't reach Hermes. Try again."
      return false
    }
    if (answer?.string("temporary") != t.sessionId) {
      _error.value = answer?.string("error") ?: "Hermes couldn't make this thread temporary."
      return false
    }
    _temporary.value = t.sessionId
    temporaries?.add(t.sessionId)
    return true
  }

  /** The user left the temporary thread: it's deleted, and this phone keeps none of it. */
  fun leaveTemporary() {
    val id = _temporary.value ?: return
    _temporary.value = null
    if (_transcript.value?.sessionId == id) {
      opening++
      wantedSession = null
      _transcript.value = null
    }
    leftTemporary += id
    // Each on its own: the copy's removal waits on the disk, which mustn't hold up Hermes' delete.
    scope.launch { end(id) }
    cache?.let { c -> scope.launch { c.remove(id) } }
  }

  /** Asks the plugin to delete [id]; offline, the next connect asks again (and the plugin itself, after a day). */
  private suspend fun end(id: String) {
    try {
      val answer = gateway.call("plugin.hermes-android.end_temporary", buildJsonObject { put("session_id", id) }) as? JsonObject
      // Deleted, or pending in the plugin, which retries on its own.
      if (answer?.string("deleted") != null || answer?.string("pending") != null || answer?.string("reason") == "not_temporary") {
        leftTemporary -= id
      }
    } catch (e: kotlinx.coroutines.CancellationException) {
      throw e
    } catch (e: Exception) {
      // Offline: tried again on the next connect.
    }
  }

  /** Forgets every thread, on unpairing. */
  suspend fun forget() {
    opening++
    wantedSession = null
    wantNew = false
    _transcript.value = null
    cache?.clear()
  }

  private suspend fun resync() = lock.withLock {
    val t = _transcript.value ?: return@withLock
    if (!t.replayGap) return@withLock
    try {
      adopt(gateway.call("session.resume", resumeParams(t.sessionId)).jsonObject)
    } catch (e: RpcException) {
      _error.value = e.describe()
    } catch (e: Exception) {
      // Offline: the next connect resubscribes.
    }
  }

  /** The screen opened the pane Hermes asked for (pane.reveal). */
  fun revealed() = _transcript.update { it?.let(TranscriptReducer::revealed) }

  private suspend fun resubscribe() = lock.withLock {
    _error.value = null
    val mine = opening
    // A copy from this phone isn't caught up but replaced.
    val current = _transcript.value?.takeUnless { it.cached }
    synchronized(bufferLock) { buffer = mutableListOf() }
    try {
      if (current != null) {
        catchUp(current, mine)
      } else if (wantNew) {
        val snapshot = gateway.call("session.create", createParams(wantedFolder)).jsonObject
        if (opening != mine) return@withLock
        wantNew = false
        adopt(snapshot, created = true)
      } else {
        val id = wantedSession ?: return@withLock
        try {
          val snapshot = gateway.call("session.resume", resumeParams(id)).jsonObject
          if (opening != mine) return@withLock
          adopt(snapshot)
        } catch (e: RpcException) {
          if (e.reason != "not_found") throw e
          cache?.remove(id)
          if (opening != mine) return@withLock
          // The remembered thread was deleted elsewhere: start a fresh one.
          adopt(gateway.call("session.create", createParams(wantedFolder)).jsonObject, created = true)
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
    reconcileSubagents()
    refreshProcesses()
    readControl()
  }

  /** Corrects the subagent cards from what Hermes says is live (subagent.list); best effort. */
  private suspend fun reconcileSubagents() {
    val id = _transcript.value?.sessionId ?: return
    val roster = try {
      gateway.call("subagent.list", buildJsonObject { put("session_id", id) }) as? JsonObject ?: return
    } catch (e: kotlinx.coroutines.CancellationException) {
      throw e
    } catch (e: Exception) {
      return // an older Hermes, or offline: the events stay as they were
    }
    _transcript.update { t -> t?.takeIf { it.sessionId == id }?.let { TranscriptReducer.subagentRoster(it, roster) } ?: t }
  }

  /** This thread's checkpoints, newest first (rollback.list); enabled is false when they're off. */
  suspend fun checkpoints(): Result<Pair<Boolean, List<Checkpoint>>> = threadCall("rollback.list") { r ->
    (r.bool("enabled") != false) to r.objects("checkpoints").mapNotNull { c ->
      c.string("hash")?.let { Checkpoint(it, c.string("timestamp").orEmpty(), c.string("message").orEmpty()) }
    }
  }

  /** What fills the context window (session.context_breakdown). */
  suspend fun contextBreakdown(): Result<ContextBreakdown> = threadCall("session.context_breakdown") { r -> ContextBreakdown.of(r) }

  /** What changed since a checkpoint (rollback.diff). */
  suspend fun checkpointDiff(hash: String): Result<CheckpointDiff> = threadCall("rollback.diff", { put("hash", hash) }) { r ->
    CheckpointDiff(r.string("stat").orEmpty(), r.string("diff").orEmpty())
  }

  private suspend fun <T> threadCall(
    method: String,
    params: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit = {},
    read: (JsonObject) -> T,
  ): Result<T> {
    val id = _transcript.value?.sessionId ?: return Result.failure(IllegalStateException("This thread isn't open yet."))
    return try {
      val r = gateway.call(method, buildJsonObject {
        put("session_id", id)
        params()
      }) as? JsonObject ?: JsonObject(emptyMap())
      Result.success(read(r))
    } catch (e: kotlinx.coroutines.CancellationException) {
      throw e
    } catch (e: RpcException) {
      Result.failure(IllegalStateException(if (e.code == -32601 || e.reason == "method_not_allowed") "This Hermes can't do that." else e.describe()))
    } catch (e: Exception) {
      Result.failure(IllegalStateException("Couldn't reach Hermes."))
    }
  }

  /**
   * Runs one goal, loop or heartbeat action (session.control: goal.pause, loop.stop, ...) and
   * shows the state Hermes answers with. Returns why it couldn't, or null.
   */
  suspend fun control(action: String, args: JsonObject? = null): String? =
    threadCall("session.control", { put("action", action); args?.let { put("args", it) } }) { r -> r.obj("control") }.fold(
      onSuccess = { c ->
        c?.let { _transcript.update { t -> t?.copy(control = Payloads.control(it)) } }
        null
      },
      onFailure = { it.message ?: "Couldn't reach Hermes." },
    )

  /**
   * Adds a subgoal for the judge to check, fenced to the goal the phone showed: Hermes 1.1 refuses
   * it if the goal changed or was set again since (expected_title, expected_created_at).
   */
  suspend fun addSubgoal(text: String, goal: Goal): String? = control(
    "subgoal.add",
    buildJsonObject {
      put("text", text.trim())
      put("expected_title", goal.title)
      goal.createdAt?.let { put("expected_created_at", it) }
    },
  )

  /** Reads the goal, loop and heartbeat (session.control.read); best effort, for a thread just opened. */
  private suspend fun readControl() {
    threadCall("session.control.read") { r -> r.obj("control") }.getOrNull()?.let { c ->
      _transcript.update { t -> t?.copy(control = Payloads.control(c)) }
    }
  }

  /** Reads the whole thread again, after something changed it outside a turn (a restore). */
  suspend fun reload() {
    val id = _transcript.value?.sessionId ?: return
    lock.withLock { runCatching { adopt(gateway.call("session.resume", resumeParams(id)).jsonObject) } }
  }

  /** Reads this thread's background processes (process.list); best effort. */
  suspend fun refreshProcesses() {
    val id = _transcript.value?.sessionId ?: return
    val list = try {
      gateway.call("process.list", buildJsonObject { put("session_id", id) }) as? JsonObject ?: return
    } catch (e: kotlinx.coroutines.CancellationException) {
      throw e
    } catch (e: Exception) {
      return
    }
    _transcript.update { t -> t?.takeIf { it.sessionId == id }?.let { TranscriptReducer.processRoster(it, list) } ?: t }
  }

  /** Kills one background process this thread started (process.kill). */
  suspend fun killProcess(processId: String) {
    val id = _transcript.value?.sessionId ?: return
    gateway.call(
      "process.kill",
      buildJsonObject {
        put("session_id", id)
        put("process_id", processId)
      },
    )
    refreshProcesses()
  }

  /** Stops one delegated child (subagent.interrupt), from its row in the thread. */
  suspend fun stopSubagent(subagentId: String) {
    val id = _transcript.value?.sessionId ?: return
    gateway.call(
      "subagent.interrupt",
      buildJsonObject {
        put("session_id", id)
        put("subagent_id", subagentId)
      },
    )
    reconcileSubagents()
  }

  /** [created] is true for a session this app just created, as gui, which shows reasoning already. */
  private suspend fun adopt(snapshot: JsonObject, created: Boolean = false) {
    // Of a copy, only a turn still running can have a message Hermes hasn't stored.
    val previous = _transcript.value?.takeIf { !it.cached || snapshot.bool("running") == true }
    val t = TranscriptReducer.fromSnapshot(snapshot).let { fresh -> previous?.let { TranscriptReducer.keepUnsaved(it, fresh) } ?: fresh }
    wantedSession = t.sessionId
    _transcript.value = t
    if (!created) showReasoning(t.sessionId, snapshot.obj("info")?.string("source"))
    onSessionOpened(t.sessionId)
  }

  /**
   * Hermes streams reasoning by default only to sessions created as gui or tui
   * (gateway/local_viewer_events.py:58-85); for others, e.g. one started in the CLI, ask for it.
   * Best effort: an older gateway without the switch still works, just without thinking.
   */
  private suspend fun showReasoning(sessionId: String, source: String?) {
    if (source == "gui" || source == "tui") return
    try {
      gateway.call(
        "config.set",
        buildJsonObject {
          put("session_id", sessionId)
          put("key", "show_reasoning")
          put("value", "on")
        },
      )
    } catch (e: RpcException) {
      // Not supported or refused: carry on without reasoning.
    }
  }

  /** Resubscribes and replays what was missed; falls back to a fresh snapshot. */
  private suspend fun catchUp(t: Transcript, mine: Int) {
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
    if (opening != mine) return
    if (since == null || since.bool("snapshot_required") == true) {
      adopt(snapshot)
      return
    }
    val events = since.objects("events").mapNotNull { GatewayEvent.parse(it) }
    _transcript.update { current ->
      val caught = events.fold(current ?: t) { acc, e -> TranscriptReducer.apply(acc, e) }
      // A turn that died while the phone was away (Hermes restarted, say) sends no end: trust the
      // snapshot's "not running", unless a turn started after it was taken (replayed or live).
      val sameTurn = caught.turnId == t.turnId && events.none { it.type == "message.start" }
      if (snapshot.bool("running") == false && sameTurn) TranscriptReducer.idle(caught) else caught
    }
  }

  /**
   * Sends a prompt. The message shows immediately (as [display], when a command expanded into
   * [text]) and is marked sent when the turn starts.
   */
  fun submit(
    text: String,
    display: String = text,
    images: List<String> = emptyList(),
    voice: VoiceTurn? = null,
    /** Sent while a turn runs, to wait behind it in Hermes' queue (Hermes 1.1). */
    waiting: Boolean = false,
    refused: (RpcException) -> Unit = {},
  ) {
    val t = _transcript.value ?: return
    val submissionId = "app-" + UUID.randomUUID()
    _transcript.value = TranscriptReducer.localSubmit(t, submissionId, display, images, waiting)
    scope.launch {
      try {
        val receipt = gateway.call(
          "prompt.submit",
          buildJsonObject {
            put("session_id", t.sessionId)
            put("text", text)
            put("submission_id", submissionId)
            voice?.let { v ->
              if (v.live) {
                put("surface", "voice-live")
                put("voice_context", v.context.takeLast(VoiceTurn.MAX_CONTEXT))
              } else {
                put("voice_turn", true)
              }
              if (v.interrupted) put("interrupted", true)
            }
          },
        ) as? JsonObject
        receipt?.string("admission_id")?.let { adm ->
          _transcript.update { cur -> cur?.let { TranscriptReducer.admitted(it, submissionId, adm) } }
        }
      } catch (e: Exception) {
        (e as? RpcException)?.let(refused)
        _transcript.update { it?.let { cur -> TranscriptReducer.submitFailed(cur, submissionId, (e as? RpcException)?.describe() ?: "offline") } }
      }
    }
  }

  /**
   * Edit or regenerate: cuts the thread just before the user message at [rowId] and sends [text]
   * in its place (prompt.submit with truncate_before_row_id and the consent Hermes asks for,
   * tui_gateway/methods_prompt.py). Returns why it couldn't, or null. A refusal reloads the thread,
   * so nothing stays cut that Hermes kept.
   */
  suspend fun rewind(rowId: Long, text: String): String? {
    val t = _transcript.value ?: return "This thread isn't open yet."
    if (t.running) return "Wait for Hermes to finish first."
    val (cut, dropped) = TranscriptReducer.cutBefore(t, rowId) ?: return "That message can't be changed yet."
    val submissionId = "app-" + UUID.randomUUID()
    _transcript.value = TranscriptReducer.localSubmit(cut, submissionId, text)
    return try {
      gateway.call(
        "prompt.submit",
        buildJsonObject {
          put("session_id", t.sessionId)
          put("text", text)
          put("submission_id", submissionId)
          put("truncate_before_row_id", rowId)
          put("confirm_truncate", true)
          if (cut.items.none { it is TranscriptItem.User }) put("confirm_empty_truncate", true)
          if (dropped > 1) put("confirm_deep_truncate", true)
        },
      )
      null
    } catch (e: kotlinx.coroutines.CancellationException) {
      throw e
    } catch (e: Exception) {
      lock.withLock {
        // Hermes refused it, so the edited message isn't kept across the reload (keepUnsaved).
        _transcript.value = t
        runCatching { adopt(gateway.call("session.resume", resumeParams(t.sessionId)).jsonObject) }
      }
      when ((e as? RpcException)?.code) {
        4018 -> "That message changed on another device. Try again."
        4009 -> "Wait for Hermes to finish first."
        else -> (e as? RpcException)?.describe() ?: "Couldn't reach Hermes."
      }
    }
  }

  /**
   * A new thread with this one's history through the row [throughRowId] (session.mutate branch).
   * Returns the new thread's session id, or why it couldn't.
   */
  suspend fun branch(throughRowId: Long?): Result<String> =
    when (val m = mutate("branch") { throughRowId?.let { put("through_message_id", it) } }) {
      is Mutation.Done -> m.result.string("branched_session_id")?.let { Result.success(it) }
        ?: Result.failure(IllegalStateException("Hermes didn't say where the branch went."))
      is Mutation.Refused -> Result.failure(IllegalStateException(m.message))
    }

  /**
   * A voice note to text, with Hermes' own speech-to-text (the hermes-android plugin). Throws
   * [VoiceUnavailable] when the plugin isn't there, [RpcException] for other refusals.
   */
  suspend fun transcribe(audio: ByteArray, ext: String): String {
    val reply = try {
      gateway.call(
        "plugin.hermes-android.transcribe",
        buildJsonObject {
          put("audio_base64", java.util.Base64.getEncoder().encodeToString(audio))
          put("ext", ext)
        },
      ) as? JsonObject
    } catch (e: RpcException) {
      if (e.code == METHOD_NOT_FOUND || e.reason == "method_not_allowed") throw VoiceUnavailable()
      throw e
    }
    reply?.string("error")?.let { throw VoiceFailed(it) }
    return reply?.string("text").orEmpty()
  }

  /** Queues [file] for this thread's next turn; the reply names where Hermes put it. */
  suspend fun attach(file: PickedFile): JsonObject {
    val t = _transcript.value ?: error("This thread isn't open yet.")
    if (file.bytes.size > Attachments.MAX_BYTES) throw FileTooLarge(Attachments.MAX_BYTES)
    val b64 = java.util.Base64.getEncoder().encodeToString(file.bytes)
    val method = Attachments.methodFor(file.mime)
    val params = buildJsonObject {
      put("session_id", t.sessionId)
      if (method == "file.attach") {
        put("data_url", "data:${file.mime};base64,$b64")
        put("name", file.name)
      } else {
        put("content_base64", b64)
        put("filename", file.name)
      }
    }
    return gateway.call(method, params) as? JsonObject ?: JsonObject(emptyMap())
  }

  /** Takes a queued image or clip back out. */
  suspend fun detach(path: String) {
    val t = _transcript.value ?: return
    gateway.call("image.detach", buildJsonObject {
      put("session_id", t.sessionId)
      put("path", path)
    })
  }

  /**
   * Adds [text] to the running turn (session.steer). If no agent can take it, Hermes says so with
   * delivered=false, and it goes as the next message instead; any other refusal is shown.
   */
  fun steer(text: String) {
    val t = _transcript.value ?: return
    val key = "steer-" + UUID.randomUUID()
    _transcript.update { it?.copy(items = it.items + TranscriptItem.User(key, text, pending = true, steer = true)) }
    fun drop() = _transcript.update { cur -> cur?.copy(items = cur.items.filterNot { it.key == key }) }
    fun sent() = _transcript.update { cur ->
      cur?.copy(items = cur.items.map { if (it.key == key && it is TranscriptItem.User) it.copy(pending = false) else it })
    }
    scope.launch {
      val result = try {
        gateway.call(
          "session.steer",
          buildJsonObject {
            put("session_id", t.sessionId)
            put("execution_generation", t.executionGeneration)
            put("text", text)
          },
        ).jsonObject
      } catch (e: RpcException) {
        drop()
        if (e.reason in RUN_GONE) submit(text) else _error.value = e.describe()
        return@launch
      } catch (_: Exception) {
        drop()
        _error.value = "Couldn't reach Hermes."
        return@launch
      }
      when {
        result.string("status") == "queued" || result.string("status") == "redirected" -> sent()
        result.bool("delivered") == false -> {
          drop()
          submit(text)
        }
        else -> {
          drop()
          _error.value = "Hermes didn't take that in. Send it again when the run ends."
        }
      }
    }
  }

  /**
   * Takes back a message waiting behind the running turn (prompt.cancel). Returns why it couldn't,
   * or null: once its own turn started, Hermes stops that turn instead, as Stop would.
   */
  suspend fun withdraw(item: TranscriptItem.User): String? {
    val adm = item.admissionId ?: return "It's still on its way to Hermes. Try again in a moment."
    return threadCall("prompt.cancel", { put("admission_id", adm) }) { r -> r }.fold(
      onSuccess = { r ->
        if (r.string("outcome") == "cancelled" || r.string("status") == "terminal") {
          _transcript.update { cur -> cur?.let { TranscriptReducer.withdrawn(it, item.key) } }
          null
        } else {
          "It had already started."
        }
      },
      onFailure = { it.message ?: "Couldn't reach Hermes." },
    )
  }

  /**
   * Hands a waiting message to the running turn now (prompt.steer_queued). If that turn then stops,
   * Hermes says whether a reply followed it (prompt.receipt steer_evidence), and the message says so.
   */
  suspend fun steerWaiting(item: TranscriptItem.User): String? {
    val adm = item.admissionId ?: return "It's still on its way to Hermes. Try again in a moment."
    val id = _transcript.value?.sessionId ?: return null
    return threadCall("prompt.steer_queued", { put("admission_id", adm) }) { r -> r }.fold(
      onSuccess = {
        _transcript.update { cur -> cur?.let { TranscriptReducer.steeredIn(it, item.key) } }
        scope.launch { noteSteer(id, item.key, adm) }
        null
      },
      onFailure = { it.message ?: "Couldn't reach Hermes." },
    )
  }

  private suspend fun noteSteer(sessionId: String, key: String, adm: String) {
    _transcript.first { it?.sessionId != sessionId || it.running == false }
    if (_transcript.value?.sessionId != sessionId) return
    val r = try {
      gateway.call("prompt.receipt", buildJsonObject { put("session_id", sessionId); put("admission_id", adm) }) as? JsonObject
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      null
    } ?: return
    val note = when (r.string("steer_evidence")) {
      "needs_confirmation" -> "The run stopped before Hermes answered this. Check what changed."
      "unknown" -> "The run stopped, and Hermes couldn't confirm it read this."
      else -> return // read, or the run went on to its end
    }
    _transcript.update { cur -> cur?.takeIf { it.sessionId == sessionId }?.let { TranscriptReducer.steerNote(it, key, note) } ?: cur }
  }

  /** The palette for this thread: the app's commands, Hermes' allowed ones and its skills. */
  suspend fun commandCatalog(): List<SlashCommand>? {
    val t = _transcript.value ?: return null
    return try {
      SlashCommands.fromCatalog(gateway.call("commands.catalog", buildJsonObject { put("session_id", t.sessionId) }).jsonObject)
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      null
    }
  }

  /**
   * Runs a Hermes command or skill with slash.exec. Its printed output goes into the thread; a
   * command Hermes expands into a message (a skill, /plan) is sent with its short form shown.
   */
  /**
   * Asks a side question (prompt.btw): Hermes answers from the thread so far, with no tools, and
   * the thread carries on. A waiting card shows until btw.complete brings the answer.
   */
  suspend fun btw(question: String): Result<Unit> = threadCall("prompt.btw", { put("text", question) }) { r ->
    val task = r.string("task_id") ?: return@threadCall
    val key = "side-$task"
    _transcript.update { t ->
      if (t == null || t.items.any { it.key == key }) t
      else t.copy(items = t.items + TranscriptItem.SideResult(key, SideKind.Btw, task, question, "", pending = true))
    }
  }

  suspend fun runCommand(text: String, hops: Int = 0): CommandOutcome {
    val t = _transcript.value ?: return CommandOutcome.Failed("Not connected to Hermes.")
    val command = text.trim()
    val outcome = try {
      val r = gateway.call(
        "slash.exec",
        buildJsonObject {
          put("session_id", t.sessionId)
          put("command", command)
        },
      ).jsonObject
      val message = r.string("message")
      when (r.string("type")) {
        "exec" -> CommandOutcome.Output(r.string("output").orEmpty())
        "send", "skill" -> if (message.isNullOrBlank()) {
          CommandOutcome.Failed("Hermes sent nothing to run.")
        } else {
          val display = r.string("display")?.takeIf { it.isNotBlank() } ?: command
          submit(message, display)
          CommandOutcome.Sent(display, r.string("notice")?.takeIf { it.isNotBlank() })
        }
        "prefill" -> CommandOutcome.Prefill(message.orEmpty())
        "alias" -> {
          val target = r.string("target")
          val args = SlashCommands.parse(command)?.second.orEmpty()
          if (target.isNullOrBlank() || hops >= MAX_ALIAS_HOPS) {
            CommandOutcome.Failed("That alias goes nowhere.")
          } else {
            return runCommand("/" + target.trimStart('/') + if (args.isEmpty()) "" else " $args", hops + 1)
          }
        }
        else -> CommandOutcome.Failed("Hermes answered in a way this app doesn't know yet.")
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: RpcException) {
      CommandOutcome.Failed(e.describe())
    } catch (_: Exception) {
      CommandOutcome.Failed("Couldn't reach Hermes.")
    }
    val shown = when (outcome) {
      is CommandOutcome.Output -> TranscriptItem.CommandResult("cmd-" + UUID.randomUUID(), command, outcome.text.ifBlank { "Done." })
      is CommandOutcome.Failed -> TranscriptItem.CommandResult("cmd-" + UUID.randomUUID(), command, outcome.message, isError = true)
      is CommandOutcome.Sent -> outcome.notice?.let { TranscriptItem.Notice("cmd-" + UUID.randomUUID(), it, isError = false) }
      is CommandOutcome.Prefill -> null
    }
    if (shown != null) {
      _transcript.update { cur ->
        // A sent command's notice goes above its message, as the desktop prints it.
        cur?.copy(items = if (outcome is CommandOutcome.Sent) cur.items.dropLast(1) + shown + cur.items.last() else cur.items + shown)
      }
    }
    return outcome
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

  /**
   * Answers a connections card: skip [skip] (target names), then Continue when [finish]. The bridge
   * lets the phone do only these; Hermes then sends connection.update with the new state.
   */
  fun respondConnection(opId: String, skip: List<String>, finish: Boolean) {
    val t = _transcript.value ?: return
    scope.launch {
      runCatching {
        gateway.call(
          "connection.respond",
          buildJsonObject {
            put("op_id", opId)
            put("owner", buildJsonObject { put("type", "session"); put("session_id", t.sessionId) })
            put(
              "result",
              buildJsonObject {
                if (skip.isNotEmpty()) {
                  put("targets", JsonArray(skip.map { name -> buildJsonObject { put("name", name); put("status", "skipped") } }))
                }
                if (finish) put("settled_by", "continue")
              },
            )
          },
        )
      }.onFailure { e -> _error.value = (e as? RpcException)?.describe() ?: "Couldn't reach Hermes." }
    }
  }

  /** Hides a Hermes notification on this phone. */
  fun dismissNotification(key: String) =
    _transcript.update { t -> t?.copy(notifications = t.notifications.filterNot { it.key == key }) }

  /**
   * The models this thread can switch to (model.options). explicit_only hides providers Hermes found
   * on its own, as the desktop picker does. [refresh] has Hermes ask every provider again, custom
   * endpoints' /v1/models included. Null when there's no thread or the call fails.
   */
  /**
   * What custom endpoints' own /models say their models cost, by provider slug and model; empty
   * when they say nothing, or the bridge predates it. It may wait on an endpoint: call it after the
   * picker has its models.
   */
  suspend fun endpointPrices(): Map<String, Map<String, String>> = try {
    ModelOptions.parsePrices(gateway.call("plugin.hermes-android.endpoint_prices", buildJsonObject {}).jsonObject)
  } catch (e: kotlinx.coroutines.CancellationException) {
    throw e
  } catch (e: Exception) {
    emptyMap()
  }

  suspend fun modelOptions(refresh: Boolean = false): ModelOptions? {
    val t = _transcript.value ?: return null
    return try {
      val r = gateway.call(
        "model.options",
        buildJsonObject {
          put("session_id", t.sessionId)
          put("explicit_only", true)
          if (refresh) put("refresh", true)
        },
      ).jsonObject
      ModelOptions.parse(r)
    } catch (e: RpcException) {
      null
    } catch (e: Exception) {
      null
    }
  }

  /**
   * Switches this thread to [model] (session.mutate operation model). Only this session changes;
   * Hermes' config stays as it is. Pass the [confirm] token from a [ModelSwitch.NeedsConfirmation].
   */
  suspend fun switchModel(model: String, provider: String, confirm: String? = null): ModelSwitch {
    val r = when (
      val m = mutate("model") {
        put("model", model)
        if (provider.isNotEmpty()) put("provider", provider)
        if (confirm != null) put("confirm", confirm)
      }
    ) {
      is Mutation.Done -> m.result
      is Mutation.Refused -> return ModelSwitch.Failed(m.message)
    }
    if (r.string("status") == "confirmation_required") {
      return ModelSwitch.NeedsConfirmation(
        model = r.string("target_model") ?: model,
        provider = r.string("target_provider") ?: provider,
        message = r.string("confirm_message").orEmpty(),
        warnings = r.objects("warnings").map { (it.string("title").orEmpty()) to (it.string("message").orEmpty()) },
        token = r.string("confirm") ?: return ModelSwitch.Failed("Hermes asked for a confirmation it can't take."),
      )
    }
    // session.info repaints the thread; paint now too, in case it is slow.
    _transcript.update { cur ->
      cur?.copy(
        model = ModelRoute(r.string("model") ?: model, r.string("provider") ?: provider, cur.model?.reasoningEffort.orEmpty()),
        revision = r.long("revision") ?: cur.revision,
      )
    }
    return ModelSwitch.Applied
  }

  /** Sets how hard the model thinks in this thread; null gives the choice back to Hermes' config. */
  suspend fun setReasoningEffort(effort: String?): String? {
    val m = mutate("reasoning") {
      if (effort == null) put("effort", JsonNull) else put("effort", effort)
    }
    if (m is Mutation.Refused) return m.message
    _transcript.update { cur -> cur?.copy(model = cur.model?.copy(reasoningEffort = effort.orEmpty())) }
    return null
  }

  /** Gives this thread the user's [title]; returns why it failed, if it did. */
  suspend fun rename(title: String): String? {
    val m = mutate("rename") { put("title", title.trim().take(FolderRepository.MAX_TITLE)) }
    if (m is Mutation.Refused) return m.message
    // Hermes' receipt has the title it kept, cleaned up.
    val kept = (m as Mutation.Done).result.string("title")?.takeIf { it.isNotBlank() } ?: title.trim()
    _transcript.update { cur -> cur?.copy(title = kept) }
    return null
  }

  /** Files this thread in folder [folderId], or in none with null; returns why it failed, if it did. */
  suspend fun moveToFolder(folderId: String?): String? {
    val m = mutate("sidebar") {
      put(
        "project_membership",
        buildJsonObject {
          if (folderId == null) {
            put("state", "detached")
          } else {
            put("state", "assigned")
            put("project_id", folderId)
          }
        },
      )
    }
    return (m as? Mutation.Refused)?.message
  }

  /**
   * Has Hermes replace the thread's older messages with a summary (session.mutate compress, what
   * /compress does), then reads the thread again. The receipt's summary says how it went
   * (agent/manual_compression_feedback.py): its headline, the request size before and after, a note.
   */
  suspend fun compress(): Result<Compression> {
    val m = mutate("compress", timeoutMs = COMPRESS_TIMEOUT_MS) {}
    if (m is Mutation.Refused) return Result.failure(IllegalStateException(m.message))
    reload()
    return Result.success(Compression.of((m as Mutation.Done).result.obj("summary")))
  }

  /**
   * Starts the thread over (session.mutate reset, what /new does in it): Hermes gives it a fresh
   * conversation under the same thread. Reads it again; returns why it couldn't, if it couldn't.
   */
  suspend fun reset(): String? {
    val m = mutate("reset") {}
    if (m is Mutation.Refused) return m.message
    reload()
    return null
  }

  /**
   * Marks the open thread read in Hermes when Hermes says it's unread (the plugin's thread_flags,
   * then session.mutate sidebar unread false), so the dot goes on every client. Best effort.
   */
  suspend fun markRead() {
    val t = _transcript.value?.takeUnless { it.cached || it.running } ?: return
    val unread = try {
      gateway.call(
        ThreadListRepository.FLAGS_METHOD,
        buildJsonObject { put("session_ids", JsonArray(listOf(kotlinx.serialization.json.JsonPrimitive(t.sessionId)))) },
      ).jsonObject.obj("flags")?.obj(t.sessionId)?.bool("unread") == true
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      false
    }
    if (unread) mutate("sidebar") { put("unread", false) }
  }

  private sealed interface Mutation {
    data class Done(val result: JsonObject) : Mutation
    data class Refused(val message: String) : Mutation
  }

  /**
   * Sends session.mutate with the thread's fences. If another change landed first, Hermes refuses with
   * the fresh ones (gateway/session_controls.py:1090-1096): retry once with them.
   */
  private suspend fun mutate(operation: String, timeoutMs: Long? = null, payload: JsonObjectBuilder.() -> Unit): Mutation {
    val t = _transcript.value ?: return Mutation.Refused("No thread is open.")
    var revision = t.revision
    var generation = t.executionGeneration
    // One id for both attempts: Hermes stores a receipt only for an applied mutation, so the
    // refused first try leaves none, and a retry after a lost reply returns the stored one.
    val requestId = "app-" + UUID.randomUUID()
    repeat(2) { attempt ->
      val params = buildJsonObject {
        put("session_id", t.sessionId)
        put("request_id", requestId)
        put("expected_revision", revision)
        put("expected_generation", generation)
        put("operation", operation)
        put("payload", buildJsonObject(payload))
      }
      try {
        val reply = if (timeoutMs == null) gateway.call("session.mutate", params) else gateway.callSlow("session.mutate", params, timeoutMs)
        return Mutation.Done(reply.jsonObject)
      } catch (e: RpcException) {
        val stale = e.reason in setOf("revision_conflict", "stale_revision", "stale_generation")
        if (attempt == 0 && stale) {
          val cur = _transcript.value
          revision = e.data?.long("revision") ?: cur?.revision ?: revision
          generation = e.data?.long("execution_generation") ?: cur?.executionGeneration ?: generation
          return@repeat
        }
        val message = when (e.reason) {
          "session_busy" -> "Wait for Hermes to finish first."
          "provider_reauth_required" -> "Sign in to that provider again on the Hermes host."
          "model_resolution_failed" -> "Hermes couldn't find that model."
          "invalid_project" -> "That folder is gone or archived."
          "unsupported_compress_options" -> "Hermes can't compress this thread that way."
          else -> e.describe()
        }
        return Mutation.Refused(message)
      } catch (e: Exception) {
        return Mutation.Refused("Couldn't reach Hermes.")
      }
    }
    return Mutation.Refused("Someone else changed this thread. Try again.")
  }

  fun clearError() {
    _error.value = null
  }
}

/**
 * A new thread: source gui, so it streams reasoning and gets the desktop tools the app maps to the
 * phone (previews, reactions, panes); the client label says it is this app (gateway/session_client.py).
 */
internal fun createParams(folderId: String? = null) = buildJsonObject {
  put("source", "gui")
  // Row metadata only: it files the thread, never reaches the prompt (contracts/canonical_sessions.py:27-28).
  folderId?.let { put("project_id", it) }
  put(
    "client",
    buildJsonObject {
      put("name", "hermes-android")
      put("version", BuildConfig.VERSION_NAME)
      put("kind", "mobile")
    },
  )
}

/** Asks for Hermes' display rows, so tool cards and reasoning come back with the history. */
internal fun resumeParams(sessionId: String) = buildJsonObject {
  put("session_id", sessionId)
  put("display_projection", true)
}

/** Steer refusals that mean the run it was for is gone: the words go as the next message instead. */
/** How long a compression may take: Hermes waits on the model for the summary. */
private const val COMPRESS_TIMEOUT_MS = 5 * 60_000L

/**
 * How a compression went, from Hermes' summary: [headline] as Hermes words it ("Compressed: 120 → 14
 * messages"), the approximate request size in tokens [before] and [after] (equal when nothing
 * changed), and Hermes' [note], if any. [changed] is false when nothing was removed.
 */
/**
 * A turn said on a call. A [live] one is GPT-Live handing the user's words to Hermes: it carries
 * the call's recent transcript as [context], which Hermes adds to the model's input only
 * (surface voice-live). A chained one is the user's own words, transcribed: Hermes may answer it
 * on its faster voice model (voice_turn). [interrupted]: the user talked over the last answer.
 */
data class VoiceTurn(val live: Boolean, val context: String = "", val interrupted: Boolean = false) {
  companion object {
    const val MAX_CONTEXT = 6000
  }
}

data class Compression(
  val headline: String,
  val before: Long?,
  val after: Long?,
  val note: String?,
  val changed: Boolean,
) {
  companion object {
    private val SIZES = Regex("""~([\d,]+)(?:\s*→\s*~([\d,]+))?""")

    fun of(summary: JsonObject?): Compression {
      val line = summary?.string("token_line").orEmpty()
      val sizes = SIZES.find(line)?.groupValues
      val before = sizes?.get(1)?.replace(",", "")?.toLongOrNull()
      val after = sizes?.get(2)?.takeIf { it.isNotEmpty() }?.replace(",", "")?.toLongOrNull() ?: before
      val failed = summary?.bool("aborted") == true || summary?.bool("refused_would_grow") == true ||
        summary?.bool("blocked_by_data_policy") == true
      return Compression(
        headline = summary?.string("headline")?.takeIf { it.isNotBlank() } ?: "Compressed",
        before = before,
        after = after,
        note = summary?.string("note")?.takeIf { it.isNotBlank() },
        changed = summary != null && !failed && summary.bool("noop") != true,
      )
    }
  }
}

private val RUN_GONE = setOf("steer_unavailable", "stale_generation", "unknown_execution", "execution_not_ready")

private const val MAX_ALIAS_HOPS = 3

/** Hermes has no hermes-android plugin to transcribe voice notes. */
class VoiceUnavailable : Exception("Voice notes need the hermes-android plugin on Hermes.")

/** Hermes couldn't turn the note into text. */
class VoiceFailed(why: String) : Exception("Couldn't transcribe it: $why")

/** JSON-RPC's code for an unknown method. */
private const val METHOD_NOT_FOUND = -32601

/** How long a thread must be still before its copy is written. */
private const val CACHE_AFTER = 1_000L
