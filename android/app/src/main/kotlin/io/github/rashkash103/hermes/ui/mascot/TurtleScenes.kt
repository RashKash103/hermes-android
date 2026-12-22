package io.github.rashkash103.hermes.ui.mascot

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/**
 * The turtle stomping a stack of papers flat, while Hermes compresses a thread. It hops and lands
 * on the stack, a sheet flattens each time, and once the stack is flat more papers come and it
 * starts again. When [done], it ends on the flat stack with a hop and a sparkle.
 */
@Composable
fun StompingTurtle(done: Boolean, modifier: Modifier = Modifier, size: Dp = 180.dp, contentDescription: String? = null) {
  val still = LocalInspectionMode.current || animationsOff()
  var scene by remember { mutableStateOf(Stomp(loose = if (done) 0 else 2, flat = if (done) Stomp.SHEETS else 2)) }
  val finished by rememberUpdatedState(done)
  if (!still) {
    LaunchedEffect(Unit) {
      var s = Stomp(loose = Stomp.SHEETS, flat = 0)
      scene = s
      var stomps = 0
      // At least a couple of stomps, even if Hermes is quick, so it reads as squashing.
      while (!finished || stomps < 2) {
        if (s.loose == 0) {
          // Flat: more papers come, one by one, lifting the turtle.
          delay(450)
          for (n in 1..Stomp.SHEETS) {
            s = Stomp(loose = n, flat = 0)
            scene = s
            delay(140)
          }
          delay(250)
        }
        for (h in STOMP_HOP) {
          scene = s.copy(lift = h)
          delay(40)
        }
        s = Stomp(loose = s.loose - 1, flat = s.flat + 1)
        scene = s.copy(dust = true)
        stomps++
        delay(160)
        scene = s
        delay(260)
      }
      // Done: whatever is left goes flat, then a hop with a sparkle.
      s = Stomp(loose = 0, flat = Stomp.SHEETS)
      scene = s.copy(dust = true)
      delay(200)
      var beat = 0
      while (true) {
        for (h in HOP) {
          scene = s.copy(lift = h, happy = true, beat = beat)
          delay(38)
        }
        repeat(8) {
          beat++
          scene = s.copy(happy = true, beat = beat)
          delay(240)
        }
      }
    }
  }
  val shown = if (still) Stomp(loose = if (done) 0 else 2, flat = if (done) Stomp.SHEETS else 2, happy = done) else scene
  PixelCanvas(Stomp.W, Stomp.H, shown.layers(), modifier, size, contentDescription)
}

/** One frame of [StompingTurtle]: [loose] sheets on [flat] pressed ones, the turtle on top. */
internal data class Stomp(
  val loose: Int,
  val flat: Int,
  val lift: Int = 0,
  val dust: Boolean = false,
  val happy: Boolean = false,
  val beat: Int = 0,
) {
  fun layers(): List<Overlay> {
    val rows = buildList {
      repeat(loose) { i ->
        val o = SHEET_OFFSETS[i % SHEET_OFFSETS.size]
        add(o to "K" + "ppp" + "lllll" + "pp" + "llllll" + "ppp" + "K")
        add(o to "K" + "p".repeat(19) + "K")
      }
      repeat(flat) { i -> add(0 to "K" + (if (i % 2 == 0) "l" else "p").repeat(21) + "K") }
      add(0 to "K".repeat(23))
    }
    val top = H - rows.size
    val pile = rows.mapIndexed { r, (o, line) -> Overlay(listOf(line), PILE_COL + o, top + r) }
    // The turtle's feet stand on the stack's top edge.
    val turtle = Overlay(if (happy) TurtleSprites.happy else TurtleSprites.idle, TURTLE_COL, top - TurtleSprites.HEIGHT + 1 - lift)
    val puffs = if (dust) listOf(Overlay(listOf(".u", "uu"), 0, top - 1), Overlay(listOf("u.", "uu"), W - 3, top - 1)) else emptyList()
    val sparkle = if (happy) {
      listOf(
        Overlay(TurtleSprites.twinkle[beat % 2], W - 4, 0, Ink.Accent),
        Overlay(TurtleSprites.twinkle[(beat + 1) % 2], 1, 2, Ink.Accent),
      )
    } else {
      emptyList()
    }
    return pile + turtle + puffs + sparkle
  }

  companion object {
    const val W = 30
    const val H = 27
    const val SHEETS = 4
    private const val PILE_COL = 3
    private const val TURTLE_COL = 4
    private val SHEET_OFFSETS = listOf(0, 1, -1, 1, 0)
  }
}

