package io.github.rashkash103.hermes.ui.mascot

import android.provider.Settings
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.floor
import kotlinx.coroutines.delay

/** How the turtle feels: what the app is doing, shown at a glance. */
enum class TurtleMood {
  /** Nothing going on: it stands and blinks now and then. */
  Idle,

  /** Hermes is working: it walks. */
  Working,

  /** A turn finished, or something went right: it hops, with a sparkle. */
  Happy,

  /** Hermes is waiting on the person: it looks up, with a "!". */
  Alert,

  /** Something failed: a worried look and a bead of sweat. */
  Worried,

  /** Nothing here yet: asleep in its shell. */
  Asleep,

  /** Can't reach the bridge: tucked in, peeking out. */
  Offline,
}

/**
 * Hermes' mascot, a pixel turtle. Drawn crisp at any size from [TurtleSprites], and animated for
 * its [mood] unless the system's animations are off (or it's a preview, which shows a still).
 */
@Composable
fun Turtle(mood: TurtleMood, modifier: Modifier = Modifier, size: Dp = 48.dp, contentDescription: String? = null) {
  val still = LocalInspectionMode.current || animationsOff()
  var sprite by remember(mood) { mutableStateOf(TurtleSprites.restFor(mood)) }
  // Pixels the whole turtle is lifted (a hop or bob) or shifted (a shiver).
  var lift by remember(mood) { mutableIntStateOf(0) }
  var shift by remember(mood) { mutableIntStateOf(0) }
  // Which overlay frame shows: drifting z's, a blinking "!", a twinkle.
  var beat by remember(mood) { mutableIntStateOf(0) }
  if (!still) {
    LaunchedEffect(mood) {
      when (mood) {
        TurtleMood.Idle -> while (true) {
          delay(3_200)
          sprite = TurtleSprites.blink
          delay(140)
          sprite = TurtleSprites.idle
        }
        TurtleMood.Working -> while (true) {
          sprite = TurtleSprites.step
          lift = 1
          delay(200)
          sprite = TurtleSprites.idle
          lift = 0
          delay(200)
        }
        TurtleMood.Happy -> {
          repeat(2) {
            for (h in HOP) {
              lift = h
              delay(55)
            }
          }
          while (true) {
            beat = (beat + 1) % 4
            delay(260)
          }
        }
        TurtleMood.Alert -> while (true) {
          lift = 1
          beat = 1
          delay(280)
          lift = 0
          delay(280)
          beat = 0
          delay(440)
        }
        TurtleMood.Worried -> while (true) {
          for (s in SHIVER) {
            shift = s
            delay(60)
          }
          delay(1_600)
          beat = (beat + 1) % 3
        }
        TurtleMood.Asleep -> while (true) {
          beat = (beat + 1) % 3
          delay(700)
        }
        TurtleMood.Offline -> while (true) {
          delay(2_400)
          sprite = TurtleSprites.asleep
          delay(160)
          sprite = TurtleSprites.tucked
        }
      }
    }
  }
  val glyph = MaterialTheme.colorScheme.onSurfaceVariant
  val accent = MaterialTheme.colorScheme.primary
  Canvas(
    modifier
      .size(width = size, height = size * GRID_H / GRID_W)
      .then(if (contentDescription != null) Modifier.semantics { this.contentDescription = contentDescription } else Modifier),
  ) {
    val px = floor(minOf(this.size.width / GRID_W, this.size.height / GRID_H)).coerceAtLeast(1f)
    val left = floor((this.size.width - px * GRID_W) / 2)
    val top = floor((this.size.height - px * GRID_H) / 2)
    fun dot(col: Int, row: Int, color: Color) =
      drawRect(color, Offset(left + col * px, top + row * px), Size(px, px))
    sprite.forEachIndexed { r, line ->
      line.forEachIndexed { c, ch -> TurtleSprites.palette[ch]?.let { dot(c + shift, r + OVERHEAD - lift, it) } }
    }
    val overlay = when (mood) {
      TurtleMood.Alert -> if (beat == 1 || still) Overlay(TurtleSprites.bang, 22, 0, accent) else null
      TurtleMood.Happy -> Overlay(TurtleSprites.twinkle[if (still) 0 else beat % 2], 22, 1, accent)
      TurtleMood.Asleep -> Overlay(TurtleSprites.zee, 17 + (if (still) 1 else beat), 3 - (if (still) 1 else beat), glyph)
      else -> null
    }
    overlay?.let { o -> o.rows.forEachIndexed { r, line -> line.forEachIndexed { c, ch -> if (ch == '#') dot(o.col + c, o.row + r, o.color) } } }
  }
}

private class Overlay(val rows: List<String>, val col: Int, val row: Int, val color: Color)

/** Rows above the sprite for a "!", z's or a sparkle. */
private const val OVERHEAD = 5
private const val GRID_W = 26
private const val GRID_H = TurtleSprites.HEIGHT + OVERHEAD
private val HOP = listOf(1, 2, 3, 3, 2, 1, 0)
private val SHIVER = listOf(1, 0, -1, 0, 1, 0)

@Composable
private fun animationsOff(): Boolean {
  val context = LocalContext.current
  return remember(context) {
    Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
  }
}
