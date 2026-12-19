package io.github.rashkash103.hermes.data

import org.junit.Assert.assertEquals
import org.junit.Test

class ThreadFindTest {
  private val items = listOf(
    TranscriptItem.User("u1", "When is the deploy?"),
    TranscriptItem.Thinking("t1", "deploy is friday", streaming = false),
    TranscriptItem.Assistant("a1", "Friday's **deploy** at 10, after the café opens.", streaming = false),
    TranscriptItem.Tool("x1", "terminal", "deploy.sh", null, ToolStatus.Succeeded, "deploy ok", null),
    TranscriptItem.ScheduledDelivery("c1", "Deploy check", "All green"),
    TranscriptItem.CommandResult("r1", "/usage", "12 calls"),
  )

  @Test
  fun everyWordAnywhereInTheRowIgnoringCase() {
    assertEquals(listOf("a1"), ThreadFind.matches(items, "deploy friday"))
    assertEquals(listOf("u1", "a1", "c1"), ThreadFind.matches(items, "DEPLOY"))
  }

  @Test
  fun accentsDoNotMatter() {
    assertEquals(listOf("a1"), ThreadFind.matches(items, "cafe"))
  }

  @Test
  fun reasoningAndToolCallsAreNotSearched() {
    assertEquals(emptyList<String>(), ThreadFind.matches(items, "deploy ok"))
  }

  @Test
  fun blankFindsNothing() {
    assertEquals(emptyList<String>(), ThreadFind.matches(items, "   "))
  }

  @Test
  fun commandsByNameOrOutput() {
    assertEquals(listOf("r1"), ThreadFind.matches(items, "usage"))
    assertEquals(listOf("r1"), ThreadFind.matches(items, "12 calls"))
  }
}
