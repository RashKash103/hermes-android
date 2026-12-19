package io.github.rashkash103.hermes.ui.components

import io.github.rashkash103.hermes.data.TranscriptItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UnansweredTest {
  private val ask = TranscriptItem.User("u1", "What should I plant?", rowId = 1)

  @Test
  fun aQuietThreadEndingOnTheUserIsUnanswered() {
    assertEquals("u1", unanswered(listOf(ask), running = false))
  }

  @Test
  fun aRunningTurnOrAnyLaterRowIsNot() {
    assertNull(unanswered(listOf(ask), running = true))
    assertNull(unanswered(listOf(ask, TranscriptItem.Assistant("a1", "Peas.", streaming = false)), running = false))
    assertNull(unanswered(listOf(ask, TranscriptItem.Notice("n", "Stopped", isError = false)), running = false))
  }

  @Test
  fun messagesStillOnTheirWayAreNot() {
    assertNull(unanswered(listOf(ask.copy(pending = true)), running = false))
    assertNull(unanswered(listOf(ask.copy(pending = true, queued = true)), running = false))
    assertNull(unanswered(listOf(ask.copy(steer = true)), running = false))
    assertNull(unanswered(emptyList(), running = false))
  }
}
