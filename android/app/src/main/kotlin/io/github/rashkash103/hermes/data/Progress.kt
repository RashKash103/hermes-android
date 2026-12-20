package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.bridge.StateWrite
import io.github.rashkash103.hermes.core.rpc.GatewayJson
import io.github.rashkash103.hermes.core.rpc.RpcException
import io.github.rashkash103.hermes.core.rpc.double
import io.github.rashkash103.hermes.core.rpc.objects
import io.github.rashkash103.hermes.core.rpc.string
import io.github.rashkash103.hermes.core.rpc.ConnectionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/**
 * A progress tracker Hermes keeps with its show_progress tool (the plugin's progress.py): a title,
 * steps, maybe a percentage, a status and a note. It can move back as well as forward.
 */
data class Tracker(
  val ref: String,
  val sessionId: String?,
  val title: String,
  val status: Status,
  val steps: List<Step>,
  val percent: Double?,
  val note: String?,
  val hidden: Boolean,
  val version: Int,
  val startedAt: Double?,
  val updatedAt: Double?,
) {
  enum class Status(val wire: String) {
    Running("running"),
    Paused("paused"),
    Waiting("waiting"),
    Done("done"),
    Cancelled("cancelled"),
    Failed("failed"),
    ;

    val concluded get() = this == Done || this == Cancelled || this == Failed

    /** How it reads in a word or two, under the title. */
    val label: String get() = when (this) {
      Running -> "Working"
      Paused -> "Paused"
      Waiting -> "Waiting on you"
      Done -> "Done"
      Cancelled -> "Cancelled"
      Failed -> "Failed"
    }
  }

  enum class StepState(val wire: String) { Done("done"), Active("active"), Pending("pending"), Skipped("skipped"), Failed("failed") }

  data class Step(val label: String, val state: StepState)

  /** 0 to 1: the percentage when Hermes gives one, else the steps (a step under way counts half). */
  val fraction: Float get() {
    percent?.let { return (it / 100).toFloat().coerceIn(0f, 1f) }
    if (status == Status.Done) return 1f
    val counted = steps.filter { it.state != StepState.Skipped }
    if (counted.isEmpty()) return 0f
    val done = counted.count { it.state == StepState.Done } + counted.count { it.state == StepState.Active } * 0.5f
    return (done / counted.size).coerceIn(0f, 1f)
  }

  /** The step under way, or the first one not done. */
  val current: Step? get() = steps.firstOrNull { it.state == StepState.Active } ?: steps.firstOrNull { it.state == StepState.Pending }

  /** "Step 2 of 4", or "40%", or null with nothing to count. */
  val position: String? get() {
    val counted = steps.filter { it.state != StepState.Skipped }
    val at = current?.let { c -> counted.indexOf(c) }?.takeIf { it >= 0 }
    return when {
      status == Status.Done -> null
      at != null -> "Step ${at + 1} of ${counted.size}"
      percent != null -> "${percent.toInt()}%"
      else -> null
    }
  }

  companion object {
    private val REF = Regex("^[0-9a-f]{16}$")

    fun parse(o: JsonObject): Tracker? {
      val ref = o.string("ref")?.takeIf { REF.matches(it) } ?: return null
      val status = Status.entries.firstOrNull { it.wire == o.string("status") } ?: return null
      val steps = o.objects("steps").mapNotNull { s ->
        val label = s.string("label")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        Step(label, StepState.entries.firstOrNull { it.wire == s.string("state") } ?: StepState.Pending)
      }
      return Tracker(
        ref = ref,
        sessionId = o.string("session_id"),
        title = o.string("title")?.takeIf { it.isNotBlank() } ?: "Progress",
        status = status,
        steps = steps,
        percent = o.double("percent")?.coerceIn(0.0, 100.0),
        note = o.string("note")?.takeIf { it.isNotBlank() },
        hidden = (o["hidden"] as? JsonPrimitive)?.booleanOrNull == true,
        version = (o["version"] as? JsonPrimitive)?.intOrNull ?: 0,
        startedAt = o.double("started_at"),
        updatedAt = o.double("updated_at"),
      )
    }

    fun listOf(result: JsonObject): List<Tracker> = result.objects("trackers").mapNotNull(::parse)
  }
}

/** A tracker pinned to the thread list (and so to the lock screen): its ref and thread, never its title. */
@Serializable
data class ProgressPin(val ref: String, val thread: String? = null, val at: Long = 0)

/**
 * Trackers through the plugin (plugin.hermes-android.progress over the socket), and which are
 * pinned: kept in the user's state on the bridge, so every phone has the same, as refs only.
 */
