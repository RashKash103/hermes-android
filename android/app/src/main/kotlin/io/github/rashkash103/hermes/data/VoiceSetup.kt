package io.github.rashkash103.hermes.data

/**
 * One choice on a step of the voice setup: a way calls run, or who hears or speaks for Hermes.
 * [id] is the value of its step's setting.
 */
data class VoiceProvider(
  val id: String,
  val label: String,
  val about: String,
  /** The keys Hermes takes for it, any one enough; the first is the one the setup saves. None: it needs none. */
  val keys: List<String> = emptyList(),
  /** Its own voice setting, shown only while it's picked. */
  val voice: String? = null,
  /** Another way in than a key, when there is one. */
  val alsoSignIn: String? = null,
  /** A live engine: the speech provider whose voices it shares, so a voice can be heard before a call. */
  val sampleAs: String? = null,
)

/** A step of the voice setup: one setting, picked among [providers], plus settings that go with every choice. */
data class VoiceStep(
  val id: String,
  val title: String,
  val question: String,
  val setting: String,
  val providers: List<VoiceProvider>,
  val shared: List<String> = emptyList(),
)

/** What the setup would send: setting changes, and the providers' keys typed for them. */
data class VoicePlan(val settings: Map<String, String>, val keys: Map<String, String>, val missing: List<Pair<VoiceProvider, String>>) {
  val empty: Boolean get() = settings.isEmpty() && keys.isEmpty()
}

/**
 * The voice setup's steps, from Hermes v1.0.8's speech modules: which key each provider reads
 * (speech/synthesis, speech/transcription, speech/voice) and what each live engine needs.
 */
object VoiceSetup {
  private val OPENAI = listOf("VOICE_TOOLS_OPENAI_KEY", "OPENAI_API_KEY")
  private val GEMINI = listOf("GEMINI_API_KEY", "GEMINI_LIVE_API_KEY")

  val CALL = VoiceStep(
    "call", "Calls", "How should calls with Hermes run?", "voice.voice_chat_mode",
    listOf(
      VoiceProvider("chained", "Hermes' own voice", "Hermes hears you, answers, and speaks its answer, with the providers you pick next."),
      VoiceProvider(
        "gpt-live", "GPT-Live", "OpenAI's live voice talks with you, and hands real work to Hermes.",
        OPENAI, "voice.gpt_live.voice", alsoSignIn = "or a ChatGPT sign-in on Hermes", sampleAs = "openai",
      ),
      VoiceProvider(
        "grok-live", "Grok", "xAI's live voice talks with you, and hands real work to Hermes.",
        listOf("XAI_API_KEY"), "voice.grok_live.voice", alsoSignIn = "or an xAI sign-in on Hermes", sampleAs = "xai",
      ),
      VoiceProvider("gemini-live", "Gemini Live", "Google's live voice talks with you, and hands real work to Hermes.", GEMINI, "voice.gemini_live.voice", sampleAs = "gemini"),
      VoiceProvider("elevenlabs-live", "ElevenLabs", "ElevenLabs' live voice talks with you, and hands real work to Hermes.", listOf("ELEVENLABS_API_KEY"), "voice.elevenlabs_live.voice", sampleAs = "elevenlabs"),
      VoiceProvider("auto", "Automatic", "The first live voice Hermes has a key for: GPT-Live, then Grok, then Gemini Live. Otherwise its own voice."),
    ),
  )

  val HEAR = VoiceStep(
    "hear", "Hearing", "What turns your speech into text?", "stt.provider",
    listOf(
      VoiceProvider("local", "Whisper on Hermes", "Runs on Hermes' own server. Free, and nothing leaves it."),
      VoiceProvider("openai", "OpenAI", "OpenAI's transcription.", OPENAI),
      VoiceProvider("groq", "Groq", "Groq's fast Whisper.", listOf("GROQ_API_KEY")),
      VoiceProvider("gemini", "Gemini", "Google's transcription.", GEMINI.take(1)),
      VoiceProvider("elevenlabs", "ElevenLabs", "ElevenLabs' transcription.", listOf("ELEVENLABS_API_KEY")),
      VoiceProvider("mistral", "Mistral", "Mistral's transcription.", listOf("MISTRAL_API_KEY")),
      VoiceProvider("xai", "xAI", "xAI's transcription.", listOf("XAI_API_KEY")),
      VoiceProvider("deepinfra", "DeepInfra", "Open models, run by DeepInfra.", listOf("DEEPINFRA_API_KEY")),
    ),
    shared = listOf("stt.language"),
  )

