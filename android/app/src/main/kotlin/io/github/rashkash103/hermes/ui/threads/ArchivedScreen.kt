package io.github.rashkash103.hermes.ui.threads

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.rashkash103.hermes.R
import io.github.rashkash103.hermes.core.rpc.ConnectionState
import io.github.rashkash103.hermes.core.rpc.RpcException
import io.github.rashkash103.hermes.data.Gateway
import io.github.rashkash103.hermes.data.ThreadArchive
import io.github.rashkash103.hermes.data.ThreadSummary
import io.github.rashkash103.hermes.ui.mascot.Turtle
import io.github.rashkash103.hermes.ui.mascot.TurtleMood
import java.time.Instant
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ArchivedUiState(
  /** Null until first read. */
  val threads: List<ThreadSummary>? = null,
  val more: Boolean = false,
  val refreshing: Boolean = false,
  /** Threads with an unarchive or delete on its way. */
  val busy: Set<String> = emptySet(),
  /** What just happened, or went wrong, once: shown in a snackbar. */
  val notice: String? = null,
  /** Why the list couldn't be read, shown in place of it. */
  val error: String? = null,
)

@HiltViewModel
class ArchivedViewModel @Inject constructor(
  private val archive: ThreadArchive,
  private val gateway: Gateway,
) : ViewModel() {
  private val _state = MutableStateFlow(ArchivedUiState())
  val state: StateFlow<ArchivedUiState> = _state.asStateFlow()

  init {
    viewModelScope.launch {
      gateway.state.map { it == ConnectionState.Connected }.distinctUntilChanged().filter { it }.collect { load(0) }
    }
  }

  fun refresh() {
    viewModelScope.launch {
      _state.update { it.copy(refreshing = true) }
      load(0)
      _state.update { it.copy(refreshing = false) }
    }
  }

  fun loadMore() {
    val s = _state.value
    if (!s.more || s.refreshing) return
    viewModelScope.launch { load(s.threads.orEmpty().size) }
  }

  /** Puts it back in the thread list. */
  fun unarchive(thread: ThreadSummary) = act(thread, "Back in Threads") { archive.archive(thread.id, archived = false) }

  /** Deletes it for good. */
  fun delete(thread: ThreadSummary) = act(thread, "Deleted") { archive.delete(thread.id) }

  fun noticeShown() = _state.update { it.copy(notice = null) }

  private fun act(thread: ThreadSummary, done: String, action: suspend () -> Unit) {
    _state.update { it.copy(busy = it.busy + thread.id) }
    viewModelScope.launch {
      val notice = try {
        action()
        _state.update { s -> s.copy(threads = s.threads?.filterNot { it.id == thread.id }) }
        done
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        (e as? RpcException)?.describe() ?: e.message ?: "That didn't work."
      }
      _state.update { it.copy(busy = it.busy - thread.id, notice = notice) }
    }
  }

  private suspend fun load(offset: Int) {
    try {
      val page = archive.archived(offset)
      _state.update { s ->
        val before = if (offset == 0) emptyList() else s.threads.orEmpty()
        val known = before.mapTo(HashSet()) { it.id }
        s.copy(threads = before + page.threads.filterNot { it.id in known }, more = page.more, error = null)
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      _state.update { it.copy(threads = it.threads ?: emptyList(), error = e.message ?: "Couldn't read the archived threads.") }
    }
  }
}

@Composable
fun ArchivedRoute(onBack: () -> Unit, onOpen: (ThreadSummary) -> Unit, viewModel: ArchivedViewModel = hiltViewModel()) {
  val state by viewModel.state.collectAsStateWithLifecycle()
  ArchivedScreen(
    state,
    now = Instant.now(),
    onBack = onBack,
    onRefresh = viewModel::refresh,
    onLoadMore = viewModel::loadMore,
    onOpen = onOpen,
    onUnarchive = viewModel::unarchive,
    onDelete = viewModel::delete,
    onNoticeShown = viewModel::noticeShown,
  )
}

/** Threads taken out of the list. Open one to read it, put it back, or delete it for good. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArchivedScreen(
  state: ArchivedUiState,
  now: Instant,
  onBack: () -> Unit,
  onRefresh: () -> Unit,
  onLoadMore: () -> Unit = {},
  onOpen: (ThreadSummary) -> Unit,
  onUnarchive: (ThreadSummary) -> Unit,
  onDelete: (ThreadSummary) -> Unit,
  onNoticeShown: () -> Unit = {},
) {
  val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
  val snackbar = remember { SnackbarHostState() }
  var deleting by remember { mutableStateOf<ThreadSummary?>(null) }
  LaunchedEffect(state.notice) {
    val notice = state.notice ?: return@LaunchedEffect
    // Show, then clear: clearing first changes the key and cancels this effect, snackbar and all.
    snackbar.showSnackbar(notice)
    onNoticeShown()
  }
  val threads = state.threads
  Scaffold(
    modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
    snackbarHost = { SnackbarHost(snackbar) },
    topBar = {
      LargeFlexibleTopAppBar(
        title = { Text("Archived") },
        subtitle = { Text(if (threads.isNullOrEmpty()) "Nothing archived" else if (state.more) "${threads.size}+ threads" else "${threads.size} threads") },
        navigationIcon = {
          IconButton(onClick = onBack, modifier = Modifier.testTag("archived-back")) {
            Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = "Back")
          }
        },
        scrollBehavior = scrollBehavior,
      )
    },
  ) { padding ->
    PullToRefreshBox(state.refreshing, onRefresh, Modifier.fillMaxSize().padding(padding)) {
      when {
        threads == null -> io.github.rashkash103.hermes.ui.components.SyncBar(true, tag = "archived-loading")
        threads.isEmpty() -> NothingArchived(state.error)
        else -> {
          val listState = androidx.compose.foundation.lazy.rememberLazyListState()
          val nearEnd by remember {
            derivedStateOf {
              val info = listState.layoutInfo
              (info.visibleItemsInfo.lastOrNull()?.index ?: 0) >= info.totalItemsCount - 5
            }
          }
          LaunchedEffect(nearEnd, state.more) { if (nearEnd && state.more) onLoadMore() }
          LazyColumn(
            state = listState,
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
            modifier = Modifier.fillMaxSize().testTag("archived-list"),
          ) {
            state.error?.let { e ->
              item(key = "error") { Text(e, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(bottom = 12.dp)) }
            }
            itemsIndexed(threads, key = { _, t -> t.id }) { index, thread ->
              ArchivedRow(
                thread,
                now = now,
                busy = thread.id in state.busy,
                shape = segmentShape(index, threads.size),
                onOpen = { onOpen(thread) },
                onUnarchive = { onUnarchive(thread) },
                onDelete = { deleting = thread },
                modifier = Modifier.animateItem(),
              )
            }
          }
        }
      }
    }
  }
  deleting?.let { thread ->
    AlertDialog(
      onDismissRequest = { deleting = null },
      icon = { Icon(painterResource(R.drawable.ic_delete), contentDescription = null) },
      title = { Text("Delete for good?") },
      text = { Text("“${thread.label}” and all its messages are removed from Hermes. This can't be undone.") },
      confirmButton = {
        TextButton(
          onClick = {
            deleting = null
            onDelete(thread)
          },
          modifier = Modifier.testTag("archived-delete-confirm"),
        ) { Text("Delete") }
      },
      dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
    )
  }
}

@Composable
private fun ArchivedRow(
  thread: ThreadSummary,
  now: Instant,
  busy: Boolean,
  shape: androidx.compose.ui.graphics.Shape,
  onOpen: () -> Unit,
  onUnarchive: () -> Unit,
  onDelete: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Surface(
    shape = shape,
    color = MaterialTheme.colorScheme.surfaceContainer,
    modifier = modifier.fillMaxWidth().clickable(onClick = onOpen).testTag("archived-${thread.id}"),
  ) {
    ListItem(
      colors = ListItemDefaults.colors(containerColor = Color.Transparent),
      headlineContent = { Text(thread.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
      supportingContent = {
        val when_ = thread.lastActive?.let { relativeTime(it, now) }
        val snippet = if (thread.title.isNullOrBlank()) "" else io.github.rashkash103.hermes.data.Snippet.of(thread.preview)
        val line = listOfNotNull(when_, snippet.takeIf { it.isNotBlank() }).joinToString(" · ")
        if (line.isNotEmpty()) Text(line, maxLines = 1, overflow = TextOverflow.Ellipsis)
      },
      trailingContent = {
        if (busy) {
          LoadingIndicator(Modifier.size(40.dp))
        } else {
          androidx.compose.foundation.layout.Row {
            IconButton(onClick = onUnarchive, modifier = Modifier.testTag("archived-unarchive")) {
              Icon(painterResource(R.drawable.ic_unarchive), contentDescription = "Put back in Threads")
            }
            IconButton(onClick = onDelete, modifier = Modifier.testTag("archived-delete")) {
              Icon(painterResource(R.drawable.ic_delete), contentDescription = "Delete for good")
            }
          }
        }
      },
    )
  }
}

@Composable
private fun NothingArchived(error: String?) {
  // Scrollable, so pull-to-refresh works on it.
  LazyColumn(Modifier.fillMaxSize().testTag("archived-empty"), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
    item {
      Box(
        Modifier.size(96.dp).background(MaterialTheme.colorScheme.tertiaryContainer, MaterialShapes.Cookie9Sided.toShape()),
        contentAlignment = Alignment.Center,
      ) {
        Turtle(TurtleMood.Asleep, size = 84.dp)
      }
      Spacer(Modifier.size(24.dp))
      Text(
        error ?: "Nothing archived. Swipe a thread left to archive it: it leaves the list and keeps its messages.",
        style = MaterialTheme.typography.bodyLarge,
        color = if (error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.padding(horizontal = 48.dp),
      )
    }
  }
}
