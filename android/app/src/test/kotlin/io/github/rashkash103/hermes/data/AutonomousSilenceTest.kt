package io.github.rashkash103.hermes.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Hermes' own cases for is_autonomous_silence_response (tests/gateway/test_response_filters.py, v1.0.7). */
class AutonomousSilenceTest {
  private fun silent(s: String) = assertTrue(s, AutonomousSilence.matches(s))

  private fun delivered(s: String) = assertFalse(s, AutonomousSilence.matches(s))

  @Test
  fun markerWithOwnLineNote() {
    silent("[SILENT]")
    silent("[SILENT]\n\nNothing new this tick.")
    silent("2 deals filtered\n\n[SILENT]")
    silent("no_reply\nduplicate inbound, already handled")
    silent("[SILENT] No changes detected")
  }

  @Test
  fun translatedAndDriftedMarkers() {
    silent("[静默]\n\nNothing new this tick.")
    silent("2 deals filtered\n\n[沉默]")
    silent("静默")
    silent("[审核]")
    silent("2 deals filtered\n\n[审核]")
    for (v in listOf("【静默】", "静默。", "【沉默】", "沉默。", "**[静默]**", "NO_REPLY.")) silent(v)
    delivered("the lane said 静默 mid-sentence and kept talking")
    delivered("the lane wrote 审核 mid-sentence and kept talking")
  }

  @Test
  fun invisibleFormatCharacters() {
    silent("[\u200bSILENT]")
    silent("\u200b[SILENT] nothing new this tick")
    silent("[SILENT]\u2060\n\nNothing new this tick.")
    delivered("\u200b\ufeff")
    delivered("the lane said \u200bSILENT mid-sentence and kept talking")
  }

  @Test
  fun paddedBrackets() {
    for (v in listOf("[ SILENT ]", "[SILENT ]", "[ SILENT]")) {
      silent(v)
      silent("$v\n\nNothing new this tick.")
      silent("2 deals filtered\n\n$v")
    }
    silent("[\tSILENT\t]")
    delivered("the tag [ SILENT ] means quiet")
    delivered("[ no changes ] is what the watcher printed")
    delivered("a status update [ SILENT ] for this tick")
  }

  @Test
  fun codeFormatting() {
    for (v in listOf(
      "`[SILENT]`", "``[SILENT]``", "```\n[SILENT]\n```", "```text\n[SILENT]\n```", "```text block\n[SILENT]\n```",
      "`[SILENT]`\n\nNothing new this tick.", "2 deals filtered\n\n`[SILENT]`", "`[SILENT]` No changes detected",
      "``[SILENT]`` No changes detected", "`NO_REPLY`",
    )) {
      silent(v)
    }
    delivered("Reply with `[SILENT]` when there is nothing new.")
    delivered("Report\n\nThe job emits `[SILENT]` on quiet ticks.\n\nDone.")
    delivered("```python\nprint('[SILENT] handling')\n```")
  }

  @Test
  fun damagedMarkersAreSilenceAndLookalikesAreNot() {
    val damaged = listOf(
      "[", "[\n", "[S", "[SIL", "[SILEN",
      "[SILENT", "[silent", "[SILENT\n",
      "[SLENT]", "[SLIENT]", "[SILNET]", "[SILENTT]", "[SIILENT]", "[SILEMT]", "[SLENT", "[ SLIENT ]",
      "[ SILENT ]", "[SILENT ]", "[ SILENT]", "[  SILENT\t]", "[\n\nSILENT]", "[\nSILENT\n]",
      "  [SILENT]  \n",
      "[\u200bSILENT]", "\ufeff[SLENT]", "[SIL\u200bENT]",
      "[ＳＩＬＥＮＴ]", "［SILENT］",
      "[S\u0130LENT]",
      "`[SLIENT]`", "```\n[SLENT]\n```", "**[ SILENT ]**", "[SILENT].",
    )
    val mustDeliver = listOf(
      "[URGENT]", "[ALERT]", "[SILVER] price moved", "[SLENT] extra words", "[SILVER]", "[SILENCE]",
      "[SILENTLY]", "[LENT]", "[SIGNAL]", "[TALENT]", "[CLIENT]", "[SILENT-mode] rollout finished",
      "[SILENT No changes detected", "[SLIENT] 2 deals moved", "[ SILVER", "[ok]", "[]", "[ ]",
      "S", "SLENT", "Silent retry succeeded", "Nothing new [SLENT] but here is the digest",
      "Reply with `[SILENT]` when there is nothing new.", "Price up 3%\n\n[SILVER]",
      "Built a helper where --silent-empty emits [SILENT] when empty.",
      "[\n\nSILVER moved 3%]", "\u200b\ufeff", "\u200b\n\u200b", "",
      "```\n[SILENT] handling is enabled\n```", "```\n[SLENT] handling is enabled\n```",
    )
    assertEquals(emptyList<String>(), damaged.filterNot(AutonomousSilence::matches))
    assertEquals(emptyList<String>(), mustDeliver.filter(AutonomousSilence::matches))
  }

  @Test
  fun theListsFlattenedReplies() {
    // session.list sends last_reply on one line (newlines become spaces), shortened.
    silent("[SILENT]")
    silent("[SILENT]  Nothing new this tick.")
    delivered("Early meetings tomorrow (Fri Dec 18):  - **11:00–12:00** Spr...")
  }
}