  val SPEAK = VoiceStep(
    "speak", "Speaking", "What should Hermes sound like?", "tts.provider",
    listOf(
      VoiceProvider("edge", "Edge", "Microsoft Edge's voices. Free, no key.", voice = "tts.edge.voice"),
      VoiceProvider("openai", "OpenAI", "OpenAI's voices.", OPENAI, "tts.openai.voice"),
      VoiceProvider("elevenlabs", "ElevenLabs", "ElevenLabs' voices.", listOf("ELEVENLABS_API_KEY"), "tts.elevenlabs.voice_id"),
      VoiceProvider("gemini", "Gemini", "Google's voices.", GEMINI.take(1), "tts.gemini.voice"),
      VoiceProvider("xai", "xAI", "xAI's voices.", listOf("XAI_API_KEY"), "tts.xai.voice_id"),
      VoiceProvider("mistral", "Mistral", "Mistral's voices.", listOf("MISTRAL_API_KEY"), "tts.mistral.voice_id"),
      VoiceProvider("minimax", "MiniMax", "MiniMax's voices.", listOf("MINIMAX_API_KEY"), "tts.minimax.voice_id"),
      VoiceProvider("deepinfra", "DeepInfra", "Open voice models, run by DeepInfra.", listOf("DEEPINFRA_API_KEY"), "tts.deepinfra.voice"),
      VoiceProvider("kittentts", "KittenTTS", "A small voice model on Hermes' own server. Free.", voice = "tts.kittentts.voice"),
      VoiceProvider("piper", "Piper", "Voices on Hermes' own server. Free.", voice = "tts.piper.voice"),
    ),
  )

  val STEPS = listOf(CALL, HEAR, SPEAK)

  /**
   * How to hear [p]'s [voice] before saving it: the speech provider and its voice setting, or null
   * when it can't be heard outside a call (a live voice the provider's speech doesn't have).
   */
  fun sample(p: VoiceProvider, voice: String, byKey: Map<String, VoiceSetting>): Pair<String, String>? {
    val speech = p.sampleAs ?: return p.voice?.let { p.id to voice }
    val known = SPEAK.providers.firstOrNull { it.id == speech }?.voice?.let { byKey[it] }?.suggest.orEmpty()
    return (speech to voice).takeIf { known.isEmpty() || voice in known }
  }

  /** Speech providers that cost nothing to use: everything else is paid for by its key's account. */
  val FREE = setOf("edge", "kittentts", "piper")

  /** Who charges for a sample from speech provider [id], by name; null when it's free. */
  fun paidBy(id: String): String? = if (id in FREE) null else SPEAK.providers.firstOrNull { it.id == id }?.label ?: id

  /** The live engine picked for calls whose voice the speech provider [speech] has too, with that voice. */
  fun callVoice(speech: String, value: (String) -> String): String? {
    val engine = CALL.providers.firstOrNull { it.id == value(CALL.setting) && it.sampleAs == speech } ?: return null
    return engine.voice?.let(value)?.takeIf { it.isNotBlank() }
  }

  /** A step's providers that the Hermes here offers (its setting lists them), in the setup's order. */
  fun offered(step: VoiceStep, settings: List<VoiceSetting>): List<VoiceProvider> {
    val choices = settings.firstOrNull { it.key == step.setting }?.choices ?: return emptyList()
    return step.providers.filter { it.id in choices }
  }

  /** Whether one of [p]'s keys is set in Hermes, or it needs none. */
  fun hasKey(p: VoiceProvider, keys: List<HermesKey>) = p.keys.isEmpty() || keys.any { it.set && it.name in p.keys }

  /** The key the setup would save for [p]: the first of its keys the phone may set. */
  fun keyToSet(p: VoiceProvider, keys: List<HermesKey>) = p.keys.firstOrNull { k -> keys.any { it.name == k } }

  /** How a call mode reads, for the hearing and speaking steps. */
  fun callNote(mode: String) = when (mode) {
    "chained" -> "Calls use this too."
    "auto" -> "Calls use this when Hermes has no live voice to use."
    else -> "In calls, ${CALL.providers.firstOrNull { it.id == mode }?.label ?: mode} hears and speaks for itself: this is for everything else."
  }

  /**
   * What to send for the picks in [edits] (setting to value) and [typed] keys, given Hermes' [settings]
   * and [keys] now. Only the picked providers' voices and keys go, and only what changed.
   */
  fun plan(settings: List<VoiceSetting>, keys: List<HermesKey>, edits: Map<String, String>, typed: Map<String, String>): VoicePlan {
    val byKey = settings.associateBy { it.key }
    fun value(k: String) = edits[k]?.trim() ?: byKey[k]?.current.orEmpty()
    val out = linkedMapOf<String, String>()
    val keyOut = linkedMapOf<String, String>()
    val missing = mutableListOf<Pair<VoiceProvider, String>>()
    for (step in STEPS) {
      val picked = step.providers.firstOrNull { it.id == value(step.setting) } ?: continue
      val touched = listOfNotNull(step.setting, picked.voice) + step.shared
      touched.forEach { k ->
        val s = byKey[k] ?: return@forEach
        val v = value(k)
        if (k in edits && v != s.current && v.isNotEmpty()) out[k] = v
      }
      keyToSet(picked, keys)?.let { name ->
        val t = typed[name]?.trim().orEmpty()
        when {
          t.isNotEmpty() -> keyOut[name] = t
          !hasKey(picked, keys) -> missing += picked to name
        }
      }
    }
    return VoicePlan(out, keyOut, missing.distinctBy { it.second })
  }
}