class ProgressRepository(
  private val gateway: Gateway,
  private val remote: suspend () -> StateRemote?,
  /**
   * A pinned tracker changed (or was pinned): the lock screen shows it. Null: unpinned or gone,
   * and it comes off. The app does this itself while its socket is open; pushes do it otherwise.
   */
  private val onPinned: (ref: String, Tracker?) -> Unit = { _, _ -> },
) {
  private val _pins = MutableStateFlow<List<ProgressPin>>(emptyList())
  val pins: StateFlow<List<ProgressPin>> = _pins.asStateFlow()
  private val mutex = Mutex()

  /** A thread's trackers, newest first. Empty without the plugin. */
  suspend fun forThread(sessionId: String): List<Tracker> = read(buildJsonObject { put("session_id", sessionId) })

  /** Every current tracker, and those concluded in the last day. */
  suspend fun all(): List<Tracker> = read(JsonObject(emptyMap()))

  /** One tracker, or null when it's gone or unreadable. */
  suspend fun byRef(ref: String): Tracker? = read(buildJsonObject { put("ref", ref) }).firstOrNull()

  private suspend fun read(params: JsonObject): List<Tracker> = try {
    (gateway.call(METHOD, params) as? JsonObject)?.let(Tracker::listOf).orEmpty()
  } catch (e: CancellationException) {
    throw e
  } catch (_: RpcException) {
    emptyList()
  } catch (_: Exception) {
    emptyList()
  }

  /**
   * A thread's trackers as they change, newest first: read on each connect, then each change the
   * plugin announces (by ref) read again. Hidden ones are included; the screen decides.
   */
  fun watchThread(sessionId: String): Flow<List<Tracker>> = channelFlow {
    val known = MutableStateFlow<Map<String, Tracker>>(emptyMap())
    launch { known.collect { m -> send(m.values.sortedByDescending { it.updatedAt ?: 0.0 }) } }
    launch {
      gateway.events
        .filter { it.type == EVENT && (it.payload.string("session_id") ?: it.sessionId) == sessionId }
        .collect { e ->
          val ref = e.payload.string("ref") ?: return@collect
          val t = byRef(ref) ?: return@collect
          known.update { it + (ref to t) }
        }
    }
    gateway.connectedCount.collect {
      if (gateway.state.value == ConnectionState.Connected) {
        val list = forThread(sessionId)
        known.update { old -> old + list.associateBy { it.ref } }
      }
    }
  }

  /** Keeps the lock screen's pinned trackers current from the socket's change events. */
  fun followPinned(scope: kotlinx.coroutines.CoroutineScope) {
    scope.launch {
      gateway.events.filter { it.type == EVENT }.collect { e ->
        val ref = e.payload.string("ref") ?: return@collect
        if (isPinned(ref)) onPinned(ref, byRef(ref)?.takeIf { !it.hidden })
      }
    }
  }

  fun isPinned(ref: String) = _pins.value.any { it.ref == ref }

  /** The pins as the bridge has them. False when it couldn't be reached. */
  suspend fun loadPins(): Boolean {
    val r = remote() ?: return false
    return try {
      _pins.value = pinsOf(r.get().state)
      true
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      false
    }
  }

  /** Pins or unpins [ref]. Returns why it couldn't, or null. */
  suspend fun setPinned(ref: String, thread: String?, pinned: Boolean, now: Long = System.currentTimeMillis()): String? = mutex.withLock {
    val r = remote() ?: return@withLock "Pins need the bridge; pair this phone first."
    try {
      var current = r.get()
      repeat(MAX_TRIES) {
        val list = pinsOf(current.state)
        val next = if (pinned) (listOf(ProgressPin(ref, thread, now)) + list.filterNot { it.ref == ref }).take(MAX_PINS) else list.filterNot { it.ref == ref }
        val state = JsonObject(current.state + (KEY to GatewayJson.encodeToJsonElement(next)))
        when (val w = r.put(current.revision, state)) {
          is StateWrite.Saved -> {
            _pins.value = next
            onPinned(ref, if (pinned) byRef(ref)?.takeIf { !it.hidden } else null)
            return@withLock null
          }
          is StateWrite.Conflict -> current = w.current
        }
      }
      "Another phone kept changing the pins; try again."
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      "Couldn't reach the bridge."
    }
  }

  companion object {
    const val METHOD = "plugin.hermes-android.progress"
    const val EVENT = "plugin.hermes-android.progress.updated"
    const val KEY = "progress_pins"
    const val MAX_PINS = 8
    private const val MAX_TRIES = 3

    internal fun pinsOf(state: JsonObject): List<ProgressPin> = runCatching {
      (state[KEY] as? JsonArray).orEmpty().mapNotNull { runCatching { GatewayJson.decodeFromJsonElement<ProgressPin>(it) }.getOrNull() }
    }.getOrDefault(emptyList())
  }
}

/**
 * A show_progress call that finished, cancelled or failed its tracker: the transcript shows it as
 * a summary card rather than a step. Hermes' stored transcript keeps the arguments, not the result,
 * so the title falls back to the progress id in words.
 */
data class ProgressConclusion(val progressId: String, val title: String, val status: Tracker.Status, val done: Int?, val total: Int?, val note: String?) {
  companion object {
    const val TOOL = "show_progress"

    fun of(tool: TranscriptItem.Tool): ProgressConclusion? {
      if (tool.name != TOOL || tool.status == ToolStatus.Failed) return null
      val args = tool.args ?: return null
      val out = tool.output?.takeIf { it.length <= 4096 && it.trimStart().startsWith("{") }
        ?.let { runCatching { GatewayJson.parseToJsonElement(it) as? JsonObject }.getOrNull() }
      if (out?.containsKey("error") == true) return null
      val status = Tracker.Status.entries.firstOrNull { it.wire == (out?.string("status") ?: args.string("status")) } ?: return null
      if (!status.concluded) return null
      val id = args.string("progress_id") ?: out?.string("progress_id") ?: return null
      val title = out?.string("title") ?: args.string("title") ?: words(id)
      fun count(k: String) = (out?.get(k) as? JsonPrimitive)?.intOrNull
      return ProgressConclusion(id, title, status, count("steps_done"), count("steps_total"), args.string("note"))
    }

    /** "ship-the-fix" as "Ship the fix". */
    internal fun words(id: String) = id.replace('-', ' ').replace('_', ' ').trim().replaceFirstChar { it.uppercase() }.ifEmpty { "Progress" }
  }
}
