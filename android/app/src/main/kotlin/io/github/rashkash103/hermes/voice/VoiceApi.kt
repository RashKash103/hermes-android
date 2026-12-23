package io.github.rashkash103.hermes.voice

import io.github.rashkash103.hermes.core.rpc.RpcException
import io.github.rashkash103.hermes.core.rpc.bool
import io.github.rashkash103.hermes.core.rpc.obj
import io.github.rashkash103.hermes.core.rpc.string
import io.github.rashkash103.hermes.data.Gateway
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.util.Base64

/** How Hermes is set up to talk on a call (the plugin's voice_status). */
data class VoiceStatus(
  /** The conversation Hermes would start: "chained" or a live engine such as "gpt-live". */
  val mode: String,
  val liveAvailable: Boolean,
  /** Why GPT-Live can't open a call, when it can't. */
  val liveReason: String?,
  val liveModel: String?,
  /** Hermes has text-to-speech of its own. */
  val speaks: Boolean,
) {
  /** A call opens on GPT-Live when Hermes is set to it, or to "auto", and it's ready. */
  val live: Boolean get() = liveAvailable && mode == "gpt-live"

  companion object {
    val CHAINED = VoiceStatus("chained", false, null, null, speaks = false)

    fun of(o: JsonObject): VoiceStatus {
      val live = o.obj("live")
      return VoiceStatus(
        mode = o.string("mode") ?: "chained",
        liveAvailable = live?.bool("available") == true,
        liveReason = live?.string("reason")?.takeIf { it.isNotBlank() },
        liveModel = live?.string("model")?.takeIf { it.isNotBlank() },
        speaks = o.bool("speak") == true,
      )
    }
  }
}

/** A GPT-Live call's answer, from Hermes. */
data class LiveAnswer(val sdp: String, val sessionId: String?, val releaseId: String?, val frameless: Boolean, val greeting: String?)

class VoiceRefused(message: String, val noCredential: Boolean = false) : Exception(message)

/** The hermes-android plugin's call methods (internal/hermesplugin/hermes-android/voice.py). */
class VoiceApi(private val gateway: Gateway) {
  suspend fun status(): VoiceStatus = try {
    (gateway.call(PREFIX + "voice_status") as? JsonObject)?.let(VoiceStatus::of) ?: VoiceStatus.CHAINED
  } catch (_: RpcException) {
    // An older plugin or bridge: a chained call, spoken on the phone.
    VoiceStatus.CHAINED
  }

  /** Exchanges the phone's WebRTC [offer] for GPT-Live's answer, with Hermes' own credential. */
  suspend fun liveSession(offer: String, history: List<Pair<Boolean, String>>): LiveAnswer {
    val reply = gateway.callSlow(
      PREFIX + "voice_session",
      buildJsonObject {
        put("sdp", offer)
        putJsonArray("history") {
          for ((assistant, text) in history) {
            addJsonObject {
              put("role", if (assistant) "assistant" else "user")
              put("text", text.take(1200))
            }
          }
        }
      },
      SESSION_TIMEOUT_MS,
    ) as? JsonObject ?: throw VoiceRefused("Hermes didn't answer the call.")
    reply.string("error")?.let { throw VoiceRefused(it, noCredential = reply.string("kind") == "no_credential") }
    return LiveAnswer(
      sdp = reply.string("sdp") ?: throw VoiceRefused("GPT-Live sent no answer."),
      sessionId = reply.string("session_id")?.ifBlank { null },
      releaseId = reply.string("release_id")?.ifBlank { null },
      frameless = reply.string("protocol") == "frameless_bidi",
      greeting = reply.string("greeting")?.ifBlank { null },
    )
  }

  /** Best effort, once, at hang-up. */
  suspend fun release(releaseId: String) {
    runCatching { gateway.call(PREFIX + "voice_release", buildJsonObject { put("release_id", releaseId) }) }
  }

  /** [text] in Hermes' voice: the audio and its file type, or null when Hermes can't. */
  suspend fun speak(text: String): Pair<ByteArray, String>? = try {
    val reply = gateway.callSlow(PREFIX + "speak", buildJsonObject { put("text", text.take(4000)) }, SPEAK_TIMEOUT_MS) as? JsonObject
    val audio = reply?.string("audio_base64")
    val ext = reply?.string("ext")
    if (audio != null && ext != null) Base64.getDecoder().decode(audio) to ext else null
  } catch (_: RpcException) {
    null
  } catch (_: IllegalArgumentException) {
    null
  }

  /**
   * A short line in speech [provider]'s [voice], before it's saved (the plugin's voice_sample): the
   * audio and its type, or why not.
   */
  suspend fun sample(provider: String, voice: String?): Result<Pair<ByteArray, String>> = try {
    val params = buildJsonObject {
      put("provider", provider)
      voice?.takeIf { it.isNotBlank() }?.let { put("voice", it.trim()) }
    }
    val reply = gateway.callSlow(PREFIX + "voice_sample", params, SPEAK_TIMEOUT_MS) as? JsonObject
    val audio = reply?.string("audio_base64")
    val ext = reply?.string("ext")
    when {
      audio != null && ext != null -> Result.success(Base64.getDecoder().decode(audio) to ext)
      else -> Result.failure(IllegalStateException(reply?.string("error") ?: "Hermes couldn't play it."))
    }
  } catch (e: RpcException) {
    Result.failure(IllegalStateException(if (e.code == -32601) "Samples need a newer bridge." else "Hermes couldn't play it."))
  } catch (_: IllegalArgumentException) {
    Result.failure(IllegalStateException("Hermes couldn't play it."))
  }

  companion object {
    private const val PREFIX = "plugin.hermes-android."

    /** Above Hermes' own whole-start budget for a live session (40 s). */
    const val SESSION_TIMEOUT_MS = 45_000L
    const val SPEAK_TIMEOUT_MS = 60_000L
  }
}
