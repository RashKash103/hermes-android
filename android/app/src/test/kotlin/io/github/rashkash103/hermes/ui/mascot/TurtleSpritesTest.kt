package io.github.rashkash103.hermes.ui.mascot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TurtleSpritesTest {
  private val frames = with(TurtleSprites) { mapOf("idle" to idle, "step" to step, "blink" to blink, "happy" to happy, "worried" to worried, "tucked" to tucked, "asleep" to asleep) }

  @Test
  fun everyFrameIsTheSameSizeAndUsesOnlyThePalette() {
    val width = TurtleSprites.idle.first().length
    frames.forEach { (name, rows) ->
      assertEquals("$name height", TurtleSprites.HEIGHT, rows.size)
      rows.forEach { row ->
        assertEquals("$name width", width, row.length)
        row.forEach { c -> assertTrue("$name uses '$c'", c == '.' || c in TurtleSprites.palette) }
      }
    }
  }

  @Test
  fun eachMoodRestsOnAFrame() {
    TurtleMood.entries.forEach { assertTrue(TurtleSprites.restFor(it) in frames.values) }
  }
}
