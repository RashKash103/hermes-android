package io.github.rashkash103.hermes.ui.thread

import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.rashkash103.hermes.core.rpc.ConnectionState
import io.github.rashkash103.hermes.data.SlashCommand
import io.github.rashkash103.hermes.data.SlashCommands
import io.github.rashkash103.hermes.data.Transcript
import io.github.rashkash103.hermes.ui.preview.SampleThreads
import io.github.rashkash103.hermes.ui.theme.HermesTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ThreadScreenTest {
  // Outside the compose rule, so a retry gets a fresh one (see RetryReentrantMeasure).
  @get:Rule(order = 0) val retry = io.github.rashkash103.hermes.testing.RetryReentrantMeasure()

  @get:Rule(order = 1) val compose = createComposeRule()

  private val sent = mutableListOf<String>()
  private val answers = mutableListOf<String>()
  private var stops = 0
  private var newThreads = 0

  private fun show(state: ThreadUiState) = compose.setContent {
    HermesTheme(dynamicColor = false) {
      ThreadScreen(
        state = state,
        onSend = { sent += it },
        onStop = { stops++ },
        onAnswer = { id, _, a -> answers += "$id=$a" },
        onNewThread = { newThreads++ },
        onDismissError = {},
        onUnpair = {},
      )
    }
  }

  private fun scrollTo(tag: String) {
    compose.onNodeWithTag("transcript").performScrollToNode(hasTestTag(tag))
  }

  @Test
  fun showsTranscript() {
    show(ThreadUiState(SampleThreads.finished, ConnectionState.Connected))
    compose.onNodeWithText("Clean up the build cache").assertIsDisplayed()
    compose.onNodeWithText("Free some disk space on the build box").assertIsDisplayed()
    compose.onNodeWithText("du -sh /var/cache/build").assertIsDisplayed()
  }

  @Test
  fun sendsMessage() {
    show(ThreadUiState(SampleThreads.finished, ConnectionState.Connected))
    compose.onNodeWithTag("composer-send").assertIsNotEnabled()
    compose.onNodeWithTag("composer-input").performTextInput("Try again with sudo")
    compose.onNodeWithTag("composer-send").assertIsEnabled().performClick()
    assertEquals(listOf("Try again with sudo"), sent)
  }

  @Test
  fun findsInTheThreadFromTheNewestMatch() {
    show(ThreadUiState(SampleThreads.finished, ConnectionState.Connected))
    compose.onNodeWithContentDescription("More options").performClick()
    compose.onNodeWithTag("thread-find").performClick()
    // The keyboard is find's: no composer while finding.
    compose.onNodeWithTag("composer-input").assertDoesNotExist()
    compose.onNodeWithTag("find-field").performTextInput("CACHE")
    compose.onNodeWithTag("find-count").assertTextEquals("2 of 2")
    compose.onNodeWithTag("find-newer").assertIsNotEnabled()
    compose.onNodeWithTag("find-older").performClick()
    compose.onNodeWithTag("find-count").assertTextEquals("1 of 2")
    compose.onNodeWithTag("find-older").assertIsNotEnabled()
    compose.onNodeWithTag("find-field").performTextClearance()
    compose.onNodeWithTag("find-field").performTextInput("nothing like this")
    compose.onNodeWithTag("find-count").assertTextEquals("None")
    compose.onNodeWithTag("find-close").performClick()
    compose.onNodeWithTag("composer-input").assertIsDisplayed()
  }

  @Test
  fun theContextMeterOpensWhatFillsTheWindow() {
    var opened = 0
    var closed = 0
    var state by mutableStateOf(ThreadUiState(SampleThreads.agents, ConnectionState.Connected))
    compose.setContent {
      HermesTheme(dynamicColor = false) {
        ThreadScreen(
          state = state,
          onSend = {}, onStop = {}, onAnswer = { _, _, _ -> }, onNewThread = {}, onDismissError = {}, onUnpair = {},
          events = ThreadEventActions(onOpenContext = { opened++ }, onCloseContext = { closed++ }),
        )
      }
    }
    compose.onNodeWithTag("context-meter").performClick()
    assertEquals(1, opened)
    state = state.copy(
      context = io.github.rashkash103.hermes.data.ContextState(
        loading = false,
        breakdown = io.github.rashkash103.hermes.data.ContextBreakdown(
          listOf(io.github.rashkash103.hermes.data.ContextBreakdown.Part("conversation", "Conversation", 30000)),
          used = 30000, max = 128000, percent = 23, estimated = false, model = "fake-model",
        ),
      ),
    )
    compose.onNodeWithTag("context-sheet").assertIsDisplayed()
    compose.onNodeWithText("Conversation").assertIsDisplayed()
    compose.onNodeWithText("fake-model · 30k of 128k (23%)").assertIsDisplayed()
  }

  @Test
  fun stopWhileRunning() {
    show(ThreadUiState(SampleThreads.running, ConnectionState.Connected))
    compose.onNodeWithTag("composer-stop").performClick()
    assertEquals(1, stops)
  }

  @Test
  fun typingWhileRunningOffersSteer() {
    show(ThreadUiState(SampleThreads.running, ConnectionState.Connected))
    compose.onNodeWithTag("composer-input").performTextInput("also check /tmp")
    compose.onNodeWithTag("composer-steer").assertIsDisplayed().performClick()
    assertEquals(listOf("also check /tmp"), sent)
  }

  @Test
  fun aSubagentOpensToItsOwnTranscript() {
    val opened = mutableListOf<String>()
    compose.setContent {
      HermesTheme(dynamicColor = false) {
        ThreadScreen(
          state = ThreadUiState(SampleThreads.agents, ConnectionState.Connected),
          onSend = {}, onStop = {}, onAnswer = { _, _, _ -> }, onNewThread = {}, onDismissError = {}, onUnpair = {},
          events = ThreadEventActions(onOpenSubagent = { session, agent -> opened += "$session/${agent.id}" }),
        )
      }
    }
    scrollTo("subagent-b")
    compose.onNodeWithTag("subagent-b").performClick()
    // Only a subagent Hermes named can be opened.
    compose.onNodeWithTag("subagent-open-a").assertDoesNotExist()
    scrollTo("subagent-open-b")
    compose.onNodeWithTag("subagent-open-b").performClick()
    assertEquals(listOf("s3/b"), opened)
  }

  @Test
  fun aCommandWhileRunningStillRuns() {
    show(ThreadUiState(SampleThreads.running, ConnectionState.Connected))
    compose.onNodeWithTag("composer-input").performTextInput("/status")
    compose.onNodeWithTag("composer-send").assertIsDisplayed()
  }

  @Test
  fun typingASlashOffersCommands() {
    val commands = SlashCommands.APP + SlashCommand("status", "Session status", SlashCommand.Kind.Hermes) +
      SlashCommand("release-notes", "Draft release notes", SlashCommand.Kind.Skill)
    show(ThreadUiState(SampleThreads.finished, ConnectionState.Connected, commands = commands))
    compose.onNodeWithTag("composer-input").performTextInput("/re")
    compose.onNodeWithTag("command-release-notes").assertIsDisplayed().performClick()
    compose.onNodeWithTag("composer-input").assertTextEquals("/release-notes ")
    compose.onNodeWithTag("command-palette").assertDoesNotExist()
  }

  @Test
  fun offlineAnOpenThreadStillTakesAMessage() {
    // It goes to the outbox; a thread that never opened can't take one.
    show(ThreadUiState(SampleThreads.finished, ConnectionState.Waiting(kotlin.time.Duration.ZERO, "x")))
    // A thin bar first; the banner only once it has been out of reach a while.
    compose.onNodeWithTag("connection-progress").assertIsDisplayed()
    compose.onNodeWithTag("connection-banner").assertDoesNotExist()
    compose.mainClock.advanceTimeBy(CONNECTION_GRACE_MILLIS + 1_000)
    compose.onNodeWithTag("connection-banner").assertIsDisplayed()
    compose.onNodeWithTag("composer-input").performTextInput("hello")
    compose.onNodeWithTag("composer-send").assertIsEnabled()
  }

  @Test
  fun cannotSendBeforeTheThreadOpens() {
    show(ThreadUiState(null, ConnectionState.Waiting(kotlin.time.Duration.ZERO, "x")))
    compose.onNodeWithTag("composer-input").performTextInput("hello")
    compose.onNodeWithTag("composer-send").assertIsNotEnabled()
  }

  @Test
  fun answersQuestionWithChoice() {
    show(ThreadUiState(SampleThreads.question, ConnectionState.Connected))
    scrollTo("question-card")
    compose.onNodeWithText("Also clear the Docker image cache?").assertIsDisplayed()
    compose.onNodeWithText("Yes").performClick()
    assertEquals(listOf("q1=Yes"), answers)
  }

  @Test
  fun answersQuestionWithText() {
    show(ThreadUiState(SampleThreads.question, ConnectionState.Connected))
    scrollTo("question-card")
    compose.onNodeWithTag("question-answer").performTextInput("Only dangling images")
    compose.onNodeWithText("Answer").performClick()
    assertEquals(listOf("q1=Only dangling images"), answers)
  }

  @Test
  fun approvalShowsExactCommand() {
    show(ThreadUiState(SampleThreads.approval, ConnectionState.Connected))
    scrollTo("approval-card")
    compose.onNodeWithTag("approval-card").assertIsDisplayed()
    compose.onNodeWithText("rm -rf /var/cache/build/*").assertIsDisplayed()
  }

  @Test
  fun loadingAndEmptyStates() {
    show(ThreadUiState(null, ConnectionState.Connecting(1)))
    compose.onNodeWithTag("thread-loading").assertIsDisplayed()
  }

  @Test
  fun emptyThreadPrompt() {
    show(ThreadUiState(Transcript("s1"), ConnectionState.Connected))
    compose.onNodeWithText("What should Hermes do?").assertIsDisplayed()
    // A thread with nothing in it is already new: no button to start another.
    compose.onNodeWithTag("new-thread").assertDoesNotExist()
  }

  @Test
  fun startsANewThreadFromOneWithMessages() {
    show(ThreadUiState(SampleThreads.finished, ConnectionState.Connected))
    compose.onNodeWithTag("new-thread").performClick()
    assertTrue(newThreads == 1)
  }

  /**
   * A thread opens on the phone's saved copy, then Hermes' longer one replaces it with every row
   * keyed anew: the reader still lands on the newest message, not where the copy's last row was.
   */
  @Test
  fun hermesCopyReplacingTheSavedOneStillOpensAtTheEnd() {
    fun rows(prefix: String, n: Int) = (1..n).map {
      if (it % 2 == 1) io.github.rashkash103.hermes.data.TranscriptItem.User("$prefix-$it", "Question $it")
      else io.github.rashkash103.hermes.data.TranscriptItem.Assistant("$prefix-$it", "Answer $it", streaming = false)
    }
    var state by mutableStateOf(ThreadUiState(Transcript("s1", items = rows("cached", 30), cached = true), ConnectionState.Connected))
    compose.setContent {
      HermesTheme(dynamicColor = false) {
        ThreadScreen(state = state, onSend = {}, onStop = {}, onAnswer = { _, _, _ -> }, onNewThread = {}, onDismissError = {}, onUnpair = {})
      }
    }
    compose.onNodeWithText("Answer 30").assertIsDisplayed()
    state = ThreadUiState(Transcript("s1", items = rows("row", 80)), ConnectionState.Connected)
    compose.waitForIdle()
    compose.onNodeWithText("Answer 80").assertIsDisplayed()
  }

  /** A row that fills in after it was drawn (a picture, a card read later) keeps the end in view. */
  @Test
  fun aRowGrowingAtTheEndKeepsTheEndInView() {
    val before = (1..20).map { io.github.rashkash103.hermes.data.TranscriptItem.User("u$it", "Question $it", rowId = it.toLong()) }
    var state by mutableStateOf(ThreadUiState(Transcript("s1", items = before), ConnectionState.Connected))
    compose.setContent {
      HermesTheme(dynamicColor = false) {
        ThreadScreen(state = state, onSend = {}, onStop = {}, onAnswer = { _, _, _ -> }, onNewThread = {}, onDismissError = {}, onUnpair = {})
      }
    }
    compose.onNodeWithText("Question 20").assertIsDisplayed()
    val grown = before.dropLast(1) + before.last().copy(text = (1..60).joinToString("\n") { "line $it" })
    state = ThreadUiState(Transcript("s1", items = grown), ConnectionState.Connected)
    compose.waitForIdle()
    // The row's own Copy, under all its lines.
    compose.onAllNodesWithTag("message-copy").onLast().assertIsDisplayed()
  }
}
