package io.github.rashkash103.hermes.ui.thread

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.rashkash103.hermes.core.rpc.ConnectionState
import io.github.rashkash103.hermes.ui.preview.SampleThreads
import io.github.rashkash103.hermes.ui.theme.HermesTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SubagentScreenTest {
  @get:Rule(order = 0) val retry = io.github.rashkash103.hermes.testing.RetryReentrantMeasure()

  @get:Rule(order = 1) val compose = createComposeRule()

  private val steers = mutableListOf<String>()
  private var stops = 0

  private fun show(running: Boolean) {
    val child = SampleThreads.child(running)
    val state = SubagentUiState(
      goal = "Check the changelog against the merged PRs",
      transcript = child.transcript().copy(running = running),
      running = running,
      loaded = true,
      connection = ConnectionState.Connected,
    )
    compose.setContent {
      HermesTheme(dynamicColor = false) {
        SubagentScreen(state, onSteer = { steers += it }, onStop = { stops++ }, onDismissError = {}, onBack = {})
      }
    }
  }

  @Test
  fun aRunningChildCanBeSteeredOrStopped() {
    show(running = true)
    compose.onNodeWithTag("subagent-status").assertIsDisplayed()
    compose.onNodeWithText("Subagent · working").assertIsDisplayed()
    compose.onNodeWithTag("composer-stop").performClick()
    assertEquals(1, stops)
    compose.onNodeWithTag("composer-input").performTextInput("only the last release")
    compose.onNodeWithTag("composer-steer").performClick()
    assertEquals(listOf("only the last release"), steers)
  }

  @Test
  fun aFinishedChildIsReadOnly() {
    show(running = false)
    compose.onNodeWithText("Subagent · finished").assertIsDisplayed()
    compose.onNodeWithTag("subagent-finished").assertIsDisplayed()
    compose.onNodeWithTag("composer-input").assertDoesNotExist()
  }
}
