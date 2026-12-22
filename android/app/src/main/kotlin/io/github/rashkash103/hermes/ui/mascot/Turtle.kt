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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.floor
import kotlin.random.Random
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

  /** Hermes is reasoning (Hermes' pet "review"): it looks up, thought dots rising, now and then an idea. */
  Thinking,

  /** A turn finished cleanly (Hermes' pet "wave"): it waves a flipper, smiling. */
  Waving,

  /** Every to-do done (Hermes' pet "jump"): a big jump, and confetti. */
  Celebrating,
}

/**
 * Hermes' mascot, a pixel turtle. Drawn crisp at any size from [TurtleSprites], and animated for
 * its [mood] unless the system's animations are off (or it's a preview, which shows a still).
 *
 * Each mood has a loop with a little variety, on uneven timings so it never feels mechanical:
 * working, it walks (now and then breaks into a run, or stops to glance back); idle, it blinks,
 * sometimes twice, yawns or looks over its shell; asleep, it breathes and dreams (a bubble with a
 * strawberry, a leaf, a star…); offline, it peeks out of its shell and ducks back in.
 */
@Composable
fun Turtle(mood: TurtleMood, modifier: Modifier = Modifier, size: Dp = 48.dp, contentDescription: String? = null) {
  val still = LocalInspectionMode.current || animationsOff()
  val frame = remember(mood) { TurtleFrame(TurtleSprites.restFor(mood)) }
  if (!still) LaunchedEffect(mood) { frame.animate(mood) }
  val stillExtras = remember(mood) { if (still) stillOverlays(mood) else emptyList() }
  TurtleCanvas(frame.sprite, frame.lift, frame.shift, if (still) stillExtras else frame.extras, modifier, size, contentDescription)
}

/** One frame of the turtle, as [Turtle] draws it; also how the previews show its moments. */
@Composable
internal fun TurtleCanvas(
  sprite: List<String>,
  lift: Int,
  shift: Int,
  extras: List<Overlay>,
  modifier: Modifier = Modifier,
  size: Dp = 48.dp,
  contentDescription: String? = null,
) = PixelCanvas(GRID_W, GRID_H, listOf(Overlay(sprite, shift, OVERHEAD - lift)) + extras, modifier, size, contentDescription)

/**
 * Pixel art on a [gridW] by [gridH] grid, [size] wide: each layer in turn, a character a pixel, in
 * [TurtleSprites.palette] ('#' takes the layer's [Ink]). Pixels stay square and crisp at any size.
 */
@Composable
internal fun PixelCanvas(
  gridW: Int,
  gridH: Int,
  layers: List<Overlay>,
  modifier: Modifier = Modifier,
  size: Dp = 48.dp,
  contentDescription: String? = null,
) {
  val glyph = MaterialTheme.colorScheme.onSurfaceVariant
  val accent = MaterialTheme.colorScheme.primary
  Canvas(
    modifier
      .size(width = size, height = size * gridH / gridW)
      .then(if (contentDescription != null) Modifier.semantics { this.contentDescription = contentDescription } else Modifier),
  ) {
    val px = floor(minOf(this.size.width / gridW, this.size.height / gridH)).coerceAtLeast(1f)
    val left = floor((this.size.width - px * gridW) / 2)
    val top = floor((this.size.height - px * gridH) / 2)
    layers.forEach { o ->
      val ink = if (o.ink == Ink.Accent) accent else glyph
      o.rows.forEachIndexed { r, line ->
        line.forEachIndexed { c, ch ->
          val color = if (ch == '#') ink else TurtleSprites.palette[ch]
          val col = o.col + c
          val row = o.row + r
          if (color != null && col in 0 until gridW && row in 0 until gridH) {
            drawRect(color, Offset(left + col * px, top + row * px), Size(px, px))
          }
        }
      }
    }
  }
}

/** Moments from the loops, still, for previews and tests: (name, sprite, lift, shift, extras). */
internal object TurtleMoments {
  data class Moment(val name: String, val sprite: List<String>, val lift: Int = 0, val shift: Int = 0, val extras: List<Overlay> = emptyList())

