package io.github.rashkash103.hermes.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechTest {
  @Test
  fun marksCodeAndAddressesAreNotRead() {
    val md = """
      ## Build cache

      The cache is **18 GB** and _mostly_ old. See [the docs](https://example.com/x) or https://example.com/y.

      ```sh
      du -sh /var/cache
      ```

      - Prune `node_modules`
      1. Then *restart*
      > Careful with root.
    """.trimIndent()
    assertEquals(
      "Build cache\n\nThe cache is 18 GB and mostly old. See the docs or.\nPrune node_modules\nThen restart\nCareful with root.",
      Speech.plain(md),
    )
  }

  @Test
  fun underscoresInsideWordsStay() {
    assertEquals("Set max_tokens to 4096", Speech.plain("Set max_tokens to 4096"))
  }

  @Test
  fun tablesReadRowByRow() {
    assertEquals("Job, Runs\nDeploy, 3", Speech.plain("| Job | Runs |\n|---|---:|\n| Deploy | 3 |"))
  }

  @Test
  fun longTextSplitsAtSentenceEnds() {
    val text = "One two three. " .repeat(40)
    val parts = Speech.chunks(text, 100)
    assertTrue(parts.all { it.length <= 100 })
    assertTrue(parts.dropLast(1).all { it.endsWith(".") })
    assertEquals(text.replace(" ", ""), parts.joinToString("").replace(" ", ""))
  }
}
