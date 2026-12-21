package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.bridge.StateWrite
import io.github.rashkash103.hermes.core.rpc.GatewayJson
import io.github.rashkash103.hermes.core.rpc.objects
import io.github.rashkash103.hermes.core.rpc.string
import io.github.rashkash103.hermes.ui.artifacts.Artifact
import io.github.rashkash103.hermes.ui.artifacts.ArtifactBlocks
import io.github.rashkash103.hermes.ui.artifacts.ArtifactKind
import io.github.rashkash103.hermes.ui.artifacts.ReplyPart
import io.github.rashkash103.hermes.ui.artifacts.ToolArtifacts
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put

/**
 * An artifact pinned to the thread list. The bridge keeps only this, in the user's state, so every
 * phone has the same pins: the thread, a hash of the artifact's id (never its title or content:
 * the state holds no message text), its kind and when it was pinned.
 */
@Serializable
data class Pin(val thread: String, val ref: String, val kind: String, val at: Long) {
  val key: String get() = "$thread/$ref"
}

/** A pin and the artifact as this phone last read it, or null before it has been read here. */
data class PinnedArtifact(val pin: Pin, val artifact: Artifact?)

/** Where a phone keeps each pinned artifact's latest content, and the pin list for offline starts. */
interface PinCache {
  /** Removes everything cached. */
  suspend fun clear()

  suspend fun read(name: String): String?

  suspend fun write(name: String, text: String)

  suspend fun delete(name: String)
}

class FilePinCache(private val dir: File) : PinCache {
  override suspend fun clear() = withContext(Dispatchers.IO) { dir.deleteRecursively(); Unit }

  private fun file(name: String) = File(dir, name.filter { it.isLetterOrDigit() || it == '-' || it == '_' } + ".json")

  override suspend fun read(name: String) = withContext(Dispatchers.IO) { file(name).takeIf { it.exists() }?.readText() }

  override suspend fun write(name: String, text: String) = withContext(Dispatchers.IO) {
    dir.mkdirs()
    val tmp = File(dir, "$name.tmp")
    tmp.writeText(text)
    tmp.renameTo(file(name))
    Unit
  }

  override suspend fun delete(name: String) = withContext(Dispatchers.IO) { file(name).delete(); Unit }
}

/**
 * The user's pinned artifacts. Pinning and unpinning write to the bridge's state (merged on top of
 * whatever another phone wrote); the content comes from the thread with session.transcript, which
 * reads the stored conversation without attaching to it, and is cached so pins open offline.
 */
