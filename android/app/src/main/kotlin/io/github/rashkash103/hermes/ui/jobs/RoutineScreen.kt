package io.github.rashkash103.hermes.ui.jobs

import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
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
import io.github.rashkash103.hermes.data.GlobalEvents
import io.github.rashkash103.hermes.data.RoutineRun
import io.github.rashkash103.hermes.data.RoutineRuns
import io.github.rashkash103.hermes.data.TranscriptItem
import io.github.rashkash103.hermes.ui.components.AssistantMessage
import java.time.Instant
import java.time.ZoneId
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class RoutineUiState(
  /** Newest first; null until first read. */
  val runs: List<RoutineRun>? = null,
  val more: Boolean = false,
  val loadingMore: Boolean = false,
  val refreshing: Boolean = false,
  val error: String? = null,
)

@HiltViewModel
class RoutineViewModel @Inject constructor(
  private val routineRuns: RoutineRuns,
  private val gateway: Gateway,
  private val global: GlobalEvents,
) : ViewModel() {
  private val _state = MutableStateFlow(RoutineUiState())
  val state: StateFlow<RoutineUiState> = _state.asStateFlow()
  private var jobId: String? = null
  private var watch: Job? = null

  fun start(id: String) {
    if (jobId == id) return
    jobId = id
    watch?.cancel()
    // Read on each (re)connection and whenever the jobs change: a run that ends stamps its job.
    watch = viewModelScope.launch {
      combine(
        gateway.state.map { it == ConnectionState.Connected }.distinctUntilChanged(),
        global.state.map { it.cronVersion }.distinctUntilChanged(),
      ) { connected, version -> connected to version }
        .filter { it.first }
        .collect { load(id) }
    }
  }

  fun refresh() {
    val id = jobId ?: return
    viewModelScope.launch {
      _state.update { it.copy(refreshing = true) }
      load(id)
      _state.update { it.copy(refreshing = false) }
    }
  }

  /** The next older page, kept below what's shown. */
  fun loadMore() {
    val id = jobId ?: return
    val s = _state.value
    if (!s.more || s.loadingMore || s.runs == null) return
    _state.update { it.copy(loadingMore = true) }
    viewModelScope.launch {
      try {
        val page = routineRuns.page(id, offset = s.runs.size)
        _state.update { st ->
          val known = st.runs.orEmpty().mapTo(HashSet()) { it.sessionId }
          st.copy(runs = st.runs.orEmpty() + page.runs.filterNot { it.sessionId in known }, more = page.more, loadingMore = false)
        }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        _state.update { it.copy(loadingMore = false, error = describe(e)) }
      }
    }
  }

  private suspend fun load(id: String) {
    try {
      val page = routineRuns.page(id)
      _state.update { st ->
        // Keep older pages already read, below the fresh first page.
        val fresh = page.runs.mapTo(HashSet()) { it.sessionId }
        val older = st.runs.orEmpty().drop(page.runs.size).filterNot { it.sessionId in fresh }
        st.copy(runs = page.runs + older, more = if (older.isEmpty()) page.more else st.more, error = null)
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      _state.update { it.copy(runs = it.runs ?: emptyList(), error = describe(e)) }
    }
  }

  private fun describe(e: Exception) = when (e) {
    is RpcException -> e.describe()
    else -> e.message ?: "Couldn't read this routine's runs."
  }
}

@Composable
fun RoutineRoute(
  jobId: String,
  name: String,
  schedule: String,
  onBack: () -> Unit,
  onOpenRun: (String) -> Unit,
  focus: String? = null,
  viewModel: RoutineViewModel = hiltViewModel(),
) {
  LaunchedEffect(jobId) { viewModel.start(jobId) }
  val state by viewModel.state.collectAsStateWithLifecycle()
  RoutineScreen(name, schedule, state, onBack, onOpenRun, onRefresh = viewModel::refresh, onLoadMore = viewModel::loadMore, focus = focus)
}

/**
 * One routine's runs as a single timeline, newest at the bottom, the way a chat reads: what each run
 * said, a quiet line for a run that had nothing to say, and a tap opens the run's own thread.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun RoutineScreen(
  name: String,
  schedule: String,
  state: RoutineUiState,
  onBack: () -> Unit,
  onOpenRun: (String) -> Unit,
  onRefresh: () -> Unit = {},
  onLoadMore: () -> Unit = {},
  now: Instant = Instant.now(),
  zone: ZoneId = ZoneId.systemDefault(),
  /** The run a notification was about: scrolled to and set apart. */
  focus: String? = null,
) {
  Scaffold(
    topBar = {
      TopAppBar(
        navigationIcon = {
          IconButton(onClick = onBack, modifier = Modifier.testTag("routine-back")) {
            Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = "Back to routines")
          }
        },
        title = {
          Column {
            Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleLarge)
            if (schedule.isNotBlank()) {
              ScheduleText(schedule, MaterialTheme.typography.labelMedium, MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
            }
          }
        },
      )
    },
  ) { padding ->
    val runs = state.runs
    // The run a notification was about, on a page of its own over the routine; closed, the routine shows.
    var panel by androidx.compose.runtime.saveable.rememberSaveable(focus) { androidx.compose.runtime.mutableStateOf(focus != null) }
    if (panel && focus != null) {
      val run = runs?.firstOrNull { it.sessionId == focus }
      // Read, and not among this routine's runs (gone, or older than a page): just the routine.
      if (runs != null && run == null && state.error == null) {
        LaunchedEffect(Unit) { panel = false }
      } else {
        RunPanel(name, run, now, zone, onClose = { panel = false }, onOpen = { onOpenRun(focus) })
      }
    }
    PullToRefreshBox(state.refreshing, onRefresh, Modifier.fillMaxSize().padding(padding)) {
      when {
        runs == null -> io.github.rashkash103.hermes.ui.components.SyncBar(true, tag = "routine-loading")
        runs.isEmpty() -> LazyColumn(Modifier.fillMaxSize().testTag("routine-empty"), verticalArrangement = Arrangement.Center) {
          item {
            Text(
              state.error ?: "No runs yet. They show up here as the routine runs.",
              style = MaterialTheme.typography.bodyLarge,
              color = if (state.error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
              textAlign = TextAlign.Center,
              modifier = Modifier.fillMaxWidth().padding(horizontal = 48.dp),
            )
          }
        }
        else -> {
          val list = rememberLazyListState()
          // Reversed: the newest run sits at the bottom, and scrolling up reads older ones.
          val nearOldest by remember {
            derivedStateOf { list.layoutInfo.visibleItemsInfo.lastOrNull()?.index?.let { it >= list.layoutInfo.totalItemsCount - 2 } == true }
          }
          LaunchedEffect(nearOldest, state.more) { if (nearOldest && state.more) onLoadMore() }
          LazyColumn(
            state = list,
            reverseLayout = true,
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.Bottom),
            modifier = Modifier.fillMaxSize().testTag("routine-runs"),
          ) {
            items(runs, key = { it.sessionId }) { run ->
              RunEntry(run, now, zone, onOpen = { onOpenRun(run.sessionId) }, modifier = Modifier.animateItem())
            }
            state.error?.let { e ->
              item(key = "error") { io.github.rashkash103.hermes.ui.components.ErrorNote(e) }
            }
            if (state.loadingMore) {
              item(key = "more") {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { LoadingIndicator(Modifier.size(40.dp)) }
              }
            }
          }
        }
      }
    }
  }
}

