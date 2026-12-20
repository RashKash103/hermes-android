package io.github.rashkash103.hermes.ui.mascot

import androidx.compose.ui.graphics.Color

/**
 * The turtle, pixel by pixel. Each frame is the same size; one character per pixel, in [palette].
 * scripts/turtle-icons.py reads [icon] from this file to draw the launcher and notification icons,
 * so keep each frame as a listOf of string literals.
 */
object TurtleSprites {
  const val HEIGHT = 13

  val palette: Map<Char, Color> = mapOf(
    'K' to Color(0xFF1F3D2B), // outline
    'S' to Color(0xFF3F8F5A), // shell
    's' to Color(0xFF8CD17D), // shell pattern
    'H' to Color(0xFFF2C14E), // shell rim
    'B' to Color(0xFFA8E08C), // skin
    'E' to Color(0xFF1B1B1B), // eye
    'W' to Color(0xFFFFFFFF), // eye shine
    'P' to Color(0xFFF28B82), // cheek
    'D' to Color(0xFF8EC9F0), // sweat
  )

  /** Standing, facing right. */
  val idle = listOf(
    "......KKKKKK............",
    "....KKSSSSSSKK..........",
    "...KSSsSSSSsSSK..KKKK...",
    "..KSSsssSSsssSSKKBBBBK..",
    "..KSSSsSSSSsSSSKBBBBBBK.",
    ".KSSSSSSSSSSSSSSKBBBWEK.",
    ".KSsSSSsssSSSsSSKBBBEEK.",
    ".KsssSSSsSSSsssSKBBPBBK.",
    "KKHHHHHHHHHHHHHHHKBBBK..",
    "KBKHHHHHHHHHHHHHKBBBK...",
    ".KKKBBKKKKKKKBBKKKKK....",
    "...KBBK.....KBBK........",
    "...KKKK.....KKKK........",
  )

  /** Mid-stride: the legs swapped. */
  val step = listOf(
    "......KKKKKK............",
    "....KKSSSSSSKK..........",
    "...KSSsSSSSsSSK..KKKK...",
    "..KSSsssSSsssSSKKBBBBK..",
    "..KSSSsSSSSsSSSKBBBBBBK.",
    ".KSSSSSSSSSSSSSSKBBBWEK.",
    ".KSsSSSsssSSSsSSKBBBEEK.",
    ".KsssSSSsSSSsssSKBBPBBK.",
    "KKHHHHHHHHHHHHHHHKBBBK..",
    "KBKHHHHHHHHHHHHHKBBBK...",
    ".KKBBKKKKKKKKKBBKKKK....",
    "..KBBK.......KBBK.......",
    "..KKKK.......KKKK.......",
  )

  /** Eyes shut, for a blink. */
  val blink = listOf(
    "......KKKKKK............",
    "....KKSSSSSSKK..........",
    "...KSSsSSSSsSSK..KKKK...",
    "..KSSsssSSsssSSKKBBBBK..",
    "..KSSSsSSSSsSSSKBBBBBBK.",
    ".KSSSSSSSSSSSSSSKBBBBBK.",
    ".KSsSSSsssSSSsSSKBBBEEK.",
    ".KsssSSSsSSSsssSKBBPBBK.",
    "KKHHHHHHHHHHHHHHHKBBBK..",
    "KBKHHHHHHHHHHHHHKBBBK...",
    ".KKKBBKKKKKKKBBKKKKK....",
    "...KBBK.....KBBK........",
    "...KKKK.....KKKK........",
  )

  /** Eyes closed in a smile. */
  val happy = listOf(
    "......KKKKKK............",
    "....KKSSSSSSKK..........",
    "...KSSsSSSSsSSK..KKKK...",
    "..KSSsssSSsssSSKKBBBBK..",
    "..KSSSsSSSSsSSSKBBBBBBK.",
    ".KSSSSSSSSSSSSSSKBBBEBK.",
    ".KSsSSSsssSSSsSSKBBEBEK.",
    ".KsssSSSsSSSsssSKBBPBBK.",
    "KKHHHHHHHHHHHHHHHKBBBK..",
    "KBKHHHHHHHHHHHHHKBBBK...",
    ".KKKBBKKKKKKKBBKKKKK....",
    "...KBBK.....KBBK........",
    "...KKKK.....KKKK........",
  )

