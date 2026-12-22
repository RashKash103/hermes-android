package io.github.rashkash103.hermes.ui.mascot

import androidx.compose.ui.graphics.Color

/**
 * The turtle, pixel by pixel. Each frame is the same size; one character per pixel, in [palette].
 * The app icon is a separate, flat drawing of the turtle (scripts/turtle-icons.py).
 */
object TurtleSprites {
  const val HEIGHT = 13

  val palette: Map<Char, Color> = mapOf(
    'K' to Color(0xFF1F3D2B), // outline
    'S' to Color(0xFF3F8F5A), // shell
    's' to Color(0xFF8CD17D), // shell pattern
    'H' to Color(0xFFF2C14E), // shell rim
    'B' to Color(0xFFA8E08C), // skin
    'b' to Color(0xFF6FB05C), // skin in shade: the far leg
    'E' to Color(0xFF1B1B1B), // eye
    'W' to Color(0xFFFFFFFF), // eye shine
    'P' to Color(0xFFF28B82), // cheek
    'D' to Color(0xFF8EC9F0), // sweat
    'M' to Color(0xFF8E3B46), // open mouth
    // Dreams and dust
    'R' to Color(0xFFE5484D), // strawberry, heart
    'Y' to Color(0xFFF7D154), // seeds, star
    'G' to Color(0xFF2F9E44), // leaves
    'L' to Color(0xFF9BE37B), // lettuce
    'J' to Color(0xFFE7A6F0), // jellyfish
    'O' to Color(0xFFF59F3B), // fish
    'w' to Color(0xF2FFFFFF), // dream bubble
    'u' to Color(0x99A0A0A0), // dust
    // Papers and the ground
    'p' to Color(0xFFF6F2E8), // paper
    'l' to Color(0xFFB9B1A0), // a line on the paper, a pressed sheet
    'g' to Color(0xFF6DBE5A), // grass
    'd' to Color(0xFFA07A55), // dirt
    'r' to Color(0xFF7A5A3E), // a hole's rim
    'h' to Color(0xFF1E1712), // the hole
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

  /** A "!" above the head. */
  val bang = listOf("#", "#", "#", ".", "#")

  /** Two twinkles, swapped for a sparkle. */
  val twinkle = listOf(listOf(".#.", "#.#", ".#."), listOf("...", ".#.", "..."))

  /** A small z. */
  val zee = listOf("####", "..#.", ".#..", "####")

  /** [base] with some rows replaced: frames differ from the standing turtle in a few rows. */
  private fun edit(base: List<String>, vararg rows: Pair<Int, String>): List<String> =
    base.toMutableList().also { m -> rows.forEach { (i, r) -> m[i] = r } }

  /** A face (rows above the legs) on a pair of legs, so a blink or a yawn can happen mid-stride. */
  fun on(face: List<String>, legs: List<String>): List<String> = face.take(LEGS_FROM) + legs.drop(LEGS_FROM)

  /** The first row of the legs: frames take everything above it from a face. */
  const val LEGS_FROM = 10

  /** Legs together, the other half of the stride from [step]. */
  val stepIn = edit(
    idle,
    10 to ".KKKKBBKKKKKBBKKKKKK....",
    11 to "....KBBK...KBBK.........",
    12 to "....KKKK...KKKK.........",
  )

  /** Flat out: legs stretched fore and aft. */
  val run = edit(
    idle,
    10 to ".KBBKKKKKKKKKKKBBKKK....",
    11 to ".KBBK.........KBBK......",
    12 to ".KKKK.........KKKK......",
  )

  /** Eyes squeezed shut, mouth opening: the start of a yawn. */
  val yawnStart = edit(
    blink,
    7 to ".KsssSSSsSSSsssSKBBPBMK.",
  )

  /** Mid-yawn: mouth wide. */
  val yawn = edit(
    blink,
    7 to ".KsssSSSsSSSsssSKBBPMMK.",
    8 to "KKHHHHHHHHHHHHHHHKBMMK..",
  )

  /** Shouting: eyes wide, mouth open. */
  val shout = edit(
    idle,
    7 to ".KsssSSSsSSSsssSKBBPMMK.",
    8 to "KKHHHHHHHHHHHHHHHKBMMK..",
  )

  /** A kick, with both front legs to be seen (the far one in shade): the near foot drawn back... */
  val kickBack = edit(
    idle,
    10 to ".KKKBBKKKKBBKbbKKKKK....",
    11 to "...KBBK..KBBKbbK........",
    12 to "...KKKK..KKKKKKK........",
  )

  /** ...swung out at the page, the far foot planted... */
  val kickOut = edit(
    idle,
    10 to ".KKKBBKKKKKKKbbKKBBBBBK.",
    11 to "...KBBK.....KbbKKKKKBBK.",
    12 to "...KKKK.....KKKK....KK..",
  )

  /** ...and up, following through. */
  val kickHigh = edit(
    idle,
    9 to "KBKHHHHHHHHHHHHHKBBBK.KK",
    10 to ".KKKBBKKKKKKKbbKKBBBBBBK",
    11 to "...KBBK.....KbbKKKKKKKK.",
    12 to "...KKKK.....KKKK........",
  )

  /** A glance back over the shell. */
  val glance = edit(
    idle,
    5 to ".KSSSSSSSSSSSSSSKBWEBBK.",
    6 to ".KSsSSSsssSSSsSSKBEEBBK.",
  )

  /** [worried] without its bead of sweat, which falls as an overlay. */
  val worriedDry = worried.map { it.replace('D', '.') }

  /** Eyes turned up, thinking. */
  val ponder = edit(
    idle,
    4 to "..KSSSsSSSSsSSSKBBBBWEK.",
    5 to ".KSSSSSSSSSSSSSSKBBBEEK.",
    6 to ".KSsSSSsssSSSsSSKBBBBBK.",
  )

  /** A front flipper raised beside the chin, and swung out: a wave, two frames. */
  val flipperUp = listOf("..KK", ".KBK", "KBK.", "KK..")
  val flipperOut = listOf("....", ".KKK", "KBBK", "KKK.")

  /** A light bulb, lit: an idea. */
  val bulb = listOf(".YY.", "YYYY", "YYYY", ".ll.", ".ll.")

  /** Head half out of the shell, looking. */
  val peek = edit(
    tucked,
    6 to ".KSsSSSsssSSSsSSKKKK....",
    7 to ".KsssSSSsSSSsssSKBWEK...",
    8 to "KKHHHHHHHHHHHHHHHKBBK...",
    9 to ".KKHHHHHHHHHHHHHKKKK....",
  )

  /** A smaller z, for one just rising. */
  val zeeSmall = listOf("###", ".#.", "###")

  /** The dream bubble ('#' its outline), and the two dots that lead up to it. */
  val bubble = listOf(
    ".######.",
    "#wwwwww#",
    "#wwwwww#",
    "#wwwwww#",
    "#wwwwww#",
    "#wwwwww#",
    ".######.",
  )
  val bubbleDots = listOf(listOf("#"), listOf("##"))

  /** What it dreams of, 5 by 5, drawn inside the bubble. */
  val dreams: List<List<String>> = listOf(
    // A strawberry
    listOf(".GGG.", "RRYRR", "RRRRR", ".RYR.", "..R.."),
    // A lettuce leaf
    listOf("..L..", ".LLL.", "LLGLL", ".LGL.", "..G.."),
    // A star
    listOf("..Y..", "YYYYY", ".YYY.", "YY.YY", "Y...Y"),
    // A jellyfish
    listOf(".JJJ.", "JJJJJ", "JEJEJ", "J.J.J", ".J.J."),
    // A fish
    listOf(".....", ".OO.O", "OEOOO", ".OO.O", "....."),
    // A heart
    listOf("RR.RR", "RRRRR", "RRRRR", ".RRR.", "..R.."),
  )

  /** Speed lines behind a running turtle, and a puff of dust at its back foot. */
  val speedLines = listOf("##", "..", "##", "..", ".#")
  val dust = listOf(listOf(".u", "uu"), listOf("u.", ".u"))

  /** A falling bead of sweat. */
  val drop = listOf("D", "D")

  /** The still frame for each mood. */
  fun restFor(mood: TurtleMood): List<String> = when (mood) {
    TurtleMood.Idle, TurtleMood.Working, TurtleMood.Alert -> idle
    TurtleMood.Thinking -> ponder
    TurtleMood.Happy, TurtleMood.Celebrating -> happy
    TurtleMood.Waving -> happy
    TurtleMood.Worried -> worried
    TurtleMood.Asleep -> asleep
    TurtleMood.Offline -> tucked
  }
}
