package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.GatewayJson
import io.github.rashkash103.hermes.ui.admin.acceptable
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceSettingsTest {
  private fun setting(json: String) = VoiceSetting.parse(GatewayJson.parseToJsonElement(json).jsonObject)!!

  @Test
  fun readsWhatThePluginSends() {
    val mode = setting("""{"key":"voice.voice_chat_mode","group":"call","label":"How calls run","value":"","default":"auto","choices":["auto","chained","gpt-live"]}""")
    assertEquals("auto", mode.current)
    assertEquals(listOf("auto", "chained", "gpt-live"), mode.choices)
    val edge = setting("""{"key":"tts.edge.voice","group":"speak","label":"Edge voice","value":"en-GB-SoniaNeural","default":"en-US-AriaNeural","when":"edge"}""")
    assertEquals("en-GB-SoniaNeural", edge.current)
    assertEquals("edge", edge.whenProvider)
  }

  @Test
  fun aRequestHoldsOnlyTheSettingsNoName() {
    val r = InstallRequest.voice(mapOf("voice.voice_chat_mode" to "gpt-live", "tts.provider" to "openai"))!!
    val json = r.toJson().toString()
    assertEquals("""{"kind":"voice","action":"set","settings":{"tts.provider":"openai","voice.voice_chat_mode":"gpt-live"}}""", json)
    assertNull(InstallRequest.voice(emptyMap()))
  }

  @Test
  fun checksAsTheBridgeDoes() {
    val mode = setting("""{"key":"voice.voice_chat_mode","choices":["auto","chained"]}""")
    assertTrue(acceptable(mode, "chained"))
    assertFalse(acceptable(mode, "local_command"))
    val voice = setting("""{"key":"tts.edge.voice"}""")
    assertTrue(acceptable(voice, "en-US-AriaNeural"))
    assertFalse(acceptable(voice, "../x"))
    assertFalse(acceptable(voice, "https://x"))
    val language = setting("""{"key":"stt.language","language":true}""")
    assertTrue(acceptable(language, "pt-BR"))
    assertFalse(acceptable(language, "english"))
  }
}
