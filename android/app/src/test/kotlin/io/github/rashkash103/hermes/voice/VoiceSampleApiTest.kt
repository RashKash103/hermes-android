package io.github.rashkash103.hermes.voice

import io.github.rashkash103.hermes.data.ThreadRepositoryTest.FakeGateway
import java.util.Base64
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class VoiceSampleApiTest {
  private val method = "plugin.hermes-android.voice_sample"

  @Test
  fun sendsOnlyTheProviderAndVoiceAndReturnsTheAudio() = runTest {
    val gateway = FakeGateway()
    gateway.handlers[method] = {
      buildJsonObject {
        put("audio_base64", Base64.getEncoder().encodeToString(byteArrayOf(1, 2, 3)))
        put("ext", "mp3")
      }
    }
    val (audio, ext) = VoiceApi(gateway).sample("openai", " nova ").getOrThrow()
    assertArrayEquals(byteArrayOf(1, 2, 3), audio)
    assertEquals("mp3", ext)
    assertEquals(buildJsonObject { put("provider", "openai"); put("voice", "nova") }, gateway.calls.single().second)
    // No voice typed: Hermes' own for the provider.
    VoiceApi(gateway).sample("edge", "")
    assertEquals(setOf("provider"), gateway.calls.last().second.keys)
  }

  @Test
  fun saysWhyNot() = runTest {
    val gateway = FakeGateway()
    assertEquals("Samples need a newer bridge.", VoiceApi(gateway).sample("edge", null).exceptionOrNull()?.message)
    gateway.handlers[method] = { buildJsonObject { put("error", JsonPrimitive("No OpenAI key")) } }
    assertEquals("No OpenAI key", VoiceApi(gateway).sample("openai", null).exceptionOrNull()?.message)
  }
}
