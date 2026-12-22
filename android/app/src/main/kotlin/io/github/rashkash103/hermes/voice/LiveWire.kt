package io.github.rashkash103.hermes.voice

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * GPT-Live's two data-channel dialects, as Hermes Desktop speaks them
 * (apps/desktop/src/lib/voice-live-wire.ts): the API key's Live API takes `session.*` events, the
 * ChatGPT sign-in's call takes the frameless protocol. The call speaks the Live API's shape and
 * translates at the wire.
 */
object LiveWire {
  /** The frameless protocol's limit per append, in UTF-8 bytes. */
  private const val FRAMELESS_APPEND_BYTES = 500

  private val framelessChannel = mapOf(
    "session.commentary.append" to "speakable",
    "session.instructions.append" to "commentary",
    "session.thinking.append" to "commentary",
  )
  private val framelessRenamed = mapOf(
    "session.input_audio.mute" to "input_audio.pause",
    "session.input_audio.unmute" to "input_audio.resume",
  )

  /** The frames to send for one event (a long append splits on the frameless protocol). */
  fun encode(frameless: Boolean, event: JsonObject): List<JsonObject> {
    if (!frameless) return listOf(event)
    val type = event.str("type")
    framelessChannel[type]?.let { channel ->
      val delegation = event.str("delegation_id").ifEmpty { null }
      val id = event.str("event_id").ifEmpty { null }
      return chunkUtf8(event.str("content"), FRAMELESS_APPEND_BYTES).mapIndexed { i, piece ->
        buildJsonObject {
          id?.let { put("event_id", if (i == 0) it else "${it}_$i") }
          if (delegation != null) {
            put("type", "delegation.context.append")
            put("delegation_item_id", delegation)
          } else {
            put("type", "session.context.append")
          }
          put("channel", channel)
          put("content", buildJsonArray { add(buildJsonObject { put("type", "input_text"); put("text", piece) }) })
        }
      }
    }
    framelessRenamed[type]?.let { renamed -> return listOf(JsonObject(event + ("type" to JsonPrimitive(renamed)))) }
    return listOf(event)
  }

  /** A server event, in the Live API's shape. */
  fun decode(event: JsonObject): JsonObject = when (event.str("type")) {
    "delegation.created" -> {
      val item = event["item"] as? JsonObject
      // Only a client-targeted delegation is the phone's to answer.
      if (item?.str("type") == "delegation" && item.str("target") == "client" && item.str("id").isNotEmpty()) {
        buildJsonObject {
          put("type", "session.delegation.created")
          put("delegation", buildJsonObject { put("id", item.str("id")); put("type", "delegation"); put("target", "client") })
        }
      } else {
        buildJsonObject { put("type", "delegation.ignored") }
      }
    }
    "input_transcript.added" -> transcript("session.input_transcript.delta", event)
    "output_transcript.added" -> transcript("session.output_transcript.delta", event)
    else -> event
  }

  private fun transcript(type: String, event: JsonObject) = buildJsonObject {
    put("type", type)
    put("delta", (event["item"] as? JsonObject)?.str("text") ?: "")
    event["start_ms"]?.let { put("start_ms", it) }
    event["end_ms"]?.let { put("end_ms", it) }
  }

  /** [text] in pieces of at most [limit] UTF-8 bytes, never splitting a character. */
  fun chunkUtf8(text: String, limit: Int): List<String> {
    val out = ArrayList<String>()
    val current = StringBuilder()
    var bytes = 0
    var i = 0
    while (i < text.length) {
      val cp = text.codePointAt(i)
      val ch = String(Character.toChars(cp))
      val size = ch.toByteArray(Charsets.UTF_8).size
      if (bytes + size > limit && current.isNotEmpty()) {
        out += current.toString()
        current.clear()
        bytes = 0
      }
      current.append(ch)
      bytes += size
      i += Character.charCount(cp)
    }
    if (current.isNotEmpty()) out += current.toString()
    return out
  }

  internal fun JsonObject.str(key: String): String =
    (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull && it.isString }?.content ?: ""

  internal fun JsonObject.long(key: String): Long? =
    (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content?.toDoubleOrNull()?.toLong()
}