  val all: List<Moment> = with(TurtleSprites) {
    listOf(
      Moment("walk", on(idle, step), lift = 1),
      Moment("stride", on(idle, stepIn), lift = 1),
      Moment("run", run, lift = 1, shift = 2, extras = listOf(Overlay(speedLines, 0, OVERHEAD + 3), Overlay(dust[0], 0, OVERHEAD + 11))),
      Moment("yawn", yawn, lift = 1),
      Moment("glance", glance),
      Moment("hop", happy, lift = 4, extras = listOf(Overlay(twinkle[0], 22, 1, Ink.Accent), Overlay(twinkle[1], 3, 0, Ink.Accent))),
      Moment("sweat", worriedDry, extras = listOf(Overlay(drop, 23, 10))),
      Moment("peek", peek),
      Moment("ponder", ponder, extras = THOUGHT),
      Moment("idea", idle, lift = 2, extras = listOf(Overlay(bulb, 21, 0))),
      Moment("wave", happy, extras = listOf(WAVE_UP)),
      Moment("wave out", happy, extras = listOf(WAVE_OUT)),
      Moment("jump", happy, lift = 5, extras = listOf(Overlay(listOf("R...Y.G"), 2, 0), Overlay(listOf("J..O"), 18, 2))),
    ) + dreams.mapIndexed { i, d ->
      Moment("dream $i", asleep, extras = DREAM_DOTS + listOf(Overlay(bubble, 18, 0), Overlay(d, 19, 1)))
    }
  }
}

/** What's drawn over the turtle: a "!", z's, a dream, a sparkle, dust. '#' takes the [ink]. */
internal data class Overlay(val rows: List<String>, val col: Int, val row: Int, val ink: Ink = Ink.Glyph)

internal enum class Ink { Glyph, Accent }

private fun stillOverlays(mood: TurtleMood): List<Overlay> = when (mood) {
  TurtleMood.Alert -> listOf(Overlay(TurtleSprites.bang, 22, 0, Ink.Accent))
  TurtleMood.Happy -> listOf(Overlay(TurtleSprites.twinkle[0], 22, 1, Ink.Accent))
  TurtleMood.Asleep -> listOf(Overlay(TurtleSprites.zee, 18, 2))
  TurtleMood.Thinking -> THOUGHT
  TurtleMood.Waving -> listOf(WAVE_UP, Overlay(TurtleSprites.twinkle[0], 3, 0, Ink.Accent))
  TurtleMood.Celebrating -> listOf(Overlay(listOf("R...Y.G"), 2, 0), Overlay(listOf("J..O"), 18, 2), Overlay(listOf("Y"), 24, 0))
  else -> emptyList()
}

/** The turtle as it is this instant: its sprite, where it sits, and what's drawn over it. */
private class TurtleFrame(rest: List<String>) {
  var sprite by mutableStateOf(rest)
  /** Pixels the whole turtle is lifted (a hop, a bob; negative sinks it) or moved right. */
  var lift by mutableIntStateOf(0)
  var shift by mutableIntStateOf(0)
  var extras by mutableStateOf(emptyList<Overlay>())

  private val random = Random(System.nanoTime())
  private fun between(from: Long, until: Long) = random.nextLong(from, until)
  private fun chance(p: Double) = random.nextDouble() < p

  suspend fun animate(mood: TurtleMood) {
    when (mood) {
      TurtleMood.Idle -> idle()
      TurtleMood.Working -> working()
      TurtleMood.Happy -> happy()
      TurtleMood.Alert -> alert()
      TurtleMood.Worried -> worried()
      TurtleMood.Asleep -> asleep()
      TurtleMood.Offline -> offline()
      TurtleMood.Thinking -> thinking()
      TurtleMood.Waving -> waving()
      TurtleMood.Celebrating -> celebrating()
    }
  }

  private suspend fun blink(face: List<String> = TurtleSprites.idle, legs: List<String> = TurtleSprites.idle) {
    sprite = TurtleSprites.on(TurtleSprites.blink, legs)
    delay(120)
    sprite = TurtleSprites.on(face, legs)
  }

  private suspend fun idle() = with(TurtleSprites) {
    while (true) {
      delay(between(2_200, 4_800))
      when {
        chance(0.12) -> yawn()
        chance(0.14) -> {
          sprite = glance
          delay(between(900, 1_600))
          blink()
        }
        chance(0.10) -> {
          // A stretch: up on its toes and down again.
          for (h in listOf(1, 1, 0)) {
            lift = h
            delay(160)
          }
        }
        else -> {
          blink()
          if (chance(0.25)) {
            delay(160)
            blink()
          }
        }
      }
    }
  }

  private suspend fun yawn() = with(TurtleSprites) {
    sprite = yawnStart
    delay(220)
    sprite = yawn
    lift = 1
    delay(700)
    sprite = yawnStart
    lift = 0
    delay(200)
    sprite = blink
    delay(380)
    sprite = idle
  }

