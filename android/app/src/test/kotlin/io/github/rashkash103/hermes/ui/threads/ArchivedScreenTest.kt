package io.github.rashkash103.hermes.ui.threads

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.rashkash103.hermes.data.ThreadSummary
import io.github.rashkash103.hermes.ui.theme.HermesTheme
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ArchivedScreenTest {
  @get:Rule(order = 0) val retry = io.github.rashkash103.hermes.testing.RetryReentrantMeasure()

  @get:Rule(order = 1) val compose = createComposeRule()

  private val now = Instant.parse("2026-12-19T17:00:00Z")
  private val trip = ThreadSummary("s1", "Lisbon trip", "Plan Lisbon", "", now.epochSecond - 7200.0, false, "tui")

  @Test
  fun deletingAsksFirstAndUnarchivingDoesNot() {
    val deleted = mutableListOf<String>()
    val back = mutableListOf<String>()
    val opened = mutableListOf<String>()
    compose.setContent {
      HermesTheme(dynamicColor = false) {
        ArchivedScreen(
          ArchivedUiState(threads = listOf(trip)),
          now = now,
          onBack = {},
          onRefresh = {},
          onOpen = { opened += it.id },
          onUnarchive = { back += it.id },
          onDelete = { deleted += it.id },
        )
      }
    }
    compose.onNodeWithText("Lisbon trip").performClick()
    assertEquals(listOf("s1"), opened)
    compose.onNodeWithTag("archived-delete").performClick()
    compose.onNodeWithText("Delete for good?").assertExists()
    assertEquals(emptyList<String>(), deleted)
    compose.onNodeWithTag("archived-delete-confirm").performClick()
    assertEquals(listOf("s1"), deleted)
    compose.onNodeWithTag("archived-unarchive").performClick()
    assertEquals(listOf("s1"), back)
  }

  @Test
  fun nothingArchivedExplainsHow() {
    compose.setContent {
      HermesTheme(dynamicColor = false) {
        ArchivedScreen(ArchivedUiState(threads = emptyList()), now = now, onBack = {}, onRefresh = {}, onOpen = {}, onUnarchive = {}, onDelete = {})
      }
    }
    compose.onNodeWithTag("archived-empty").assertExists()
    assertEquals(0, compose.onAllNodesWithTag("archived-s1").fetchSemanticsNodes().size)
  }
}
