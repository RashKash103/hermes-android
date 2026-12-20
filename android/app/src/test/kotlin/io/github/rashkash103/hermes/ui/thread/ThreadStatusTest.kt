package io.github.rashkash103.hermes.ui.thread

import io.github.rashkash103.hermes.data.Todo
import io.github.rashkash103.hermes.data.TodoList
import io.github.rashkash103.hermes.data.ThinkingPhrase
import io.github.rashkash103.hermes.data.ThinkingStyle
import io.github.rashkash103.hermes.data.Transcript
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThreadStatusTest {
  @Test
  fun subgoalMarksFromHermesBecomeIcons() {
    assertEquals(true to "Tests pass", subgoalMark("✓ Tests pass"))
    assertEquals(false to "Docs updated", subgoalMark("○ Docs updated"))
    // Before the judge has evidence (and on v1.0.7) there's no mark.
    assertEquals(null to "Ship it", subgoalMark("Ship it"))
  }

  private fun todos(vararg statuses: String) = TodoList(statuses.mapIndexed { i, s -> Todo("$i", "Task $i", s, null) }, 1)

  @Test
  fun finishedTaskListHidesOnceTheTurnEnds() {
    val done = todos("completed", "cancelled")
    assertEquals(done, visibleTodos(Transcript("s", running = true, todos = done)))
    assertNull(visibleTodos(Transcript("s", running = false, todos = done)))
    assertFalse(hasStatus(Transcript("s", running = false, todos = done)))
    val open = todos("completed", "pending")
    assertTrue(hasStatus(Transcript("s", running = false, todos = open)))
  }

  @Test
  fun workingLabelPrefersWhatHermesSaid() {
    assertEquals("Working", workingLabel(Transcript("s", running = true)))
    assertEquals("Working · step 3", workingLabel(Transcript("s", running = true, step = 3)))
    assertEquals("Loading history", workingLabel(Transcript("s", running = true, step = 3, status = "Loading history…")))
    assertEquals("Compacting the conversation", workingLabel(Transcript("s", running = true, compacting = true)))
  }

  @Test
  fun thinkingPhraseFollowsTheSettings() {
    val t = Transcript("s", running = true, step = 2, thinking = "(⚔) holding the line...")
    assertEquals("Holding the line", workingLabel(t))
    assertEquals("(⚔) Holding the line", workingLabel(t, ThinkingStyle(words = true, faces = true)))
    assertEquals("Working · step 2", workingLabel(t, ThinkingStyle(words = false, faces = true)))
  }

  @Test
  fun facesAreSplitFromTheWords() {
    // Faces from Hermes' default list: spaces, non-Latin letters and marks.
    mapOf(
      "(◔_◔) pondering..." to ("(◔_◔)" to "pondering"),
      "( •_•)>⌐■-■ musing..." to ("( •_•)>⌐■-■" to "musing"),
      "ಠ_ಠ ruminating..." to ("ಠ_ಠ" to "ruminating"),
      "( ͡° ͜ʖ ͡°) brainstorming..." to ("( ͡° ͜ʖ ͡°)" to "brainstorming"),
      "(⚔) sizing the field..." to ("(⚔)" to "sizing the field"),
      "pondering…" to (null to "pondering"),
    ).forEach { (text, want) ->
      assertEquals(text, ThinkingPhrase(want.first, want.second), ThinkingPhrase.parse(text))
    }
    // Uncased verbs keep the whole phrase.
    assertEquals(ThinkingPhrase(null, "(◔_◔) 思考中"), ThinkingPhrase.parse("(◔_◔) 思考中..."))
    assertNull(ThinkingPhrase.parse(""))
    assertNull(ThinkingPhrase.parse("..."))
  }

  @Test
  fun elapsedTimeAppearsAfterAFewSeconds() {
    assertNull(elapsedLabel(2))
    assertEquals("12s", elapsedLabel(12))
    assertEquals("1m 05s", elapsedLabel(65))
  }
}
