package io.github.rashkash103.hermes.ui.memory

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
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
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.rashkash103.hermes.R
import io.github.rashkash103.hermes.core.bridge.MemoryOp
import io.github.rashkash103.hermes.core.bridge.MemoryWrite
import io.github.rashkash103.hermes.data.MemoryOutcome
import io.github.rashkash103.hermes.data.MemoryProblem
import io.github.rashkash103.hermes.data.MemoryReview
import io.github.rashkash103.hermes.data.MemoryReviewState
import io.github.rashkash103.hermes.ui.threads.relativeTime
import java.time.Instant
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class MemoryUiState(
  val review: MemoryReviewState = MemoryReviewState(),
  val refreshing: Boolean = false,
  /** Reading in the background, e.g. on opening the screen: a thin bar, not the pull indicator. */
  val syncing: Boolean = false,
  /** What just happened, once: shown in a snackbar. */
  val notice: String? = null,
)

@HiltViewModel
class MemoryViewModel @Inject constructor(private val review: MemoryReview) : ViewModel() {
  private val notice = MutableStateFlow<String?>(null)
  private val refreshing = MutableStateFlow(false)
  private val syncing = MutableStateFlow(false)
  private val _state = MutableStateFlow(MemoryUiState())
  val state: StateFlow<MemoryUiState> = _state.asStateFlow()

  init {
    viewModelScope.launch {
      kotlinx.coroutines.flow.combine(review.state, refreshing, syncing, notice) { r, f, y, n -> MemoryUiState(r, f, y, n) }
        .collect { _state.value = it }
    }
    viewModelScope.launch {
      syncing.value = true
      review.refresh()
      syncing.value = false
    }
  }

  fun refresh() {
    viewModelScope.launch {
      refreshing.value = true
      review.refresh()
      refreshing.value = false
    }
  }

  fun remember(write: MemoryWrite) = viewModelScope.launch { say(review.remember(write)) }

  fun discard(write: MemoryWrite) = viewModelScope.launch { say(review.discard(write)) }

  fun noticeShown() {
    notice.value = null
  }

  private fun say(outcome: MemoryOutcome) {
    notice.value = when (outcome) {
      is MemoryOutcome.Remembered -> outcome.report.ifBlank { "Hermes will remember that" }
      MemoryOutcome.Discarded -> "Discarded"
      MemoryOutcome.Gone -> "It was already approved or discarded"
      MemoryOutcome.Cancelled -> null
      is MemoryOutcome.Failed -> outcome.message
    }
  }
}

@Composable
fun MemoryRoute(onBack: () -> Unit, viewModel: MemoryViewModel = hiltViewModel()) {
  val state by viewModel.state.collectAsStateWithLifecycle()
  MemoryScreen(
    state,
    onBack = onBack,
    onRefresh = viewModel::refresh,
    onRemember = { viewModel.remember(it) },
    onDiscard = { viewModel.discard(it) },
    onNoticeShown = viewModel::noticeShown,
  )
}

