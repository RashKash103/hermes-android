package io.github.rashkash103.hermes.ui.memory

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.rashkash103.hermes.core.bridge.MemoryOp
import io.github.rashkash103.hermes.core.bridge.MemoryWrite
import io.github.rashkash103.hermes.data.MemoryProblem
import io.github.rashkash103.hermes.data.MemoryReviewState
import io.github.rashkash103.hermes.ui.theme.HermesTheme
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MemoryScreenTest {
  @get:Rule(order = 0) val retry = io.github.rashkash103.hermes.testing.RetryReentrantMeasure()

  @get:Rule(order = 1) val compose = createComposeRule()

  private val now = Instant.parse("2026-12-19T17:00:00Z")
  private val write = MemoryWrite("a1b2c3d4", target = "user", createdAt = now.epochSecond - 600.0, ops = listOf(MemoryOp("add", content = "Flies out of LIS")))

  private fun show(problem: MemoryProblem?, onRemember: () -> Unit = {}, onDiscard: () -> Unit = {}) = compose.setContent {
    HermesTheme(dynamicColor = false) {
      MemoryScreen(
        MemoryUiState(MemoryReviewState(listOf(write), loaded = true, problems = listOfNotNull(problem).associateBy { write.id })),
        onBack = {}, onRefresh = {}, onRemember = { onRemember() }, onDiscard = { onDiscard() }, now = now,
      )
    }
  }

  @Test
  fun aStaleWriteSaysSoAndOffersOnlyDiscard() {
    var discarded = 0
    show(MemoryProblem(stale = true, reason = "Entry changed since it was staged"), onDiscard = { discarded++ })
    compose.onNodeWithText("Out of date").assertExists()
    compose.onNodeWithTag("memory-remember").assertDoesNotExist()
    compose.onNodeWithTag("memory-discard").performClick()
    assertEquals(1, discarded)
  }

  @Test
  fun anotherRefusalShowsHermesReasonAndLetsYouRetry() {
    var tries = 0
    show(MemoryProblem(stale = false, reason = "Memory at 1400/1375 chars."), onRemember = { tries++ })
    compose.onNodeWithText("Memory at 1400/1375 chars.").assertExists()
    compose.onNodeWithText("Try again").performClick()
    assertEquals(1, tries)
  }

  @Test
  fun aFreshWriteHasNoNote() {
    show(null)
    compose.onNodeWithTag("memory-problem").assertDoesNotExist()
    compose.onNodeWithText("Remember").assertExists()
  }
}
