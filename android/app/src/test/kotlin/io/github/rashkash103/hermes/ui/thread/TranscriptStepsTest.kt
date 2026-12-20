package io.github.rashkash103.hermes.ui.thread

import io.github.rashkash103.hermes.data.ToolStatus
import io.github.rashkash103.hermes.data.TranscriptItem
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscriptStepsTest {
  private fun tool(key: String, name: String = "terminal", status: ToolStatus = ToolStatus.Succeeded) =
    TranscriptItem.Tool(key, name, "", null, status, null, null)

  private fun user(key: String) = TranscriptItem.User(key, "hi")

  private fun reply(key: String) = TranscriptItem.Assistant(key, "done", streaming = false)

  private fun thinking(key: String) = TranscriptItem.Thinking(key, "hmm", streaming = false)

  @Test
  fun foldsRunsOfTwoOrMoreToolsWithTheThinkingBetween() {
    val items = listOf(user("u"), tool("t1"), thinking("k"), tool("t2", "web_extract"), reply("a"), tool("t3"), reply("b"))
    val entries = groupSteps(items, running = false)
    assertEquals(listOf("u", "steps-t1", "a", "t3", "b"), entries.map { it.key })
    val steps = entries[1] as TranscriptEntry.Steps
    assertEquals(listOf("t1", "k", "t2"), steps.items.map { it.key })
    assertFalse(steps.live)
    assertEquals("Terminal, Web extract", stepNames(steps.tools))
  }

  @Test
  fun theTrailingRunIsLiveWhileTheTurnRuns() {
    val items = listOf(user("u"), tool("t1"), tool("t2", status = ToolStatus.Running))
    assertTrue((groupSteps(items, running = true).last() as TranscriptEntry.Steps).live)
    assertFalse((groupSteps(items, running = false).last() as TranscriptEntry.Steps).live)
    // An earlier run isn't live just because the turn is.
    val earlier = groupSteps(listOf(tool("t1"), tool("t2"), reply("a"), tool("t3")), running = true)
    assertFalse((earlier.first() as TranscriptEntry.Steps).live)
  }

  @Test
  fun anArtifactAToolShowedStaysOutOfTheFold() {
    val artifact = TranscriptItem.Tool(
      "art", "show_artifact", "", buildJsonObject { put("kind", "markdown"); put("title", "Plan"); put("content", "# Plan") },
      ToolStatus.Succeeded, null, null,
    )
    val entries = groupSteps(listOf(tool("t1"), artifact, tool("t2")), running = false)
    assertEquals(listOf("t1", "art", "t2"), entries.map { it.key })
  }

  @Test
  fun namesEachKindOnceAndCountsTheRest() {
    val tools = listOf("terminal", "terminal", "read_file", "web_extract", "execute_code", "patch").mapIndexed { i, n -> tool("t$i", n) }
    assertEquals("Terminal, Read file, Web extract and 2 more", stepNames(tools))
  }
}