/** Up and down for a stomp: higher than a hop, and straight down. */
private val STOMP_HOP = listOf(2, 4, 5, 6, 6, 5, 3, 0)

/**
 * The turtle kicking a crumpled page into a pit, while Hermes starts a thread over. It shouts three
 * times, each bubble bigger than the last and shaking harder ("!", "!!", "!!!"), draws its front
 * foot back and kicks; the page arcs into the pit. While Hermes is still at it, another page goes
 * the same way. When [done], the pit closes over them and the turtle hops, with a sparkle.
 */
@Composable
fun KickingTurtle(done: Boolean, modifier: Modifier = Modifier, size: Dp = 210.dp, contentDescription: String? = null) {
  val still = LocalInspectionMode.current || animationsOff()
  var scene by remember { mutableStateOf(if (done) Kick.closed() else Kick()) }
  val finished by rememberUpdatedState(done)
  if (!still) {
    LaunchedEffect(Unit) {
      var kicks = 0
      var beat = 0
      while (!finished || kicks < 1) {
        scene = Kick()
        delay(if (kicks == 0) 300 else 200)
        // Three shouts, each louder; the first kick only.
        val shouts = if (kicks == 0) 3 else 0
        for (n in 1..shouts) {
          repeat(if (n < 3) 6 else 11) {
            scene = Kick(shouts = n, pose = Kick.Pose.Shout, beat = beat++)
            delay(FRAME)
          }
        }
        // The front foot back, the bubbles still shaking...
        repeat(4) {
          scene = Kick(shouts = shouts, pose = Kick.Pose.Back, shift = -1, beat = beat++)
          delay(FRAME)
        }
        // ...and the kick: the foot meets the page, then follows through as it flies.
        scene = Kick(pose = Kick.Pose.Out, shift = 1)
        delay(FRAME)
        Kick.flight.forEachIndexed { i, page ->
          scene = Kick(page = page, pose = if (i < 3) Kick.Pose.High else Kick.Pose.Stand, shift = KICK_EASE.getOrElse(i) { 0 })
          delay(FRAME)
        }
        scene = Kick(page = null, puff = true)
        kicks++
        delay(260)
      }
      // Done: the pit closes over the pages, and a hop.
      scene = Kick(page = null, holeWidth = Kick.HOLE / 2 + 1)
      delay(160)
      while (true) {
        for (h in HOP) {
          scene = Kick.closed(lift = h, beat = beat)
          delay(38)
        }
        repeat(8) {
          beat++
          scene = Kick.closed(beat = beat)
          delay(240)
        }
      }
    }
  }
  val shown = if (still) (if (done) Kick.closed() else Kick(shouts = 3, pose = Kick.Pose.Shout)) else scene
  PixelCanvas(Kick.W, Kick.H, shown.layers(), modifier, size, contentDescription)
}

/** How long each frame of the kick shows. */
private const val FRAME = 60L

/** How far forward the turtle is through the kick, frame by frame, settling back. */
private val KICK_EASE = listOf(2, 2, 2, 1, 1, 1, 0)