/** The memory writes Hermes staged: what each would add, change or forget, to keep or discard. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MemoryScreen(
  state: MemoryUiState,
  onBack: () -> Unit,
  onRefresh: () -> Unit,
  onRemember: (MemoryWrite) -> Unit,
  onDiscard: (MemoryWrite) -> Unit,
  onNoticeShown: () -> Unit = {},
  now: Instant = Instant.now(),
) {
  val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
  val snackbar = remember { SnackbarHostState() }
  LaunchedEffect(state.notice) {
    // Show, then clear: clearing first changes the key and cancels this effect, snackbar and all.
    state.notice?.let {
      snackbar.showSnackbar(it)
      onNoticeShown()
    }
  }
  val writes = state.review.writes
  Scaffold(
    modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
    snackbarHost = { SnackbarHost(snackbar) },
    topBar = {
      LargeFlexibleTopAppBar(
        title = { Text("Memory") },
        subtitle = { Text(if (writes.isEmpty()) "Nothing to review" else "${writes.size} to review") },
        navigationIcon = {
          IconButton(onClick = onBack, modifier = Modifier.testTag("memory-back")) {
            Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = "Back")
          }
        },
        scrollBehavior = scrollBehavior,
      )
    },
  ) { padding ->
    PullToRefreshBox(state.refreshing, onRefresh, Modifier.fillMaxSize().padding(padding)) {
      io.github.rashkash103.hermes.ui.components.SyncBar(state.syncing && state.review.loaded, Modifier.align(Alignment.TopCenter))
      when {
        !state.review.loaded -> io.github.rashkash103.hermes.ui.components.SyncBar(true, tag = "memory-loading")
        writes.isEmpty() -> NothingToReview(state.review.error)
        else -> LazyColumn(
          contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
          verticalArrangement = Arrangement.spacedBy(12.dp),
          modifier = Modifier.fillMaxSize(),
        ) {
          state.review.error?.let { e ->
            item(key = "error") { Text(e, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
          }
          items(writes, key = { it.id }) { w ->
            WriteCard(
              w,
              busy = w.id in state.review.busy,
              problem = state.review.problems[w.id],
              now = now,
              onRemember = { onRemember(w) },
              onDiscard = { onDiscard(w) },
              Modifier.animateItem(),
            )
          }
        }
      }
    }
  }
}

@Composable
private fun NothingToReview(error: String?) {
  // Scrollable, so pull-to-refresh works on it.
  LazyColumn(Modifier.fillMaxSize().testTag("memory-empty"), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
    item {
      Box(
        Modifier.size(96.dp).background(MaterialTheme.colorScheme.tertiaryContainer, MaterialShapes.Cookie9Sided.toShape()),
        contentAlignment = Alignment.Center,
      ) {
        io.github.rashkash103.hermes.ui.mascot.Turtle(io.github.rashkash103.hermes.ui.mascot.TurtleMood.Asleep, size = 84.dp)
      }
      Spacer(Modifier.size(24.dp))
      Text(
        error ?: "Nothing to review. When Hermes wants to remember something, it asks here first.",
        style = MaterialTheme.typography.bodyLarge,
        color = if (error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.padding(horizontal = 48.dp),
      )
    }
  }
}

internal fun targetLabel(target: String) = if (target == "user") "About you" else "Hermes' notes"

@Composable
private fun WriteCard(
  write: MemoryWrite,
  busy: Boolean,
  problem: MemoryProblem?,
  now: Instant,
  onRemember: () -> Unit,
  onDiscard: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Surface(
    color = MaterialTheme.colorScheme.surfaceContainer,
    shape = MaterialTheme.shapes.extraLarge,
    modifier = modifier.fillMaxWidth().animateContentSize().testTag("memory-${write.id}"),
  ) {
    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
          targetLabel(write.target),
          style = MaterialTheme.typography.labelLarge,
          color = MaterialTheme.colorScheme.tertiary,
          modifier = Modifier.weight(1f),
        )
        val origin = if (write.origin == "background_review") "Background review · " else ""
        Text(
          origin + relativeTime(write.createdAt, now),
          style = MaterialTheme.typography.labelMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
      write.ops.forEach { OpView(it) }
      if (write.ops.isEmpty()) Text(write.summary, style = MaterialTheme.typography.bodyLarge)
      problem?.let { ProblemNote(it) }
      val stale = problem?.stale == true
      Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
        if (busy) {
          LoadingIndicator(Modifier.size(40.dp).testTag("memory-busy"))
          Spacer(Modifier.width(8.dp))
        }
        if (stale) {
          // Approving again can't work: Discard is the way out, so it's the main action.
          Button(onClick = onDiscard, enabled = !busy, shapes = ButtonDefaults.shapes(), modifier = Modifier.testTag("memory-discard")) {
            Text("Discard")
          }
        } else {
          OutlinedButton(onClick = onDiscard, enabled = !busy, shapes = ButtonDefaults.shapes(), modifier = Modifier.testTag("memory-discard")) {
            Text("Discard")
          }
          Spacer(Modifier.width(8.dp))
          Button(onClick = onRemember, enabled = !busy, shapes = ButtonDefaults.shapes(), modifier = Modifier.testTag("memory-remember")) {
            Icon(painterResource(R.drawable.ic_fingerprint), null, Modifier.size(ButtonDefaults.IconSize))
            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
            Text(if (problem != null) "Try again" else "Remember")
          }
        }
      }
    }
  }
}

/** Why Hermes didn't apply the write: in plain words when it's out of date, else Hermes' own. */
@Composable
private fun ProblemNote(problem: MemoryProblem) {
  Surface(
    color = MaterialTheme.colorScheme.errorContainer,
    contentColor = MaterialTheme.colorScheme.onErrorContainer,
    shape = MaterialTheme.shapes.large,
    modifier = Modifier.fillMaxWidth().testTag("memory-problem"),
  ) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
      Text(
        if (problem.stale) "Out of date" else "Hermes didn't apply this",
        style = MaterialTheme.typography.titleSmall,
      )
      Text(
        if (problem.stale) {
          "Memory changed after Hermes asked, so this can't be applied as shown. Discard it: " +
            "if Hermes still wants to remember it, it will ask again."
        } else {
          problem.reason
        },
        style = MaterialTheme.typography.bodyMedium,
      )
    }
  }
}

/** One change: new text, or the entry it replaces or forgets struck through above it. */
@Composable
private fun OpView(op: MemoryOp) {
  val old = op.entry ?: op.oldText
  Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
    when (op.action) {
      "add" -> {
        Label("Add")
        Text(op.content.orEmpty(), style = MaterialTheme.typography.bodyLarge)
      }
      "remove" -> {
        Label("Forget")
        Text(old.orEmpty(), style = MaterialTheme.typography.bodyLarge, textDecoration = TextDecoration.LineThrough)
      }
      else -> {
        Label(if (op.action == "patch") "Edit" else "Replace")
        old?.let {
          Text(
            it,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textDecoration = TextDecoration.LineThrough,
          )
        }
        Text(op.content.orEmpty(), style = MaterialTheme.typography.bodyLarge)
      }
    }
  }
}

@Composable
private fun Label(text: String) {
  Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
