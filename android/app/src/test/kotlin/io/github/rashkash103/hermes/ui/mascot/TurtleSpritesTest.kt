package io.github.rashkash103.hermes.ui.mascot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TurtleSpritesTest {
  private val frames = with(TurtleSprites) { mapOf("idle" to idle, "step" to step, "blink" to blink, "happy" to happy, "worried" to worried, "tucked" to tucked, "asleep" to asleep,
    "stepIn" to stepIn, "run" to run, "yawnStart" to yawnStart, "yawn" to yawn, "glance" to glance, "worriedDry" to worriedDry, "peek" to peek,
    "ponder" to ponder, "kickHigh" to kickHigh, "kickOut" to kickOut, "happy" to happy) }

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

  @Test
  fun dreamsFitTheirBubbleAndUseThePalette() {
    TurtleSprites.dreams.forEach { d ->
      assertEquals(5, d.size)
      d.forEach { row ->
        assertEquals(5, row.length)
        row.forEach { c -> assertTrue("dream uses '$c'", c == '.' || c in TurtleSprites.palette) }
      }
    }
    // The bubble's inside is 6 by 5: a dream and a pixel to drift in.
    assertEquals(7, TurtleSprites.bubble.size)
    assertTrue(TurtleSprites.bubble.all { it.length == 8 })
  }

  @Test
  fun everyMomentIsWholeFrames() {
    TurtleMoments.all.forEach { m ->
      assertEquals(m.name, TurtleSprites.HEIGHT, m.sprite.size)
      assertTrue(m.name, m.sprite.all { it.length == TurtleSprites.idle.first().length })
    }
  }
}
