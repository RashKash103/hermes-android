package io.github.rashkash103.hermes.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FriendlyErrorTest {
  @Test
  fun anOpenAiQuotaErrorSaysSoAndLinksToBilling() {
    val raw = "TTS generation failed (openai): Error code: 429 - {'error': {'message': 'You have no credits remaining. Add credits to continue " +
      "using the API at https://platform.openai.com/settings/organization/billing/.', 'type': 'insufficient_quota', 'param': None, " +
      "'code': 'credit_balance_exhausted'}}"
    val e = FriendlyError.of(raw)
    assertEquals("OpenAI has no credits left. Add some, then try again.", e.summary)
    // The sentence's full stop isn't part of the address.
    assertEquals(FriendlyError.Link("Add credits", "https://platform.openai.com/settings/organization/billing/"), e.link)
    assertEquals(raw, e.detail)
  }

  @Test
  fun commonFailuresSayWhatToDo() {
    assertEquals(
      "ElevenLabs didn't accept the key. Replace it in Settings > API keys.",
      FriendlyError.of("TTS generation failed (elevenlabs): status_code: 401, body: {'detail': {'status': 'invalid_api_key'}}").summary,
    )
    assertEquals("OpenAI is getting too many requests. Try again in a minute.", FriendlyError.of("openai.RateLimitError: Error code: 429 rate_limit_exceeded").summary)
    assertEquals("Hermes couldn't reach Mistral.", FriendlyError.of("mistral: Connection refused").summary)
  }

  @Test
  fun anErrorWithAMessageFieldShowsTheMessage() {
    val e = FriendlyError.of("Error code: 400 - {'error': {'message': 'Voice zeta is not one of the supported voices', 'type': 'invalid_request_error'}}")
    assertEquals("Voice zeta is not one of the supported voices.", e.summary)
    assertNull(e.link)
  }

  @Test
  fun aPlainSentenceStaysAsItIs() {
    val e = FriendlyError.of("Couldn't reach Hermes.")
    assertEquals("Couldn't reach Hermes.", e.summary)
    assertNull(e.detail)
    assertNull(e.link)
  }

  @Test
  fun anyHttpsLinkIsOffered() {
    val e = FriendlyError.of("Sign in again at https://example.com/login, then retry")
    assertEquals(FriendlyError.Link("Open example.com", "https://example.com/login"), e.link)
    // Plain http is never offered.
    assertNull(FriendlyError.of("See http://example.com").link)
  }

  @Test
  fun onlyAProgramsErrorIsRewritten() {
    assertEquals(false, FriendlyError.isRaw("Saved. Hermes restarts to use it."))
    assertEquals(true, FriendlyError.isRaw("Error code: 429 - {'error': {'message': 'slow down'}}"))
    assertEquals(true, FriendlyError.isRaw("openai.AuthenticationError: bad key"))
  }
}