/** One frame of [KickingTurtle]: the turtle, its shouts, the page where it is, and the pit. */
internal data class Kick(
  val page: Pair<Int, Int>? = REST,
  val shouts: Int = 0,
  val pose: Pose = Pose.Stand,
  val shift: Int = 0,
  val lift: Int = 0,
  val holeWidth: Int = HOLE,
  val puff: Boolean = false,
  /** Counts frames: it shakes the bubbles and twinkles the sparkle. */
  val beat: Int = 0,
) {
  enum class Pose { Stand, Shout, Back, Out, High, Happy }

  fun layers(): List<Overlay> = buildList {
    add(Overlay(listOf("g".repeat(W)), 0, GROUND))
    add(Overlay(listOf("d".repeat(W)), 0, GROUND + 1))
    add(Overlay(listOf("d".repeat(W)), 0, GROUND + 2))
    if (holeWidth > 0) {
      val c = HOLE_CENTER - holeWidth / 2
      val inside = holeWidth - 2
      add(Overlay(listOf("K" + "r".repeat(inside) + "K"), c, GROUND - 1))
      add(Overlay(listOf("r" + "h".repeat(inside) + "r"), c, GROUND))
      add(Overlay(listOf("." + "h".repeat(inside) + "."), c, GROUND + 1))
      if (inside > 2) add(Overlay(listOf(".." + "h".repeat(inside - 2) + ".."), c, GROUND + 2))
    }
    val turtle = when (pose) {
      Pose.Stand -> TurtleSprites.idle
      Pose.Shout -> TurtleSprites.shout
      Pose.Back -> TurtleSprites.kickBack
      Pose.Out -> TurtleSprites.kickOut
      Pose.High -> TurtleSprites.kickHigh
      Pose.Happy -> TurtleSprites.happy
    }
    add(Overlay(turtle, shift, BASE - lift))
    page?.let { (c, r) -> add(Overlay(if ((c + r) % 2 == 0) PAGE else PAGE_TURNED, c, r)) }
    SHOUTS.take(shouts).forEachIndexed { i, b ->
      val (dx, dy) = SHAKES[i].let { it[beat % it.size] }
      add(b.copy(col = b.col + dx, row = b.row + dy))
    }
    if (puff) add(Overlay(listOf("u...u", ".u.u.", "..u.."), HOLE_CENTER - 2, GROUND - 6))
    if (pose == Pose.Happy) {
      add(Overlay(TurtleSprites.twinkle[beat % 2], HOLE_CENTER - 1, GROUND - 5, Ink.Accent))
      add(Overlay(TurtleSprites.twinkle[(beat + 1) % 2], 24, 4, Ink.Accent))
    }
  }

  companion object {
    const val W = 47
    const val H = 26
    const val HOLE = 11
    private const val GROUND = H - 3
    private const val HOLE_CENTER = 35

    /** The turtle's top row, standing on the grass. */
    private const val BASE = GROUND - TurtleSprites.HEIGHT + 1

    /** A crumpled page, two ways round so it tumbles. */
    private val PAGE = listOf(".KKK.", "KplpK", "KlppK", "KpplK", ".KKK.")
    private val PAGE_TURNED = listOf(".KKK.", "KpplK", "KplpK", "KlppK", ".KKK.")

    /** Where the page waits, on the grass at the turtle's front foot. */
    private val REST = 23 to GROUND - 5

    /** The page's flight from the kick into the pit. */
    val flight = listOf(
      25 to GROUND - 7, 27 to GROUND - 9, 29 to GROUND - 10, 31 to GROUND - 10,
      32 to GROUND - 8, 33 to GROUND - 5, 33 to GROUND - 2, 33 to GROUND + 1,
    )

    /** Three shouts ('#' the bubble, 'K' the marks), each bigger than the last, tails toward the turtle. */
    private val SHOUTS = listOf(
      Overlay(
        listOf(".#####.", "#wwwww#", "#wwKww#", "#wwKww#", "#wwKww#", "#wwwww#", "#wwKww#", "#wwwww#", ".#####.", ".#....."),
        10, 3,
      ),
      Overlay(
        listOf(
          ".#######.", "#wwwwwww#", "#wwKwKww#", "#wwKwKww#", "#wwKwKww#", "#wwwwwww#", "#wwKwKww#", "#wwwwwww#",
          ".#######.", "#........",
        ),
        19, 2,
      ),
      Overlay(
        listOf(
          ".#############.", "#wwwwwwwwwwwww#", "#wwKKwwKKwwKKw#", "#wwKKwwKKwwKKw#", "#wwKKwwKKwwKKw#",
          "#wwKKwwKKwwKKw#", "#wwwwwwwwwwwww#", "#wwKKwwKKwwKKw#", "#wwwwwwwwwwwww#", ".#############.",
          "#..............",
        ),
        30, 1,
      ),
    )

    /** How each shout shakes, frame by frame (columns, rows): a twitch, a jitter, a rattle. */
    private val SHAKES = listOf(
      listOf(0 to 0, 0 to 0, 1 to 0, 0 to 0, 0 to 0, -1 to 0),
      listOf(0 to 0, 1 to 0, 0 to -1, -1 to 0, 0 to 1, 1 to 0),
      listOf(0 to 0, 2 to -1, -1 to 0, 1 to 1, -2 to 0, 1 to -1, 0 to 1, -1 to -1),
    )

    fun closed(lift: Int = 0, beat: Int = 0) = Kick(page = null, holeWidth = 0, pose = Pose.Happy, lift = lift, beat = beat)
  }
}
