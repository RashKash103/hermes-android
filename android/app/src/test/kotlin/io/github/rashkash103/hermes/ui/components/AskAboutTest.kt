package io.github.rashkash103.hermes.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

class AskAboutTest {
  @Test
  fun quotesEveryLineAndLeavesRoomToAsk() {
    assertEquals("> Water at dawn.\n>\n> Mulch in May.\n\n", askAboutText("  Water at dawn.\n\nMulch in May.\n"))
  }

  @Test
  fun keepsALongPassageShort() {
    assertEquals(4_000 + 2 + 2, askAboutText("x".repeat(10_000)).length)
  }
}
