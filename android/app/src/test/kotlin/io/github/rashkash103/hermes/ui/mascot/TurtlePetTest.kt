package io.github.rashkash103.hermes.ui.mascot

import androidx.compose.ui.graphics.toArgb
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

/**
 * The plugin's turtle_pet.png is the turtle's Petdex sheet, drawn from [TurtlePet]. When the
 * sprites change, redraw it: UPDATE_TURTLE_PET=1 ./gradlew testFossDebugUnitTest --tests '*TurtlePetTest*'
 */
class TurtlePetTest {
  private val sheetFile = File("../../bridge/internal/hermesplugin/hermes-android/turtle_pet.png")

  @Test
  fun rowsFollowHermesCodexOrder() {
    assertEquals(
      listOf("idle", "running-right", "running-left", "waving", "jumping", "failed", "waiting", "running", "review"),
      TurtlePet.rows.map { it.first },
    )
    TurtlePet.rows.forEach { (name, frames) -> assertEquals("$name frames", 6, frames.size) }
  }

  @Test
  fun thePluginsSheetIsUpToDate() {
    val drawn = draw()
    if (System.getenv("UPDATE_TURTLE_PET") == "1") {
      ImageIO.write(drawn, "png", sheetFile)
      return
    }
    val kept = sheetFile.takeIf { it.isFile }?.let { ImageIO.read(it) } ?: return fail("${sheetFile.path} is missing: run with UPDATE_TURTLE_PET=1")
    assertEquals(COLS * CELL_W, kept.width)
    assertEquals(TurtlePet.rows.size * CELL_H, kept.height)
    for (y in 0 until kept.height) for (x in 0 until kept.width) {
      if (kept.getRGB(x, y) != drawn.getRGB(x, y)) fail("turtle_pet.png is stale at ($x, $y): run with UPDATE_TURTLE_PET=1")
    }
  }

  private fun draw(): BufferedImage {
    val sheet = BufferedImage(COLS * CELL_W, TurtlePet.rows.size * CELL_H, BufferedImage.TYPE_INT_ARGB)
    TurtlePet.rows.forEachIndexed { r, (name, frames) ->
      for (c in 0 until COLS) {
        val frame = frames[c % frames.size]
        TurtlePet.layers(frame).forEach { o ->
          val ink = if (o.ink == Ink.Accent) ACCENT else GLYPH
          o.rows.forEachIndexed { pr, line ->
            line.forEachIndexed { pc, ch ->
              val argb = if (ch == '#') ink else TurtleSprites.palette[ch]?.toArgb() ?: return@forEachIndexed
              val gx = o.col + pc
              val gy = o.row + pr
              if (gx !in 0 until GRID_W || gy !in 0 until GRID_H) return@forEachIndexed
              // Facing left: mirrored within its cell.
              val px = if (name == "running-left") GRID_W - 1 - gx else gx
              for (dy in 0 until SCALE) for (dx in 0 until SCALE) {
                sheet.setRGB(c * CELL_W + LEFT + px * SCALE + dx, r * CELL_H + TOP + gy * SCALE + dy, argb)
              }
            }
          }
        }
      }
    }
    return sheet
  }

  private companion object {
    // agent/pet/constants.py: 192 by 208 cells, 8 columns.
    const val CELL_W = 192
    const val CELL_H = 208
    const val COLS = 8
    const val SCALE = 7
    const val LEFT = (CELL_W - GRID_W * SCALE) / 2
    const val TOP = CELL_H - GRID_H * SCALE - 24
    const val GLYPH = 0xFF40484C.toInt()
    const val ACCENT = 0xFF00668A.toInt()
  }
}