  private suspend fun working() = with(TurtleSprites) {
    val stride = listOf(idle, step, idle, stepIn)
    var i = 0
    while (true) {
      // Walk a while, blinking now and then.
      val until = System.currentTimeMillis() + between(3_500, 8_000)
      while (System.currentTimeMillis() < until) {
        val legs = stride[i % 4]
        sprite = on(if (chance(0.04)) blink else idle, legs)
        lift = if (legs === idle) 0 else 1
        delay(150)
        i++
      }
      when {
        chance(0.35) -> sprint()
        chance(0.25) -> {
          // Stops to look back at what it's done.
          sprite = glance
          lift = 0
          delay(between(700, 1_200))
          blink()
        }
      }
    }
  }

  /** A burst of speed, lines streaming behind and dust at its heels. */
  private suspend fun sprint() = with(TurtleSprites) {
    shift = 2
    val legs = listOf(run, stepIn)
    repeat(random.nextInt(14, 26)) { n ->
      sprite = legs[n % 2]
      lift = n % 2
      extras = listOf(
        Overlay(speedLines, if (n % 2 == 0) 0 else 1, OVERHEAD + 3),
        Overlay(dust[n % 2], 0, OVERHEAD + 11),
      )
      delay(85)
    }
    extras = emptyList()
    shift = 0
    lift = 0
    sprite = idle
  }

  private suspend fun happy() = with(TurtleSprites) {
    var beat = 0
    while (true) {
      repeat(2) {
        for (h in HOP) {
          lift = h
          delay(38)
        }
      }
      val until = System.currentTimeMillis() + between(2_500, 5_000)
      while (System.currentTimeMillis() < until) {
        beat++
        extras = listOf(
          Overlay(twinkle[beat % 2], 22, 1, Ink.Accent),
          Overlay(twinkle[(beat + 1) % 2], 3, 0, Ink.Accent),
        )
        delay(240)
      }
    }
  }

  private suspend fun alert() = with(TurtleSprites) {
    while (true) {
      for ((h, bang) in listOf(1 to true, 1 to true, 0 to true, 0 to false)) {
        lift = h
        extras = if (bang) listOf(Overlay(TurtleSprites.bang, 22, 0, Ink.Accent)) else emptyList()
        delay(160)
      }
      if (chance(0.2)) blink()
      delay(between(200, 500))
    }
  }

  private suspend fun worried() = with(TurtleSprites) {
    sprite = worriedDry
    while (true) {
      for (s in SHIVER) {
        shift = s
        delay(55)
      }
      // The bead of sweat runs down and drops.
      for (row in 7..12) {
        extras = listOf(Overlay(drop, 23, row))
        delay(90)
      }
      extras = emptyList()
      delay(between(900, 1_800))
      if (chance(0.4)) blink(worriedDry)
    }
  }

  private suspend fun asleep() = with(TurtleSprites) {
    var zBeat = 0
    while (true) {
      // Breathing, with z's drifting up from the shell.
      val until = System.currentTimeMillis() + between(4_000, 8_000)
      while (System.currentTimeMillis() < until) {
        zBeat++
        lift = if (zBeat % 4 < 2) 0 else -1
        val (col, row) = Z_PATH[zBeat % Z_PATH.size]
        extras = listOf(Overlay(if (zBeat % Z_PATH.size < 2) zeeSmall else zee, col, row))
        delay(420)
      }
      extras = emptyList()
      lift = 0
      if (chance(0.7)) dream()
    }
  }

  /** A bubble rises, dot by dot, with something in it; it hangs a moment and pops. */
  private suspend fun dream() = with(TurtleSprites) {
    val thing = dreams[random.nextInt(dreams.size)]
    val small = DREAM_DOTS[0]
    val big = DREAM_DOTS[1]
    extras = listOf(small)
    delay(320)
    extras = listOf(small, big)
    delay(320)
    val hold = System.currentTimeMillis() + between(2_200, 3_400)
    var bob = 0
    while (System.currentTimeMillis() < hold) {
      // The dream drifts a pixel up and down inside its bubble.
      extras = listOf(small, big, Overlay(bubble, 18, 0), Overlay(thing, 19, 1 + (bob % 2)))
      bob++
      delay(450)
    }
    extras = listOf(small, big)
    delay(200)
    extras = listOf(small)
    delay(200)
    extras = emptyList()
  }

