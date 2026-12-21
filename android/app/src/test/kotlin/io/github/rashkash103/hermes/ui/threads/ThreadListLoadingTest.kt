package io.github.rashkash103.hermes.ui.threads

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToIndex
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.rashkash103.hermes.data.ThreadSummary
import io.github.rashkash103.hermes.ui.theme.HermesTheme
import java.time.Instant
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Older threads load on their own near the end of the list; only someone who scrolled there sees it. */
@RunWith(AndroidJUnit4::class)
class ThreadListLoadingTest {
  @get:Rule val compose = createComposeRule()

  private fun show(count: Int) = compose.setContent {
    HermesTheme(dynamicColor = false) {
      ThreadListScreen(
        state = ThreadListUiState(
          threads = List(count) { ThreadSummary("t$it", "Thread $it", "", "", 1.0, false, null) },
          loading = false, loadingMore = true, nextCursor = "c",
        ),
        now = Instant.EPOCH, onQueryChange = {}, onRefresh = {}, onLoadMore = {}, onOpen = { _, _ -> },
        onNewThread = {}, onDismissError = {}, onUnpair = {},
      )
    }
  }

  @Test
  fun aShortListReadsOnQuietly() {
    show(2)
    compose.onNodeWithTag("threads-loading").assertDoesNotExist()
  }

  @Test
  fun scrollingToTheEndShowsItLoading() {
    show(40)
    compose.onNode(hasScrollToIndexAction()).performScrollToIndex(38)
    compose.waitForIdle()
    compose.onNode(hasScrollToIndexAction()).performScrollToIndex(41)
    compose.onNodeWithTag("threads-loading").assertIsDisplayed()
  }
}