@Composable
private fun RunEntry(run: RoutineRun, now: Instant, zone: ZoneId, onOpen: () -> Unit, modifier: Modifier = Modifier) {
  val colors = MaterialTheme.colorScheme
  val at = run.startedAt?.let { moment(it, now, zone).replaceFirstChar(Char::uppercaseChar) }
  if (run.silent || run.reply == null) {
    // A run with nothing to say: one quiet line, still a way into its thread.
    Row(modifier.fillMaxWidth().testTag("run-quiet-${run.sessionId}"), verticalAlignment = Alignment.CenterVertically) {
      Icon(painterResource(R.drawable.ic_schedule), null, Modifier.size(16.dp), tint = colors.onSurfaceVariant)
      Spacer(Modifier.width(8.dp))
      Text(
        listOfNotNull(at, if (run.silent) "nothing new" else "no reply").joinToString(" · "),
        style = MaterialTheme.typography.labelMedium,
        color = colors.onSurfaceVariant,
        modifier = Modifier.weight(1f),
      )
      TextButton(onClick = onOpen) { Text("Open") }
    }
    return
  }
  Column(modifier.fillMaxWidth().testTag("run-${run.sessionId}"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
    at?.let {
      Text(it, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant, modifier = Modifier.padding(start = 4.dp).semantics { heading() })
    }
    Surface(onClick = onOpen, color = colors.surfaceContainer, shape = MaterialTheme.shapes.extraLarge, modifier = Modifier.fillMaxWidth()) {
      Box(Modifier.padding(16.dp)) {
        AssistantMessage(TranscriptItem.Assistant(key = run.sessionId, text = run.reply, streaming = false))
      }
    }
  }
}

/**
 * The run a notification was about, as a page of its own over its routine: the routine's name and
 * when it ran in its top bar, and its whole reply. Close, Back or See all runs shows the routine.
 */
@Composable
private fun RunPanel(name: String, run: RoutineRun?, now: Instant, zone: ZoneId, onClose: () -> Unit, onOpen: () -> Unit) {
  androidx.compose.ui.window.Dialog(
    onDismissRequest = onClose,
    properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
  ) {
    RunPanelContent(name, run, now, zone, onClose, onOpen, Modifier.testTag("run-panel"))
  }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun RunPanelContent(
  name: String,
  run: RoutineRun?,
  now: Instant,
  zone: ZoneId,
  onClose: () -> Unit,
  onOpen: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val colors = MaterialTheme.colorScheme
  Scaffold(
    modifier = modifier.fillMaxSize(),
    topBar = {
      TopAppBar(
        navigationIcon = {
          IconButton(onClick = onClose, modifier = Modifier.testTag("run-panel-close")) {
            Icon(painterResource(R.drawable.ic_close), contentDescription = "Close")
          }
        },
        title = {
          Column {
            Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleLarge)
            run?.startedAt?.let {
              Text("Ran " + moment(it, now, zone), style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
            }
          }
        },
      )
    },
    bottomBar = {
      Row(
        Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
      ) {
        androidx.compose.material3.OutlinedButton(onClick = onOpen, enabled = run != null, modifier = Modifier.testTag("run-panel-open")) {
          Text("Open the run's thread")
        }
        androidx.compose.material3.Button(onClick = onClose) { Text("See all runs") }
      }
    },
  ) { padding ->
    Column(Modifier.fillMaxSize().padding(padding).verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(16.dp)) {
      when {
        run == null -> Box(Modifier.fillMaxWidth().padding(top = 48.dp), contentAlignment = Alignment.Center) { LoadingIndicator(Modifier.size(48.dp)) }
        run.reply == null -> Text("It left no reply.", style = MaterialTheme.typography.bodyLarge, color = colors.onSurfaceVariant)
        run.silent -> Text("It had nothing new to say.", style = MaterialTheme.typography.bodyLarge, color = colors.onSurfaceVariant)
        else -> Surface(color = colors.surfaceContainer, shape = MaterialTheme.shapes.extraLarge, modifier = Modifier.fillMaxWidth()) {
          Box(Modifier.padding(16.dp)) {
            AssistantMessage(TranscriptItem.Assistant(key = run.sessionId, text = run.reply, streaming = false))
          }
        }
      }
    }
  }
}
