package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.GatewayJson
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChildTranscriptTest {
  private fun page(rows: String, cursor: String?, running: Boolean?, reset: Boolean = false, available: Boolean = true) =
    GatewayJson.parseToJsonElement(
      """{"session_id":"s1","subagent_id":"sa","rows":[$rows],"next_cursor":${cursor?.let { "\"$it\"" } ?: "null"},
        |"reset":$reset,"available":$available${running?.let { ",\"running\":$it" } ?: ""}}""".trimMargin(),
    ).jsonObject

  private fun user(id: Int, text: String) = """{"role":"user","text":"$text","row_id":$id,"row_kind":"message"}"""
  private fun assistant(id: Int, text: String) = """{"role":"assistant","text":"$text","row_id":$id,"row_kind":"message"}"""

  @Test
  fun pagesAppendAndTheCursorMovesOn() {
    val first = ChildTranscript().merge(page(user(1, "Check the changelog"), "1", running = true))
    val second = first.merge(page(assistant(2, "Reading it."), "2", running = true))
    assertEquals("2", second.cursor)
    assertTrue(second.running && second.loaded && second.available)
    val items = second.transcript().items
    assertEquals(listOf("Check the changelog", "Reading it."), items.map { (it as? TranscriptItem.User)?.text ?: (it as TranscriptItem.Assistant).text })
    assertEquals(setOf("Check the changelog"), second.userTexts())
  }

  @Test
  fun anEmptyPageKeepsTheCursor() {
    val t = ChildTranscript().merge(page(user(1, "go"), "1", running = true)).merge(page("", null, running = true))
    assertEquals("1", t.cursor)
    assertEquals(1, t.rows.size)
  }

  @Test
  fun resetReplacesWhatWasRead() {
    val t = ChildTranscript()
      .merge(page(user(1, "go") + "," + assistant(2, "old"), "2", running = true))
      .merge(page(user(1, "go"), "1", running = true, reset = true))
    assertEquals(1, t.rows.size)
  }

  @Test
  fun aChildHermesDoesNotKnowIsUnavailableAndNotRunning() {
    val t = ChildTranscript().merge(page("", null, running = null, available = false))
    assertFalse(t.available)
    assertFalse(t.running)
  }
}