  /** A worried brow, eye down, a bead of sweat. */
  val worried = listOf(
    "......KKKKKK............",
    "....KKSSSSSSKK..........",
    "...KSSsSSSSsSSK..KKKK..D",
    "..KSSsssSSsssSSKKBBBBK.D",
    "..KSSSsSSSSsSSSKBBBKKBK.",
    ".KSSSSSSSSSSSSSSKBBBBBK.",
    ".KSsSSSsssSSSsSSKBBBWEK.",
    ".KsssSSSsSSSsssSKBBPBBK.",
    "KKHHHHHHHHHHHHHHHKBBBK..",
    "KBKHHHHHHHHHHHHHKBBBK...",
    ".KKKBBKKKKKKKBBKKKKK....",
    "...KBBK.....KBBK........",
    "...KKKK.....KKKK........",
  )

  /** In its shell, one eye peeking out. */
  val tucked = listOf(
    "......KKKKKK............",
    "....KKSSSSSSKK..........",
    "...KSSsSSSSsSSK.........",
    "..KSSsssSSsssSSK........",
    "..KSSSsSSSSsSSSK........",
    ".KSSSSSSSSSSSSSSK.......",
    ".KSsSSSsssSSSsSSKK......",
    ".KsssSSSsSSSsssSKEK.....",
    "KKHHHHHHHHHHHHHHHKK.....",
    ".KKHHHHHHHHHHHHHKK......",
    "..KKKKKKKKKKKKKKK.......",
    "........................",
    "........................",
  )

  /** In its shell, eye shut. */
  val asleep = listOf(
    "......KKKKKK............",
    "....KKSSSSSSKK..........",
    "...KSSsSSSSsSSK.........",
    "..KSSsssSSsssSSK........",
    "..KSSSsSSSSsSSSK........",
    ".KSSSSSSSSSSSSSSK.......",
    ".KSsSSSsssSSSsSSKK......",
    ".KsssSSSsSSSsssSKKK.....",
    "KKHHHHHHHHHHHHHHHKK.....",
    ".KKHHHHHHHHHHHHHKK......",
    "..KKKKKKKKKKKKKKK.......",
    "........................",
    "........................",
  )

  /**
   * Seen from above, head up and looking at you: the app and notification icons' turtle
   * (scripts/turtle-icons.py). Its own size, not an animation frame.
   */
  val icon = listOf(
    "........KKKKKK........",
    ".......KBBBBBBK.......",
    "......KBWEBBWEBK......",
    "......KBEEBBEEBK......",
    "......KPBBBBBBPK......",
    ".KKK..KBBKKKKBBK..KKK.",
    "KBBBK..KKBBBBKK..KBBBK",
    "KBBBBKKHHHHHHHHKKBBBBK",
    ".KBBKHHSSSSSSSSHHKBBK.",
    "..KKHSSsSSSSSSsSSHKK..",
    "...KHSSSsssssSSSSHK...",
    "...KHSSSsSSSsSSSSHK...",
    "...KHSsssSSSSsssSHK...",
    "...KHSSSsSSSsSSSSHK...",
    "...KHSSSSsssssSSSHK...",
    "..KKHSSsSSSSSSsSSHKK..",
    ".KBBKHHSSSSSSSSHHKBBK.",
    "KBBBBKKHHHHHHHHKKBBBBK",
    "KBBBK..KKKBBKKK..KBBBK",
    ".KKK.....KBBK.....KKK.",
    "..........KK..........",
  )

  /** A "!" above the head. */
  val bang = listOf("#", "#", "#", ".", "#")

  /** Two twinkles, swapped for a sparkle. */
  val twinkle = listOf(listOf(".#.", "#.#", ".#."), listOf("...", ".#.", "..."))

  /** A small z. */
  val zee = listOf("####", "..#.", ".#..", "####")

  /** The still frame for each mood. */
  fun restFor(mood: TurtleMood): List<String> = when (mood) {
    TurtleMood.Idle, TurtleMood.Working, TurtleMood.Alert -> idle
    TurtleMood.Happy -> happy
    TurtleMood.Worried -> worried
    TurtleMood.Asleep -> asleep
    TurtleMood.Offline -> tucked
  }
}
