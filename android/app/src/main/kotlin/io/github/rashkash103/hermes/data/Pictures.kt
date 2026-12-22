package io.github.rashkash103.hermes.data

import android.util.Base64
import android.util.LruCache
import io.github.rashkash103.hermes.core.rpc.RpcException
import io.github.rashkash103.hermes.core.rpc.bool
import io.github.rashkash103.hermes.core.rpc.double
import io.github.rashkash103.hermes.core.rpc.obj
import io.github.rashkash103.hermes.core.rpc.objects
import io.github.rashkash103.hermes.core.rpc.string
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/** A picture made by Hermes' image tool from the phone, kept for the Library (plugin pictures.py). */
data class Picture(val id: String, val prompt: String, val shape: PictureShape, val at: Double?) {
  companion object {
    fun parse(o: JsonObject): Picture? = Picture(
      o.string("id")?.takeIf { it.startsWith("p_") } ?: return null,
      o.string("prompt").orEmpty(),
      PictureShape.entries.firstOrNull { it.wire == o.string("shape") } ?: PictureShape.Square,
      o.double("created_at"),
    )
  }
}

enum class PictureShape(val wire: String, val label: String, val ratio: Float) {
  Square("square", "Square", 1f),
  Landscape("landscape", "Wide", 16f / 9f),
  Portrait("portrait", "Tall", 9f / 16f),
}

/** What the Library shows of pictures: whether Hermes can make one, and those it made. */
data class PictureShelf(val canMake: Boolean, val pictures: List<Picture>)

@Singleton
class PictureRepository @Inject constructor(private val gateway: Gateway) {
  private val cache = object : LruCache<String, ByteArray>(24 * 1024 * 1024) {
    override fun sizeOf(key: String, value: ByteArray) = value.size
  }

  /** The shelf, or null when this Hermes or bridge has no pictures yet (an older plugin). */
  suspend fun shelf(): PictureShelf? = try {
    val o = gateway.call(PREFIX + "pictures").jsonObject
    if (o.string("error") != null) null else PictureShelf(o.bool("available") == true, o.objects("pictures").mapNotNull(Picture::parse))
  } catch (e: RpcException) {
    if (e.code == METHOD_NOT_FOUND || e.reason == "method_not_allowed") null else throw e
  }

  /** Has Hermes make a picture: it can take a minute or two. Throws with Hermes' reason. */
  suspend fun make(prompt: String, shape: PictureShape): Picture {
    val o = gateway.callSlow(
      PREFIX + "make_image",
      buildJsonObject { put("prompt", prompt.trim().take(MAX_PROMPT)); put("shape", shape.wire) },
      MAKE_TIMEOUT_MS,
    ).jsonObject
    o.string("error")?.let { throw RpcException(-1, it, null) }
    return o.obj("picture")?.let(Picture::parse) ?: throw RpcException(-1, "Hermes sent no picture", null)
  }

  /** The picture's bytes, kept in memory for the next look. */
  suspend fun bytes(id: String): ByteArray {
    cache.get(id)?.let { return it }
    val o = gateway.call(PREFIX + "picture", buildJsonObject { put("id", id) }).jsonObject
    o.string("error")?.let { throw RpcException(-1, it, null) }
    val data = Base64.decode(o.string("data") ?: throw RpcException(-1, "Hermes sent no picture", null), Base64.DEFAULT)
    cache.put(id, data)
    return data
  }

  suspend fun delete(id: String) {
    val o = gateway.call(PREFIX + "delete_picture", buildJsonObject { put("id", id) }).jsonObject
    o.string("error")?.let { throw RpcException(-1, it, null) }
    cache.remove(id)
  }

  companion object {
    private const val PREFIX = "plugin.hermes-android."
    const val MAX_PROMPT = 2000
    private const val MAKE_TIMEOUT_MS = 300_000L
    private const val METHOD_NOT_FOUND = -32601
  }
}
