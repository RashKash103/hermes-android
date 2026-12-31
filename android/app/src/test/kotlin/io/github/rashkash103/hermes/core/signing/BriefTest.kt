package io.github.rashkash103.hermes.core.signing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BriefTest {
  @Test
  fun aShortLineStaysAsItIs() = assertEquals("git push origin main", brief("git push origin main"))

  @Test
  fun aLongTextBecomesOneLineCutAtAWord() {
    val s = brief("for f in \$(find . -name '*.log'); do\n  gzip \"\$f\" && mv \"\$f.gz\" /archive/logs/2026/12/ ; done", max = 40)
    assertEquals("for f in \$(find . -name '*.log'); do", s)
    val long = brief("Summarize every unread email from the last week and post the summary in this thread each morning")
    assertTrue(long.endsWith("…"))
    assertTrue(long.length <= 60)
    assertTrue(!long.contains("  "))
  }
}
