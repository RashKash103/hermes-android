package io.github.rashkash103.hermes.data

import android.content.Context
import android.graphics.Bitmap
import android.util.Base64
import android.util.LruCache
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.rashkash103.hermes.core.rpc.string
import java.io.File
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Pictures in the user's own messages. Hermes keeps each one a message carries under
 * `native-inputs/<sha256>/<name>` and saves the message with an `@image:<path>` line per picture
 * after the text ([ImageRefs]). This phone keeps the ones it sent, by that hash, so they show at
 * once and offline; others (sent from the desktop, say) come from the hermes-android plugin, and
 * are kept too. All in the app's own storage, which is never backed up.
 */
@Singleton
class ChatImages(private val gateway: Gateway, private val dir: File) {
  @Inject constructor(gateway: Gateway, @ApplicationContext context: Context) : this(gateway, File(context.filesDir, "chat-images"))

  private val memory = object : LruCache<String, Bitmap>(MEMORY_BYTES) {
    override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
  }
  private val locks = HashMap<String, Mutex>()

  /** Keeps [bytes], a picture this phone is sending, and returns how a message names it. */
  suspend fun keep(bytes: ByteArray): String {
    val digest = sha256(bytes)
    withContext(Dispatchers.IO) { save(digest, bytes) }
    return LOCAL + digest
  }

  /** The picture [ref] names (a Hermes path or one [keep] returned), at most [maxSide] on its long
   *  side, or null when it can't be had: not this phone's, and no plugin, offline or gone. */
  /** [ref] at [maxSide] if it's already in memory: a row scrolled back into view shows it at once. */
  fun peek(ref: String, maxSide: Int = THUMB_SIDE): Bitmap? = ImageRefs.digest(ref)?.let { memory.get("$it/$maxSide") }

  suspend fun load(ref: String, maxSide: Int = THUMB_SIDE): Bitmap? {
    val digest = ImageRefs.digest(ref) ?: return null
    val key = "$digest/$maxSide"
    memory.get(key)?.let { return it }
    val lock = synchronized(locks) { locks.getOrPut(digest) { Mutex() } }
    return lock.withLock {
      memory.get(key) ?: (fromDisk(digest, maxSide) ?: fetch(ref, digest, maxSide))?.also { memory.put(key, it) }
    }
  }

  private suspend fun fromDisk(digest: String, maxSide: Int): Bitmap? = withContext(Dispatchers.IO) {
    file(digest).takeIf { it.exists() }?.readBytes()?.let { ArtifactImages.decode(it, maxSide) }
  }

  private suspend fun fetch(ref: String, digest: String, maxSide: Int): Bitmap? {
    if (ref.startsWith(LOCAL)) return null
    val r = try {
      gateway.call(METHOD, buildJsonObject { put("path", ref) }) as? JsonObject
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      null
    } ?: return null
    val bytes = r.string("data_base64")?.let { runCatching { Base64.decode(it, Base64.DEFAULT) }.getOrNull() } ?: return null
    // The picture the message named, and no other.
    if (sha256(bytes) != digest) return null
    val bitmap = ArtifactImages.decode(bytes, maxSide) ?: return null
    withContext(Dispatchers.IO) { save(digest, bytes) }
    return bitmap
  }

  private fun save(digest: String, bytes: ByteArray) {
    runCatching {
      dir.mkdirs()
      val f = file(digest)
      if (!f.exists()) {
        val tmp = File(dir, "$digest.tmp")
        tmp.writeBytes(bytes)
        tmp.renameTo(f)
      }
      dir.listFiles { x -> x.extension == "img" }.orEmpty().sortedByDescending { it.lastModified() }.drop(MAX_FILES).forEach { it.delete() }
    }
  }

  /** Forgets every picture, on unpairing. */
  suspend fun clear() {
    memory.evictAll()
    withContext(Dispatchers.IO) { dir.deleteRecursively() }
  }

  private fun file(digest: String) = File(dir, "$digest.img")

  companion object {
    const val METHOD = "plugin.hermes-android.input_image"

    /** How [keep] names a picture before Hermes has a path for it. */
    const val LOCAL = "sha256:"
    const val THUMB_SIDE = 720
    const val FULL_SIDE = 2048
    private const val MEMORY_BYTES = 32 * 1024 * 1024
    private const val MAX_FILES = 300

    fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
  }
}

/** The `@image:` lines Hermes saves a message's pictures as (tui_gateway/session_history.py). */
object ImageRefs {
  // A value is quoted when it has spaces or brackets (agent/context_references.py format_reference_value).
  private val REF = Regex("@image:(`[^`\\n]+`|\"[^\"\\n]+\"|'[^'\\n]+'|\\S+)")
  private val DIGEST = Regex("[0-9a-f]{64}")

  /** Hermes' own line for a picture sent with nothing typed, which the picture itself shows. */
  private val NOTE = Regex("\\[User attached image: [^\\]\\n]+]")

  /** [text] without its trailing `@image:` lines, and the paths they name, in order. */
  fun split(text: String): Pair<String, List<String>> {
    val lines = text.trimEnd().lines().toMutableList()
    val paths = ArrayDeque<String>()
    // The text-only projection adds a "[screenshot]" stand-in per picture.
    while (lines.lastOrNull()?.trim() == "[screenshot]") lines.removeAt(lines.lastIndex)
    while (lines.isNotEmpty()) {
      val m = REF.matchEntire(lines.last().trim()) ?: break
      val v = m.groupValues[1]
      paths.addFirst(if (v.length >= 2 && v.first() in "`\"'" && v.last() == v.first()) v.substring(1, v.length - 1) else v)
      lines.removeAt(lines.lastIndex)
    }
    if (paths.isEmpty()) return text to emptyList()
    val caption = lines.filterNot { NOTE.matches(it.trim()) }.joinToString("\n").trim()
    return caption to paths.toList()
  }

  /** The hash a picture's name carries: its `native-inputs/<sha256>` folder, or a phone's own name. */
  fun digest(ref: String): String? {
    if (ref.startsWith(ChatImages.LOCAL)) return ref.removePrefix(ChatImages.LOCAL).takeIf { DIGEST.matches(it) }
    val parts = ref.split('/')
    return parts.getOrNull(parts.size - 2)?.takeIf { parts.getOrNull(parts.size - 3) == "native-inputs" && DIGEST.matches(it) }
  }
}
