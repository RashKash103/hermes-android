package io.github.rashkash103.hermes.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SharedTextTest {
  private val send = "android.intent.action.SEND"

  @Test
  fun anEmailLeadsWithItsSubject() {
    assertEquals(
      "Your ticket: Lisbon, 14 March\n\nFlight TP123 departs 09:40.",
      SharedText.draftOf(send, "text/plain", "Your ticket: Lisbon, 14 March", "Flight TP123 departs 09:40.\n"),
    )
  }

  @Test
  fun aSubjectTheBodyRepeatsIsNotDoubled() {
    assertEquals("Hello there\nmore", SharedText.draftOf(send, "text/plain", "Hello there", "Hello there\nmore"))
  }

  @Test
  fun textAloneOrSubjectAlone() {
    assertEquals("https://example.com/a", SharedText.draftOf(send, "text/plain", null, " https://example.com/a "))
    assertEquals("Only a subject", SharedText.draftOf(send, "text/plain", "Only a subject", ""))
  }

  @Test
  fun otherIntentsAndEmptySharesAreIgnored() {
    assertNull(SharedText.draftOf("android.intent.action.VIEW", "text/plain", null, "x"))
    assertNull(SharedText.draftOf(send, "image/png", null, "x"))
    assertNull(SharedText.draftOf(send, "text/plain", " ", null))
  }

  @Test
  fun aHugeShareIsCut() {
    assertEquals(SharedText.MAX_CHARS, SharedText.draftOf(send, "text/plain", null, "a".repeat(SharedText.MAX_CHARS + 5))!!.length)
  }
}