  /** Eyes up, thought dots rising one by one; sometimes a bulb lights, and it hops. */
  private suspend fun thinking() = with(TurtleSprites) {
    sprite = ponder
    while (true) {
      for (n in 1..THOUGHT.size) {
        extras = THOUGHT.take(n)
        delay(between(320, 460))
      }
      delay(between(500, 900))
      if (chance(0.3)) {
        extras = listOf(Overlay(bulb, 21, 0))
        sprite = idle
        for (h in listOf(1, 2, 1, 0)) {
          lift = h
          delay(70)
        }
        delay(between(700, 1_000))
        sprite = ponder
      } else if (chance(0.35)) {
        extras = emptyList()
        blink(ponder)
      }
      extras = emptyList()
      delay(between(250, 500))
    }
  }

  /** A smile and a raised flipper, waved a few times, then a twinkle. */
  private suspend fun waving() = with(TurtleSprites) {
    var beat = 0
    sprite = happy
    while (true) {
      repeat(random.nextInt(3, 6)) {
        extras = listOf(WAVE_UP)
        delay(200)
        extras = listOf(WAVE_OUT)
        delay(200)
      }
      extras = listOf(WAVE_UP)
      delay(300)
      val until = System.currentTimeMillis() + between(1_400, 2_600)
      while (System.currentTimeMillis() < until) {
        beat++
        extras = listOf(WAVE_UP, Overlay(twinkle[beat % 2], 3, 0, Ink.Accent))
        delay(260)
      }
      extras = emptyList()
    }
  }

  /** A big jump, confetti falling all about; again, and again. */
  private suspend fun celebrating() = with(TurtleSprites) {
    sprite = happy
    while (true) {
      val pieces = List(10) { Triple(random.nextInt(GRID_W), -random.nextInt(0, 6), CONFETTI[random.nextInt(CONFETTI.size)]) }
      for (step in 0 until GRID_H + 6) {
        lift = BIG_JUMP.getOrElse(step) { 0 }
        extras = pieces.mapNotNull { (col, row, ink) ->
          val r = row + step
          if (r in 0 until GRID_H) Overlay(listOf(ink.toString()), col, r) else null
        }
        delay(70)
      }
      extras = emptyList()
      lift = 0
      delay(between(300, 700))
    }
  }

  private suspend fun offline() = with(TurtleSprites) {
    while (true) {
      delay(between(1_800, 3_400))
      if (chance(0.45)) {
        // Peeks out, looks about, and ducks back in.
        sprite = peek
        delay(between(900, 1_500))
        sprite = edit(peek, 7 to ".KsssSSSsSSSsssSKBKKK...")
        delay(120)
        sprite = peek
        delay(between(400, 800))
        sprite = tucked
      } else {
        sprite = asleep
        delay(160)
        sprite = tucked
      }
    }
  }
}

private fun edit(base: List<String>, vararg rows: Pair<Int, String>): List<String> =
  base.toMutableList().also { m -> rows.forEach { (i, r) -> m[i] = r } }

/** Rows above the sprite for a "!", z's, a sparkle or a dream. */
internal const val OVERHEAD = 5
internal const val GRID_W = 26
internal const val GRID_H = TurtleSprites.HEIGHT + OVERHEAD
internal val HOP = listOf(1, 2, 3, 3, 4, 4, 4, 3, 3, 2, 1, 0)
/** As high as the grid lets it: [OVERHEAD] rows above the turtle. */
internal val BIG_JUMP = listOf(1, 2, 3, 4, 5, 5, 5, 5, 4, 3, 2, 1, 0)
/** Confetti, a pixel each, in the palette's brightest. */
internal val CONFETTI = listOf('R', 'Y', 'G', 'J', 'O', 'D', 'L')
/** The waving flipper, beside the chin. */
internal val WAVE_UP = Overlay(TurtleSprites.flipperUp, 22, OVERHEAD + 5)
internal val WAVE_OUT = Overlay(TurtleSprites.flipperOut, 22, OVERHEAD + 5)

/** Thought dots rising from the head, smallest first. */
internal val THOUGHT = listOf(
  Overlay(listOf("#"), 19, 4, Ink.Accent),
  Overlay(listOf("#"), 21, 2, Ink.Accent),
  Overlay(listOf("##", "##"), 23, 0, Ink.Accent),
)
internal val SHIVER = listOf(1, 0, -1, 0, 1, 0)

/** The dots that lead from the shell up to a dream, clear of the shell and the bubble. */
private val DREAM_DOTS = listOf(Overlay(TurtleSprites.bubbleDots[0], 18, 10), Overlay(TurtleSprites.bubbleDots[1], 19, 8))

/** Where a z sits as it drifts up and right from the shell. */
private val Z_PATH = listOf(17 to 5, 18 to 4, 18 to 3, 19 to 2, 20 to 1, 21 to 0)

@Composable
internal fun animationsOff(): Boolean {
  val context = LocalContext.current
  return remember(context) {
    Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
  }
}
