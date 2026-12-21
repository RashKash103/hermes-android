package io.github.rashkash103.hermes.ui.jobs

import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.v2.createComposeRule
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
  fun aRoutineOpensItsRunsAndChangeAsksHermes() {
    val opened = mutableListOf<String>()
    val changed = mutableListOf<String>()
    compose.setContent {
      HermesTheme(dynamicColor = false) {
        JobsScreen(
          JobsUiState(jobs = listOf(brief)), onBack = {}, onRefresh = {}, onPause = { _, _ -> }, onRemove = {},
          onOpen = { opened += it.id }, onChange = { changed += it.id },
        )
      }
    }
    compose.onNodeWithText("Routines").assertExists()
    compose.onNodeWithTag("job-change-m1").performClick()
    assertEquals(listOf("m1"), changed)
    assertEquals(emptyList<String>(), opened)
    compose.onNodeWithTag("job-m1").performClick()
    assertEquals(listOf("m1"), opened)
  }

  @Test
  fun theTimelineShowsWhatEachRunSaidAndOpensIt() {
    val opened = mutableListOf<String>()
    compose.setContent {
      HermesTheme(dynamicColor = false) {
        RoutineScreen(
          "Morning brief", "every day at 08:00",
          RoutineUiState(
            runs = listOf(
              io.github.rashkash103.hermes.data.RoutineRun("r2", Instant.parse("2026-12-19T13:00:00Z"), "Rain after **4pm**."),
              io.github.rashkash103.hermes.data.RoutineRun("r1", Instant.parse("2026-12-18T13:00:00Z"), "[SILENT]"),
            ),
          ),
          onBack = {}, onOpenRun = { opened += it },
          now = now, zone = ZoneId.of("America/New_York"),
        )
      }
    }
    compose.onNodeWithTag("run-r2").assertExists()
    compose.onNodeWithText("Yesterday", substring = true).assertExists()
    compose.onNodeWithText("nothing new", substring = true).assertExists()
    compose.onNodeWithText("Open").performClick()
    assertEquals(listOf("r1"), opened)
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
