package io.github.rashkash103.hermes.ui.components

import io.github.rashkash103.hermes.data.ToolStatus
import io.github.rashkash103.hermes.data.TranscriptItem
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StagedMemoryTest {
  private fun tool(name: String, output: String?, status: ToolStatus = ToolStatus.Succeeded) =
    TranscriptItem.Tool("k", name, "", null, status, output, null)

  @Test
  fun onlyAStagedMemoryWriteOffersReview() {
    assertTrue(stagedMemoryWrite(tool("memory", """{"success": true, "staged": true, "pending_id": "a1b2c3d4"}""")))
    assertFalse(stagedMemoryWrite(tool("memory", """{"success": true, "message": "Entry added."}""")))
    assertFalse(stagedMemoryWrite(tool("memory", "not json")))
    assertFalse(stagedMemoryWrite(tool("terminal", """{"staged": true}""")))
    assertFalse(stagedMemoryWrite(tool("memory", """{"staged": true}""", ToolStatus.Running)))
  }
}
