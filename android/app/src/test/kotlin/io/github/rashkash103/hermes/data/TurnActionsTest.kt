package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.ui.components.turnEnds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TurnActionsTest {
  private val items = listOf(
    TranscriptItem.User("u1", "one", rowId = 1),
    TranscriptItem.Assistant("a1", "Looking", streaming = false, rowId = 2),
    TranscriptItem.Assistant("a2", "First", streaming = false, rowId = 3),
    TranscriptItem.User("s", "faster", steer = true),
    TranscriptItem.Assistant("a3", "Done", streaming = false, rowId = 4),
    TranscriptItem.User("u2", "two", rowId = 5),
    TranscriptItem.Assistant("a4", "Second", streaming = false, rowId = 6),
  )

  @Test
  fun theLastReplyOfEachTurnEndsIt() {
    assertEquals(setOf("a3", "a4"), turnEnds(items, running = false))
    // While Hermes still writes the last reply, it isn't the end yet.
    assertEquals(setOf("a3"), turnEnds(items, running = true))
  }

  @Test
  fun cuttingDropsTheMessageAndWhatFollowed() {
    val t = Transcript(sessionId = "s1", items = items)
    val (cut, dropped) = TranscriptReducer.cutBefore(t, 5)!!
    assertEquals(listOf("u1", "a1", "a2", "s", "a3"), cut.items.map { it.key })
    assertEquals(1, dropped)
    assertEquals(2, TranscriptReducer.cutBefore(t, 1)!!.second)
    assertNull(TranscriptReducer.cutBefore(t, 2))
  }

  @Test
  fun aReplyBelongsToTheMessageThatStartedItsTurn() {
    val t = Transcript(sessionId = "s1", items = items)
    assertEquals("u1", TranscriptReducer.turnPrompt(t, "a3")?.key)
    assertEquals("u2", TranscriptReducer.turnPrompt(t, "a4")?.key)
  }
}
