package io.github.rashkash103.hermes.ui.components

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.rashkash103.hermes.data.TranscriptItem
import io.github.rashkash103.hermes.ui.theme.HermesTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Hermes 1.1's "Schedule these jobs?" card: each job can be left out of the allow. */
@RunWith(AndroidJUnit4::class)
class ApprovalCardTest {
  @get:Rule(order = 0) val retry = io.github.rashkash103.hermes.testing.RetryReentrantMeasure()

  @get:Rule(order = 1) val compose = createComposeRule()

  private val card = TranscriptItem.Approval(
    "prompt-p1", "p1", 7, "cron_create", "Two jobs that message you", listOf("once", "deny", "session", "always"), open = true,
    approvalKind = "schedule",
    jobs = listOf(TranscriptItem.ApprovalJob(1, "Morning weather", "Every day at 7:00"), TranscriptItem.ApprovalJob(2, "Release check", "Mondays at 9:00")),
    why = "Hermes asks before saving a job that runs later.",
  )

  @Test
  fun aJobLeftOutIsLeftOutOfTheAllow() {
    val chosen = mutableListOf<Pair<String, List<Int>?>>()
    compose.setContent { HermesTheme { ApprovalCard(card, onChoose = { c, kept -> chosen += c to kept }) } }
    compose.onNodeWithText("Schedule these jobs?").assertExists()
    compose.onNodeWithText("cron_create").assertDoesNotExist()
    compose.onNodeWithTag("approval-why").assertExists()
    compose.onNodeWithTag("approval-jobs-count").assertTextEquals("2 of 2 selected")
    compose.onNodeWithTag("approval-job-1").performClick()
    compose.onNodeWithTag("approval-jobs-count").assertTextEquals("1 of 2 selected")
    compose.onNodeWithTag("approve-once").performClick()
    compose.onNodeWithTag("approval-job-2").performClick()
    // Nothing ticked: only "Don't allow" is left, and it carries no selection.
    compose.onNodeWithTag("approve-once").assertIsNotEnabled()
    compose.onNodeWithTag("approve-always").assertIsNotEnabled()
    compose.onNodeWithTag("approve-deny").assertIsEnabled().performClick()
    assertEquals(listOf("once" to listOf(2), "deny" to null), chosen)
  }

  @Test
  fun aCommandCardShowsItsCommandAndSendsNoSelection() {
    val chosen = mutableListOf<Pair<String, List<Int>?>>()
    val command = TranscriptItem.Approval(
      "prompt-p2", "p2", 7, "rm -rf build", "recursive delete", listOf("once", "deny"), open = true,
      effect = TranscriptItem.ApprovalEffect("send", listOf("bob@example.com"), "work", reversible = false),
    )
    compose.setContent { HermesTheme { ApprovalCard(command, onChoose = { c, kept -> chosen += c to kept }) } }
    compose.onNodeWithText("Needs approval").assertExists()
    compose.onNodeWithText("rm -rf build").assertExists()
    compose.onNodeWithText("Sends to bob@example.com").assertExists()
    compose.onNodeWithText("Can't be undone.").assertExists()
    compose.onNodeWithTag("approve-once").performClick()
    assertEquals(listOf("once" to null), chosen)
  }
}
