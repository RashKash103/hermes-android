package io.github.rashkash103.hermes.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SharedTextTest {
  private val send = "android.intent.action.SEND"

  private fun draft(subject: String?, text: String?) = SharedText.of(send, subject, text)?.draft

  @Test
  fun anEmailLeadsWithItsSubject() {
    assertEquals(
      "Your ticket: Lisbon, 14 March\n\nFlight TP123 departs 09:40.",
      draft("Your ticket: Lisbon, 14 March", "Flight TP123 departs 09:40.\n"),
    )
  }

  @Test
  fun aSubjectTheBodyRepeatsIsNotDoubled() {
    assertEquals("Hello there\nmore", draft("Hello there", "Hello there\nmore"))
  }

  @Test
  fun textAloneOrSubjectAlone() {
    assertEquals("https://example.com/a", draft(null, " https://example.com/a "))
    assertEquals("Only a subject", draft("Only a subject", ""))
  }

  @Test
  fun filesComeWithOrWithoutText() {
    val photo = SharedText.of(send, null, null, listOf("content://media/1"))!!
    assertNull(photo.draft)
    assertEquals(listOf("content://media/1"), photo.files)
    val many = SharedText.of("android.intent.action.SEND_MULTIPLE", null, "these", (1..15).map { "content://m/$it" })!!
    assertEquals("these", many.draft)
    assertEquals(SharedText.MAX_FILES, many.files.size)
  }

  @Test
  fun otherIntentsAndEmptySharesAreIgnored() {
    assertNull(SharedText.of("android.intent.action.VIEW", null, "x"))
    assertNull(SharedText.of(send, " ", null))
  }

  @Test
  fun selectedTextIsQuotedWithRoomForTheQuestion() {
    val action = "android.intent.action.PROCESS_TEXT"
    assertEquals("> High tide 06:12\n>\n> Low 12:30\n\n", SharedText.selected(action, "  High tide 06:12\n\nLow 12:30 ")!!.draft)
    assertNull(SharedText.selected(action, "  "))
    assertNull(SharedText.selected(send, "x"))
    assertNull(SharedText.of(action, null, "x"))
  }

  @Test
  fun aHugeShareIsCut() {
    assertEquals(SharedText.MAX_CHARS, draft(null, "a".repeat(SharedText.MAX_CHARS + 5))!!.length)
  }
}
