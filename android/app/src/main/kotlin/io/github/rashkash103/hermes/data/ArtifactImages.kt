package io.github.rashkash103.hermes.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import android.util.LruCache
import io.github.rashkash103.hermes.core.rpc.string
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Pictures a dashboard names (cover art), fetched by the hermes-android plugin, never by the phone:
 * loading a model-written URL here would tell its server the user's address. Kept in memory and in
 * the app's cache folder, so a cover is fetched once.
 */
class ArtifactImages(private val gateway: Gateway, private val dir: File) {
  private val memory = object : LruCache<String, Bitmap>(MEMORY_BYTES) {
    override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
  }
  private val locks = HashMap<String, Mutex>()

  /** The picture at [url], at most [maxSide] pixels on its long side, or null when it can't be had
   *  (no plugin, refused, offline). */
  /** [url] if it's already in memory, for a card scrolled back into view to show at once. */
  fun peek(url: String, maxSide: Int = MAX_SIDE): Bitmap? = memory.get(if (maxSide == MAX_SIDE) url else "$url\u0000$maxSide")

  suspend fun load(url: String, maxSide: Int = MAX_SIDE): Bitmap? {
    val key = if (maxSide == MAX_SIDE) url else "$url\u0000$maxSide"
    memory.get(key)?.let { return it }
    val lock = synchronized(locks) { locks.getOrPut(url) { Mutex() } }
    return lock.withLock {
      memory.get(key) ?: (fromDisk(url, maxSide) ?: fetch(url, maxSide))?.also { memory.put(key, it) }
    }
  }

  private suspend fun fromDisk(url: String, maxSide: Int): Bitmap? = withContext(Dispatchers.IO) {
    file(url).takeIf { it.exists() }?.readBytes()?.let { decode(it, maxSide) }
  }

  private suspend fun fetch(url: String, maxSide: Int): Bitmap? {
    val r = try {
      gateway.call(METHOD, buildJsonObject { put("url", url) }) as? JsonObject
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      null
    } ?: return null
    val bytes = r.string("data_base64")?.let { runCatching { Base64.decode(it, Base64.DEFAULT) }.getOrNull() } ?: return null
    val bitmap = decode(bytes, maxSide) ?: return null
    withContext(Dispatchers.IO) {
      runCatching {
        dir.mkdirs()
        file(url).writeBytes(bytes)
      }
    }
    return bitmap
  }

  private fun file(url: String) = cachedFile(dir, url)

  companion object {
    const val METHOD = "plugin.hermes-android.image"
    private const val MEMORY_BYTES = 24 * 1024 * 1024
    private const val MAX_SIDE = 720

    /** Where a picture fetched from [url] is kept in [dir]; the widget reads it from there. */
    fun cachedFile(dir: File, url: String) =
      File(dir, MessageDigest.getInstance("SHA-256").digest(url.toByteArray()).joinToString("") { "%02x".format(it) })

    /** Decodes at most [maxSide] pixels on the long side: a cover is never shown larger. */
    internal fun decode(bytes: ByteArray, maxSide: Int = MAX_SIDE): Bitmap? {
      val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
      BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
      if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
      var sample = 1
      while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
      return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }
  }
}
