package io.github.rashkash103.hermes.ui.artifacts

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.rashkash103.hermes.data.DashboardForms
import io.github.rashkash103.hermes.data.ThreadRepositoryTest
import io.github.rashkash103.hermes.ui.theme.HermesTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** A form on a dashboard opened outside a thread: from the Library, or a pin made there. */
@RunWith(AndroidJUnit4::class)
class FormViewTest {
  @get:Rule(order = 0) val retry = io.github.rashkash103.hermes.testing.RetryReentrantMeasure()

  @get:Rule(order = 1) val compose = createComposeRule()

  private val scope = CoroutineScope(Dispatchers.Unconfined)
  private val sent = java.util.concurrent.CopyOnWriteArrayList<String>()
  private val forms = DashboardForms(ThreadRepositoryTest.FakeGateway(), scope) { session, _, _ -> sent += session }

  private val form = Dashboard.parse(
    """{"sections": [{"type": "form", "title": "Track a release", "submit": "Track",
      "fields": [{"key": "title", "label": "Title", "required": true}]}]}""",
  )!!.sections.single() as Dashboard.Form

  @After fun stop() = scope.cancel()

  private fun show(origin: FormOrigin) = compose.setContent {
    HermesTheme(dynamicColor = false) {
      CompositionLocalProvider(LocalDashboardForms provides forms) { FormView(form, origin) }
    }
  }

  @Test
  fun sendsToTheThreadHermesShowedItIn() {
    show(FormOrigin("releases", "Releases", refresh = {}, thread = "s7"))
    compose.onNodeWithTag("form-open").assertIsEnabled().performClick()
    compose.onNodeWithText("Title *").performTextInput("Dune")
    compose.onNodeWithTag("form-send").performClick()
    compose.waitUntil { sent.isNotEmpty() }
    assertEquals(listOf("s7"), sent)
  }

  @Test
  fun aKeptDashboardSendsEvenWithNoThreadKnown() {
    show(FormOrigin("releases", "Releases", refresh = {}))
    compose.onNodeWithTag("form-open").assertIsEnabled()
    compose.onNodeWithText("Open this from its thread to send the form.").assertDoesNotExist()
  }

  @Test
  fun aBlockWithNoThreadCant() {
    show(FormOrigin(null, "Releases", refresh = {}))
    compose.onNodeWithTag("form-open").assertIsNotEnabled()
    compose.onNodeWithText("Open this from its thread to send the form.").assertExists()
  }

  @Test
  fun theReplyShowsWholeAndFormatted() {
    var opened = 0
    val reply = "I'm now tracking **Avengers: Secret Wars**.\n\n" + (1..12).joinToString("\n") { "- Line $it" }
    compose.setContent {
      HermesTheme(dynamicColor = false) {
        StatusPanel(io.github.rashkash103.hermes.data.FormStatus.Done(reply), onOpenThread = { opened++ }, onRetry = {}, onDismiss = {})
      }
    }
    compose.onNodeWithText("Avengers: Secret Wars", substring = true).assertExists()
    compose.onAllNodesWithText("**", substring = true).assertCountEquals(0)
    compose.onNodeWithText("Line 12", substring = true).assertExists()
    compose.onNodeWithText("Open thread").performClick()
    assertEquals(1, opened)
  }
}
