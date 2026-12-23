package io.github.rashkash103.hermes.data

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/**
 * One of Hermes' voice settings the phone may change, as plugin.hermes-android.voice_settings lists
 * it (voice_settings.json): its value now, and its [choices] or, for a voice, some [suggest]ions.
 */
data class VoiceSetting(
  val key: String,
  /** "call", "speak" or "hear". */
  val group: String,
  val label: String,
  val value: String,
  val default: String,
  val choices: List<String> = emptyList(),
  val suggest: List<String> = emptyList(),
  /** Shown only while tts.provider is this one. */
  val whenProvider: String? = null,
  val language: Boolean = false,
  /** The provider's page listing every voice (https), when there's more than [suggest]. */
  val more: String? = null,
) {
  /** What it's set to, or Hermes' default when it isn't. */
  val current: String get() = value.ifBlank { default }

  companion object {
    fun parse(o: JsonObject): VoiceSetting? {
      fun str(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull
      fun list(k: String) = (o[k] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
      val key = str("key")?.takeIf { it.isNotBlank() } ?: return null
      return VoiceSetting(
        key = key,
        group = str("group") ?: "call",
        label = str("label") ?: key,
        value = str("value").orEmpty(),
        default = str("default").orEmpty(),
        choices = list("choices"),
        suggest = list("suggest"),
        whenProvider = str("when"),
        language = (o["language"] as? JsonPrimitive)?.booleanOrNull == true,
        more = str("more")?.takeIf { it.startsWith("https://") },
      )
    }

    /** A setting's key without its section, for a confirmation: "voice_chat_mode", "gpt_live voice". */
    fun short(key: String) = key.substringAfter('.').replace('.', ' ')

    /** How a choice reads: "gpt-live" as "GPT-Live". */
    fun choiceLabel(choice: String) = CHOICES[choice] ?: choice.replaceFirstChar { it.uppercase() }

    private val CHOICES = mapOf(
      "auto" to "Automatic", "chained" to "Hermes' own voice", "gpt-live" to "GPT-Live", "grok-live" to "Grok",
      "gemini-live" to "Gemini Live", "elevenlabs-live" to "ElevenLabs", "edge" to "Edge (free)", "openai" to "OpenAI",
      "elevenlabs" to "ElevenLabs", "gemini" to "Gemini", "xai" to "xAI", "mistral" to "Mistral", "minimax" to "MiniMax",
      "deepinfra" to "DeepInfra", "kittentts" to "KittenTTS (on Hermes)", "piper" to "Piper (on Hermes)",
      "local" to "Whisper on Hermes", "groq" to "Groq",
    )
  }
}
