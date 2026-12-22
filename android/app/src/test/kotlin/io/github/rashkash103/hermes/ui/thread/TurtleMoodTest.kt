package io.github.rashkash103.hermes.ui.thread

import io.github.rashkash103.hermes.data.Todo
import io.github.rashkash103.hermes.data.TodoList
import io.github.rashkash103.hermes.data.ToolStatus
import io.github.rashkash103.hermes.data.Transcript
import io.github.rashkash103.hermes.data.TranscriptItem
import io.github.rashkash103.hermes.ui.mascot.TurtleMood
import org.junit.Assert.assertEquals
import org.junit.Test

/** The thread's turtle picks its mood as Hermes picks its pet's (agent/pet/state.py). */
class TurtleMoodTest {
  private fun t(vararg items: TranscriptItem, todos: List<String> = emptyList()) = Transcript(
    "s1",
    items = items.toList(),
    running = true,
    todos = todos.takeIf { it.isNotEmpty() }?.let { s -> TodoList(s.mapIndexed { i, st -> Todo("$i", "step $i", st) }, 1) },
  )

  @Test
  fun whileWorking() {
    assertEquals(TurtleMood.Thinking, workingMood(t(TranscriptItem.User("u", "hi"), TranscriptItem.Thinking("r", "hmm", streaming = true))))
    assertEquals(TurtleMood.Working, workingMood(t(TranscriptItem.Tool("x", "terminal", "", null, ToolStatus.Running, null, null))))
    assertEquals(TurtleMood.Working, workingMood(t(TranscriptItem.Thinking("r", "hmm", streaming = false))))
    assertEquals(TurtleMood.Working, workingMood(t(TranscriptItem.User("u", "hi"))))
  }

  @Test
  fun atTheEnd() {
    assertEquals(TurtleMood.Waving, endingMood(t(TranscriptItem.User("u", "hi"))))
    assertEquals(TurtleMood.Celebrating, endingMood(t(TranscriptItem.User("u", "hi"), todos = listOf("completed", "cancelled"))))
    assertEquals(TurtleMood.Waving, endingMood(t(TranscriptItem.User("u", "hi"), todos = listOf("completed", "pending"))))
  }
}
