package io.github.rashkash103.hermes.data

import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceSetupTest {
  private fun s(key: String, value: String = "", default: String = "", choices: List<String> = emptyList(), language: Boolean = false) =
    VoiceSetting(key, "call", key, value, default, choices, language = language)

  private val settings = listOf(
    s("voice.voice_chat_mode", "chained", "auto", listOf("auto", "chained", "gpt-live", "grok-live", "gemini-live", "elevenlabs-live")),
    s("voice.gpt_live.voice", default = "cedar"),
    s("voice.grok_live.voice", default = "ara"),
    s("tts.provider", "edge", "edge", listOf("edge", "openai", "gemini")),
    s("tts.openai.voice"),
    s("tts.edge.voice", default = "en-US-AriaNeural"),
    s("stt.provider", "local", "local", listOf("local", "groq", "openai")),
    s("stt.language", default = "en", language = true),
  )
  private val keys = listOf(
    HermesKey("VOICE_TOOLS_OPENAI_KEY", "voice", false, null),
    HermesKey("OPENAI_API_KEY", "models", false, null),
    HermesKey("XAI_API_KEY", "models", true, "aaaa-bbbb"),
    HermesKey("GROQ_API_KEY", "models", false, null),
    HermesKey("GEMINI_API_KEY", "models", false, null),
  )

  @Test
  fun onlyWhatHermesOffersIsShownInTheSetupsOrder() {
    assertEquals(listOf("chained", "gpt-live", "grok-live", "gemini-live", "elevenlabs-live", "auto"), VoiceSetup.offered(VoiceSetup.CALL, settings).map { it.id })
    assertEquals(listOf("edge", "openai", "gemini"), VoiceSetup.offered(VoiceSetup.SPEAK, settings).map { it.id })
    assertTrue(VoiceSetup.offered(VoiceSetup.HEAR, emptyList()).isEmpty())
  }

  @Test
  fun aProviderAndItsKeyGoTogetherWithNothingOfTheOthers() {
    val plan = VoiceSetup.plan(
      settings, keys,
      edits = mapOf("voice.voice_chat_mode" to "gpt-live", "voice.gpt_live.voice" to "marin", "voice.grok_live.voice" to "rex"),
      typed = mapOf("VOICE_TOOLS_OPENAI_KEY" to " sk-test ", "GROQ_API_KEY" to "gsk"),
    )
    // Grok's voice was typed, then GPT-Live picked: only the picked engine's voice goes, and only its key.
    assertEquals(mapOf("voice.voice_chat_mode" to "gpt-live", "voice.gpt_live.voice" to "marin"), plan.settings)
    assertEquals(mapOf("VOICE_TOOLS_OPENAI_KEY" to "sk-test"), plan.keys)
    assertTrue(plan.missing.isEmpty())
  }

  @Test
  fun aPickedProviderWithoutAKeyIsSaid() {
    val plan = VoiceSetup.plan(settings, keys, mapOf("tts.provider" to "gemini"), emptyMap())
    assertEquals(listOf("gemini" to "GEMINI_API_KEY"), plan.missing.map { it.first.id to it.second })
    // Grok's xAI key is set, so picking it needs none.
    assertTrue(VoiceSetup.plan(settings, keys, mapOf("voice.voice_chat_mode" to "grok-live"), emptyMap()).missing.isEmpty())
    // Either OpenAI key will do.
    assertTrue(VoiceSetup.hasKey(VoiceSetup.CALL.providers.first { it.id == "gpt-live" }, keys.map { if (it.name == "OPENAI_API_KEY") it.copy(set = true) else it }))
  }

  @Test
  fun nothingChangedIsNothingToSend() {
    assertTrue(VoiceSetup.plan(settings, keys, mapOf("voice.voice_chat_mode" to "chained", "stt.language" to "en"), emptyMap()).empty)
    assertFalse(VoiceSetup.plan(settings, keys, mapOf("stt.language" to "pt-BR"), emptyMap()).empty)
  }

  @Test
  fun aKeyHermesWontTakeFromThePhoneIsNeverOffered() {
    // Without GEMINI_LIVE_API_KEY on the phone's list, Gemini Live's key is the main Gemini key.
    assertEquals("GEMINI_API_KEY", VoiceSetup.keyToSet(VoiceSetup.CALL.providers.first { it.id == "gemini-live" }, keys))
    assertNull(VoiceSetup.keyToSet(VoiceSetup.CALL.providers.first { it.id == "elevenlabs-live" }, keys))
  }

  @Test
  fun settingsAndKeysAreOneRequest() {
    val r = InstallRequest.voice(mapOf("tts.provider" to "openai"), mapOf("VOICE_TOOLS_OPENAI_KEY" to "sk-test"))!!
    val json = r.toJson().jsonObject
    assertEquals("voice", json["kind"].toString().trim('"'))
    assertTrue("keys" in json && "settings" in json && "name" !in json)
    assertNull(InstallRequest.voice(emptyMap(), mapOf("VOICE_TOOLS_OPENAI_KEY" to "a\nb")))
    assertEquals(InstallRequest.voice(mapOf("tts.provider" to "edge")), InstallRequest.voice(mapOf("tts.provider" to "edge"), emptyMap()))
  }

  @Test
  fun aLiveVoiceIsHeardThroughItsProvidersSpeechWhenThatHasIt() {
    val byKey = mapOf("tts.openai.voice" to VoiceSetting("tts.openai.voice", "speak", "", "", "", suggest = listOf("marin", "cedar", "alloy")))
    val gpt = VoiceSetup.CALL.providers.first { it.id == "gpt-live" }
    assertEquals("openai" to "cedar", VoiceSetup.sample(gpt, "cedar", byKey))
    // GPT-Live has voices OpenAI's speech doesn't: those only on a call.
    assertEquals(null, VoiceSetup.sample(gpt, "willow", byKey))
    // A speech provider speaks its own.
    val edge = VoiceSetup.SPEAK.providers.first { it.id == "edge" }
    assertEquals("edge" to "en-US-GuyNeural", VoiceSetup.sample(edge, "en-US-GuyNeural", byKey))
  }

  @Test
  fun speakingOffersTheCallsVoiceOnlyForTheSameProvider() {
    val values = mapOf("voice.voice_chat_mode" to "gpt-live", "voice.gpt_live.voice" to "cedar")
    assertEquals("cedar", VoiceSetup.callVoice("openai") { values[it].orEmpty() })
    assertEquals(null, VoiceSetup.callVoice("gemini") { values[it].orEmpty() })
    assertEquals(null, VoiceSetup.callVoice("openai") { (values + ("voice.voice_chat_mode" to "chained"))[it].orEmpty() })
  }
}
