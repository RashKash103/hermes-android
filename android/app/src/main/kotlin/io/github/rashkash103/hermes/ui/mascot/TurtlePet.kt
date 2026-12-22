package io.github.rashkash103.hermes.ui.mascot

/**
 * The turtle as a Hermes pet: the frames of a Petdex sprite sheet (Hermes' agent/pet), one row per
 * state in the current Codex order, six frames each, built from the app's own sprites. A test draws
 * them into the plugin's turtle_pet.png, so Hermes' terminal and desktop show the same turtle.
 */
internal object TurtlePet {
  /** One frame on the turtle's grid: what [TurtleCanvas] draws, with every '#' in [Ink]'s colour. */
  data class Frame(val sprite: List<String>, val lift: Int = 0, val shift: Int = 0, val extras: List<Overlay> = emptyList())

  /** Rows top to bottom (agent/pet/constants.py CODEX_STATE_ROWS); "running-left" is drawn mirrored. */
  val rows: List<Pair<String, List<Frame>>> = with(TurtleSprites) {
    val walk = listOf(
      Frame(on(idle, step), lift = 1), Frame(idle), Frame(on(idle, stepIn), lift = 1), Frame(idle),
      Frame(run, lift = 1, extras = listOf(Overlay(speedLines, 0, OVERHEAD + 3), Overlay(dust[0], 0, OVERHEAD + 11))),
      Frame(stepIn, extras = listOf(Overlay(speedLines, 1, OVERHEAD + 3), Overlay(dust[1], 0, OVERHEAD + 11))),
    )
    val confetti = listOf(Triple(2, 0, 'R'), Triple(6, -2, 'Y'), Triple(9, 1, 'G'), Triple(13, -3, 'J'), Triple(17, 0, 'O'), Triple(21, -1, 'D'), Triple(24, 2, 'L'))
    listOf(
      "idle" to listOf(Frame(idle), Frame(idle), Frame(blink), Frame(idle), Frame(glance), Frame(idle, lift = 1)),
      "running-right" to walk,
      "running-left" to walk,
      "waving" to List(6) { i -> Frame(happy, extras = listOf(if (i % 2 == 0) WAVE_UP else WAVE_OUT) + if (i >= 4) listOf(Overlay(twinkle[i % 2], 3, 0, Ink.Accent)) else emptyList()) },
      "jumping" to listOf(0, 2, 4, 5, 3, 1).mapIndexed { i, h ->
        Frame(happy, lift = h, extras = confetti.mapNotNull { (c, r, ink) -> (r + i * 3).takeIf { it in 0 until GRID_H }?.let { Overlay(listOf("$ink"), c, it) } })
      },
      "failed" to (7..12).mapIndexed { i, row -> Frame(worriedDry, shift = SHIVER[i], extras = listOf(Overlay(drop, 23, row))) },
      "waiting" to listOf(1, 1, 0, 0, 1, 0).mapIndexed { i, h -> Frame(idle, lift = h, extras = if (i % 4 == 3) emptyList() else listOf(Overlay(bang, 22, 0, Ink.Accent))) },
      "running" to walk,
      "review" to listOf(
        Frame(ponder, extras = THOUGHT.take(1)), Frame(ponder, extras = THOUGHT.take(2)), Frame(ponder, extras = THOUGHT),
        Frame(blink, extras = THOUGHT), Frame(idle, lift = 1, extras = listOf(Overlay(bulb, 21, 0))), Frame(ponder, extras = THOUGHT),
      ),
    )
  }

  /** The layers of [frame], as [TurtleCanvas] stacks them. */
  fun layers(frame: Frame): List<Overlay> = listOf(Overlay(frame.sprite, frame.shift, OVERHEAD - frame.lift)) + frame.extras
}