class PinRepository(
  private val remote: suspend () -> StateRemote?,
  private val gateway: Gateway,
  private val cache: PinCache,
  private val live: LiveArtifacts = LiveArtifacts(gateway),
) {
  private val _pins = MutableStateFlow<List<PinnedArtifact>>(emptyList())
  val pins: StateFlow<List<PinnedArtifact>> = _pins.asStateFlow()

  private val mutex = Mutex()
  private var loaded = false

  /** The pins as last seen, then the bridge's. False when the bridge couldn't be reached. */
  suspend fun load(): Boolean {
    if (!loaded) {
      loaded = true
      cache.read(INDEX)?.let { text -> runCatching { decodePins(GatewayJson.parseToJsonElement(text)) }.getOrNull() }?.let { show(it) }
    }
    val r = remote() ?: return false
    return try {
      show(pinsOf(r.get().state))
      // The plugin's newest copy of each, so the cards show today's numbers; a pin it doesn't have
      // and this phone hasn't read (pinned on another phone) comes from its thread.
      for (p in _pins.value) {
        val newer = live.byRef(p.pin.ref)
        if (newer != null) store(p.pin, newer) else if (p.artifact == null) refresh(p.pin.key)
      }
      // Then the live ones, by their own scripts; the plugin skips any still fresh.
      for (p in _pins.value) {
        val id = p.artifact?.takeIf { it.live != null }?.id ?: continue
        live.refresh(id).artifact?.let { store(p.pin, it) }
      }
      true
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      false
    }
  }

  /** The pins and their content as this phone last saw them, from its cache alone: the widget's picker. */
  suspend fun cached(): List<PinnedArtifact> =
    cache.read(INDEX)?.let { text -> runCatching { decodePins(GatewayJson.parseToJsonElement(text)) }.getOrNull() }
      .orEmpty().map { PinnedArtifact(it, readArtifact(it)) }

  /** Drops the cached pins and their content, when the phone unpairs. */
  suspend fun forget() {
    cache.clear()
    loaded = false
    _pins.value = emptyList()
  }

  fun isPinned(thread: String, artifact: Artifact): Boolean =
    refOf(artifact.pinId).let { ref -> _pins.value.any { it.pin.ref == ref && (it.pin.thread == thread || artifact.id != null) } }

  /** Pins [artifact] of [thread]. Returns why it couldn't, or null. */
  suspend fun pin(thread: String, given: Artifact, now: Long = System.currentTimeMillis()): String? {
    // A kept artifact may not have been read yet: keep its content, not an empty copy.
    val artifact = if (given.source.isEmpty()) given.id?.let { live.byId(it) } ?: given else given
    val pin = Pin(thread, refOf(artifact.pinId), artifact.kind.name, now)
    store(pin, artifact)
    // One pin per artifact: a tool artifact's id is the same in every thread that revised it.
    return mutate { list -> if (list.any { it.key == pin.key }) list else (listOf(pin) + list.filterNot { it.ref == pin.ref }).take(MAX_PINS) }
  }

  /** Unpins it. Returns why it couldn't, or null. */
  suspend fun unpin(key: String): String? {
    val failure = mutate { list -> list.filterNot { it.key == key } }
    if (failure == null) cache.delete(cacheName(key))
    return failure
  }

  /** Keeps the cached content of [thread]'s pins up to date from a transcript the app already has. */
  suspend fun remember(thread: String, items: List<TranscriptItem>) {
    val mine = _pins.value.filter { it.pin.thread == thread }
    if (mine.isEmpty()) return
    val found = latest(items)
    for (p in mine) found[p.pin.ref]?.let { a -> if (a != p.artifact) store(p.pin, a) }
  }

  /** Reads the pin's thread for the artifact's newest version. Null when it's gone or unreachable. */
  suspend fun refresh(key: String): Artifact? {
    val pin = _pins.value.firstOrNull { it.pin.key == key }?.pin ?: return null
    // The plugin's copy first: it follows revisions from any thread. Fenced blocks, or a Hermes
    // without the plugin's store, come from the thread itself.
    live.byRef(pin.ref)?.let { a ->
      store(pin, a)
      return a
    }
    val rows = ArrayList<JsonObject>()
    var cursor: String? = null
    return try {
      var pages = 0
      while (pages++ < MAX_PAGES) {
        val page = gateway.call(
          "session.transcript",
          buildJsonObject {
            put("session_id", pin.thread)
            put("order", "latest")
            put("limit", PAGE)
            cursor?.let { put("cursor", it) }
          },
        ) as? JsonObject ?: break
        // Each page is older than the last, and oldest first within itself.
        rows.addAll(0, page.objects("rows"))
        cursor = page.string("next_cursor") ?: break
      }
      val items = TranscriptReducer.fromSnapshot(buildJsonObject { put("display_messages", JsonArray(rows)) }).items
      latest(items)[pin.ref]?.also { store(pin, it) }
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      null
    }
  }

  private suspend fun mutate(change: (List<Pin>) -> List<Pin>): String? = mutex.withLock {
    val r = remote() ?: return@withLock "Pins need the bridge; pair this phone first."
    try {
      var current = r.get()
      repeat(MAX_TRIES) {
        val next = change(pinsOf(current.state))
        val state = JsonObject(current.state + (KEY to GatewayJson.encodeToJsonElement(next)))
        when (val w = r.put(current.revision, state)) {
          is StateWrite.Saved -> {
            show(next)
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

  private suspend fun show(list: List<Pin>) {
    cache.write(INDEX, GatewayJson.encodeToJsonElement(list).toString())
    _pins.value = list.map { pin -> PinnedArtifact(pin, readArtifact(pin) ?: _pins.value.firstOrNull { it.pin.key == pin.key }?.artifact) }
  }

  private suspend fun store(pin: Pin, artifact: Artifact) {
    cache.write(
      cacheName(pin.key),
      buildJsonObject {
        put("kind", artifact.kind.name)
        put("source", artifact.source)
        put("title", artifact.title)
        put("version", artifact.version)
        artifact.id?.let { put("id", it) }
      }.toString(),
    )
    _pins.update { list -> list.map { if (it.pin.key == pin.key) it.copy(artifact = artifact) else it } }
  }

  private suspend fun readArtifact(pin: Pin): Artifact? = runCatching {
    val o = GatewayJson.parseToJsonElement(cache.read(cacheName(pin.key)) ?: return null) as JsonObject
    Artifact(
      ArtifactKind.valueOf(o.string("kind")!!),
      o.string("source")!!,
      o.string("title"),
      (o["version"] as? JsonPrimitive)?.content?.toIntOrNull() ?: 1,
      o.string("id"),
    )
  }.getOrNull()

  companion object {
    const val KEY = "pins"
    const val MAX_PINS = 24
    private const val INDEX = "pins-index"
    private const val MAX_TRIES = 3
    private const val MAX_PAGES = 5
    private const val PAGE = 200

    fun refOf(pinId: String): String =
      MessageDigest.getInstance("SHA-256").digest(pinId.toByteArray()).take(8).joinToString("") { "%02x".format(it) }

    private fun cacheName(key: String) = "pin-" + refOf(key)

    internal fun pinsOf(state: JsonObject): List<Pin> = runCatching { decodePins(state[KEY] ?: return emptyList()) }.getOrDefault(emptyList())

    private fun decodePins(e: kotlinx.serialization.json.JsonElement): List<Pin> =
      (e as? JsonArray).orEmpty().mapNotNull { runCatching { GatewayJson.decodeFromJsonElement<Pin>(it) }.getOrNull() }
        // One artifact, one pin: state written before pins were matched by ref can hold two.
        .distinctBy { it.ref }

    /** Each artifact in [items] by its pin ref: the newest version of a tool artifact, and every fenced block. */
    internal fun latest(items: List<TranscriptItem>): Map<String, Artifact> {
      val versions = ToolArtifacts.versions(items)
      val out = HashMap<String, Artifact>()
      for (item in items) {
        when (item) {
          // A kept artifact has no content in the thread: the plugin's copy is the one.
          is TranscriptItem.Tool -> ToolArtifacts.of(item, versions[item.key] ?: 1)?.takeIf { it.source.isNotEmpty() }?.let { out[refOf(it.pinId)] = it }
          is TranscriptItem.Assistant -> ArtifactBlocks.split(item.text).forEach { part ->
            if (part is ReplyPart.Block) out[refOf(part.artifact.pinId)] = part.artifact
          }
          else -> Unit
        }
      }
      return out
    }
  }
}
