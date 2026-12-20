package io.github.rashkash103.hermes.ui.artifacts

import java.time.LocalDate

/**
 * Orders tiles by when they come: a date where there is one, else what the badge says ("Q2 2027",
 * "Summer 2027", "Late 2027", "2028"), read as roughly when in that year. A vague one comes after
 * exact dates in the same stretch ("2027" after everything else in 2027), and those with no time
 * at all ("TBA") come last, in the order given.
 */
internal object ReleaseOrder {
  private val year = Regex("""\b(20\d\d)\b""")
  private val quarter = Regex("""\bq([1-4])\b""")
  private val half = Regex("""\bh([12])\b""")
  private val months = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
  private val unknown = Regex("""\b(tba|tbd|tbc|unannounced|unknown)\b""")

  fun sort(tiles: List<Dashboard.Tile>): List<Dashboard.Tile> {
    val keyed = tiles.map { it to key(it) }
    // Leave a gallery with no time in it at all as it was given.
    if (keyed.all { it.second == null }) return tiles
    return keyed.sortedWith(compareBy(nullsLast()) { it.second }).map { it.first }
  }

  /** Roughly when [t] comes, as a sortable day; null when nothing says. */
  fun key(t: Dashboard.Tile): Double? = t.date?.toEpochDay()?.toDouble() ?: t.badge?.let(::fromWords)

  fun fromWords(text: String): Double? {
    val s = text.lowercase()
    if (unknown.containsMatchIn(s)) return null
    val y = year.find(s)?.groupValues?.get(1)?.toInt() ?: return null
    fun day(month: Int, d: Int) = LocalDate.of(y, month, d).toEpochDay().toDouble()
    quarter.find(s)?.let { return day((it.groupValues[1].toInt() - 1) * 3 + 2, 15) }
    half.find(s)?.let { return if (it.groupValues[1] == "1") day(4, 1) else day(10, 1) }
    months.indexOfFirst { Regex("""\b$it""").containsMatchIn(s) }.takeIf { it >= 0 }?.let { return day(it + 1, 28) }
    return when {
      "spring" in s -> day(4, 20)
      "summer" in s -> day(7, 20)
      "fall" in s || "autumn" in s -> day(10, 20)
      "holiday" in s || "winter" in s -> day(12, 1)
      "early" in s -> day(3, 1)
      "mid" in s -> day(6, 30)
      "late" in s || "end of" in s -> day(10, 15)
      // A bare year: after anything more exact in it.
      else -> day(12, 31) + 0.5
    }
  }
}
