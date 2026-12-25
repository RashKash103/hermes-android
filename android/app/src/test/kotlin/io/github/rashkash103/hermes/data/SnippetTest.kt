package io.github.rashkash103.hermes.data

import org.junit.Assert.assertEquals
import org.junit.Test

class SnippetTest {
  private fun check(expected: String, text: String) = assertEquals(expected, Snippet.of(text))

  @Test
  fun onlyTheFirstLineShows() {
    // Hermes makes each newline a space, so a paragraph break is two.
    check("You're on v1.0.6 and everything checks out.", "You're on v1.0.6 and everything checks out.  **Check results...")
    check("First", "First\nSecond")
    check("Weather", "## Weather  It's sunny.")
    check("After the rule", "---  After the rule")
    check("", "  ")
  }

  @Test
  fun aReplyThePhoneReadIsShapedAsHermesShapesOne() {
    assertEquals("Short.", Snippet.shaped("  Short.\n"))
    val long = "I'm now tracking **Avengers: Secret Wars**.\n\nIt opens in US theaters on Friday."
    assertEquals("I'm now tracking **Avengers: Secret Wars**.  It opens in US ...", Snippet.shaped(long))
    // So the row's line is the same whichever of the two it came from.
    assertEquals(Snippet.of("I'm now tracking **Avengers: Secret Wars**.  It opens in US ..."), Snippet.of(Snippet.shaped(long)))
  }

  @Test
  fun markdownIsDropped() {
    check("Early meetings - 11:00–12:00 Spr...", "Early meetings - **11:00–12:00** Spr...")
    check("Check results and mo...", "**Check results and mo...")
    check("Run hermes config che...", "Run `hermes config che...")
    check("see the docs now", "see [the docs](https://x.example/a) now")
    check("see the docs", "see [the docs](https://x.exam...")
    check("very important, really", "*very* __important__, ~~really~~")
    check("Done", "- [x] Done")
    check("Sunny.", "::preview{file=\"/opt/data/forecast.html\"}  Sunny.")
    check("Sunny.", "Sunny. ::preview{file=\"/opt/data/fore...")
  }

  @Test
  fun plainTextIsLeftAlone() {
    listOf("2 * 3 * 4 = 24", "set MAX_OLD_SPACE and my_var_name", "a::b{c}", "5 > 3", "#42 is merged", "I ran it again. It saved 9 games:...")
      .forEach { check(it, it) }
    check("glob **/*.kt and __init__", "glob `**/*.kt` and `__init__`")
  }
}
