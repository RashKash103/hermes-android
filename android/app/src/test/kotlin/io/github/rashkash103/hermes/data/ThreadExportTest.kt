package io.github.rashkash103.hermes.data

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ThreadExportTest {
  private val transcript = Transcript(
    sessionId = "s1",
    items = listOf(
      TranscriptItem.User("u1", "When is the deploy?"),
      TranscriptItem.Thinking("t1", "secret reasoning", streaming = false),
      TranscriptItem.Tool("x1", "terminal", "git log -1\nmore", null, ToolStatus.Failed, "ok", null),
      TranscriptItem.Assistant("a1", "Friday at 10.", streaming = false),
      TranscriptItem.Assistant("a2", "After the café opens.", streaming = false),
      TranscriptItem.SideResult("side-b1", SideKind.Btw, "b1", "Which branch?", "release/1.2"),
      TranscriptItem.User("u2", "Queued", queued = true),
    ),
  )
  private val day = LocalDate.of(2026, 12, 19)

  @Test
  fun whoSaidWhatInOrderWithoutReasoning() {
    assertEquals(
      """
      # Deploy

      _Exported from Hermes on 2026-12-19_

      **You**

      When is the deploy?

      **Hermes**

      Friday at 10.

      After the café opens.

      **By the way: Which branch?**

      release/1.2

      """.trimIndent(),
      ThreadExport.markdown(transcript, "Deploy", today = day),
    )
  }

  @Test
  fun toolCallsOnlyWhenAsked() {
    val md = ThreadExport.markdown(transcript, "Deploy", tools = true, today = day)
    assertTrue(md, md.contains("**Hermes**\n\n> Used terminal `git log -1` (failed)\n\nFriday at 10."))
    assertFalse(md.contains("secret reasoning"))
  }

  @Test
  fun aFileNameFromTheTitle() {
    assertEquals("deploy-on-friday.md", ThreadExport.fileName("Deploy on Friday!"))
    assertEquals("hermes-thread.md", ThreadExport.fileName("🚀"))
  }
}
