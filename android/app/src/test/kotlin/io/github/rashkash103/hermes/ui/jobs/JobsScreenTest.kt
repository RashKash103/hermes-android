package io.github.rashkash103.hermes.ui.jobs

import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.github.rashkash103.hermes.data.ScheduledJob
import io.github.rashkash103.hermes.ui.theme.HermesTheme
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class JobsScreenTest {
  @get:Rule(order = 0) val retry = io.github.rashkash103.hermes.testing.RetryReentrantMeasure()

  @get:Rule(order = 1) val compose = createComposeRule()

  private val now = Instant.parse("2026-12-19T17:00:00Z")
  private val brief = ScheduledJob("m1", "Morning brief", "every day at 08:00", "Summarize my day", emptyList(), false, "scheduled",
    Instant.parse("2026-12-20T13:00:00Z"), Instant.parse("2026-12-19T13:00:00Z"), "ok", null)
  private val review = ScheduledJob("p1", "Weekly review", "Sun at 18:00", "Review the week", emptyList(), true, "paused",
    null, null, null, null)

  @Test
  fun pausesResumesAndRemovesAfterAsking() {
    val paused = mutableListOf<Pair<String, Boolean>>()
    val removed = mutableListOf<String>()
    compose.setContent {
      HermesTheme(dynamicColor = false) {
        JobsScreen(
          JobsUiState(jobs = listOf(brief, review)),
          onBack = {}, onRefresh = {},
          onPause = { j, p -> paused += j.id to p },
          onRemove = { removed += it.id },
          now = now, zone = ZoneId.of("America/New_York"),
        )
      }
    }
    compose.onNodeWithText("1 running, 1 paused").assertExists()
    compose.onNodeWithTag("job-switch-m1").assertIsOn().performClick()
    compose.onNodeWithTag("job-switch-p1").assertIsOff().performClick()
    assertEquals(listOf("m1" to true, "p1" to false), paused)
    compose.onNodeWithTag("job-remove-m1").performClick()
    assertEquals(emptyList<String>(), removed)
    compose.onNodeWithText("Remove Morning brief?").assertExists()
    compose.onNodeWithTag("job-remove-confirm").performClick()
    assertEquals(listOf("m1"), removed)
  }

  @Test
  fun noJobsSaysHowToMakeOne() {
    compose.setContent {
      HermesTheme(dynamicColor = false) {
        JobsScreen(JobsUiState(jobs = emptyList()), onBack = {}, onRefresh = {}, onPause = { _, _ -> }, onRemove = {})
      }
    }
    compose.onNodeWithTag("jobs-empty").assertExists()
  }
}
