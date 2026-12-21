package io.github.rashkash103.hermes.ui.artifacts

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.github.rashkash103.hermes.R
import io.github.rashkash103.hermes.data.LiveArtifacts
import io.github.rashkash103.hermes.data.LiveSpec
import java.time.Instant
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** How often an open viewer looks for a newer version, and whether a live one is due. */
private const val LIVE_POLL_MILLIS = 30_000L

/**
 * An open artifact kept current: the copy the plugin keeps, which any thread or scheduled job may
 * revise, and, for a dashboard with a script of its own, what that script draws for the filters
 * picked here. A filtered view is this viewer's alone; pins and widgets keep showing [kept].
 */
class LiveFeed(
  private val id: String,
  given: Artifact,
  private val live: LiveArtifacts,
  filters: Map<String, String>? = null,
  private val clock: () -> Long = System::currentTimeMillis,
) {
  var kept by mutableStateOf(given)
    private set
  private var filtered by mutableStateOf<Artifact?>(null)

  /** What [shown] was drawn for; null for the dashboard's defaults. */
  var filters by mutableStateOf(filters)
    private set
  private var running by mutableIntStateOf(0)

  /** Why the last refresh didn't work. What was there stays. */
  var problem by mutableStateOf<String?>(null)
    private set

  val shown get() = filtered ?: kept
  val busy get() = running > 0
  private var latest = 0
  private var ranAt: Long? = null

  /** The copy its card or pin has, if that's newer. */
  fun offer(given: Artifact) {
    if (given.source.isNotEmpty() && given.version > kept.version) kept = given.copy(live = given.live ?: kept.live)
  }

  /** Reads the kept copy, then has the script run if it's a live dashboard and it's time. */
  suspend fun tick() {
    live.byId(id)?.let { if (it != kept) kept = it }
    val every = kept.live?.every ?: return
    val last = ranAt
    if (!busy && (last == null || clock() - last >= every * 1000)) run(filters, force = false)
  }

  /** Runs the script for [values] (null: the defaults). The newest call wins when two overlap. */
  suspend fun run(values: Map<String, String>?, force: Boolean = true) {
    val spec = kept.live ?: return
    val wanted = values?.let(spec::complete)?.takeUnless(spec::isDefault)
    val call = ++latest
    ranAt = clock()
    running++
    try {
      val r = live.refresh(id, wanted, force)
      if (wanted == null) r.artifact?.let { kept = it }
      if (call != latest) return
      if (r.artifact != null) {
        filtered = r.artifact.takeIf { wanted != null }
        filters = wanted
      } else if (filtered == null) {
        filters = null // It never drew these: the kept copy is what's on screen.
      }
      problem = r.problem
      if (r.refreshing) awaitOther()
    } finally {
      running--
    }
  }

  /** Another phone's run is under way: its result will be the kept copy. */
  private suspend fun awaitOther() {
    val before = kept.live?.refreshedAt
    repeat(AWAIT_TRIES) {
      delay(AWAIT_MILLIS)
      live.byId(id)?.let { kept = it }
      if (kept.live?.refreshedAt != before) return
    }
  }

  private companion object {
    const val AWAIT_TRIES = 10
    const val AWAIT_MILLIS = 2_000L
  }
}

/** The feed of [given] while it's on screen; null for a block of a reply, which nothing revises. */
@Composable
internal fun rememberLiveFeed(given: Artifact, reread: Int): LiveFeed? {
  val live = LocalLiveArtifacts.current ?: return null
  val id = given.id ?: return null
  // Kept through a rotation or a fold.
  var saved by rememberSaveable(id) { mutableStateOf<HashMap<String, String>?>(null) }
  val feed = remember(id, live) { LiveFeed(id, given, live, saved) }
  val owner = LocalLifecycleOwner.current
  LaunchedEffect(feed, given) { feed.offer(given) }
  LaunchedEffect(feed, feed.filters) { saved = feed.filters?.let { HashMap(it) } }
  LaunchedEffect(feed, reread) {
    // Not in the background, where nobody sees what each run costs.
    owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
      while (true) {
        feed.tick()
        delay(LIVE_POLL_MILLIS)
      }
    }
  }
  return feed
}

/** The viewer's refresh button, a loading indicator while the script runs. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun RefreshAction(feed: LiveFeed) {
  val scope = rememberCoroutineScope()
  if (feed.busy) {
    Box(Modifier.size(48.dp).testTag("live-busy").semantics { contentDescription = "Refreshing" }, contentAlignment = Alignment.Center) {
      LoadingIndicator(Modifier.size(32.dp))
    }
  } else {
    IconButton(onClick = { scope.launch { feed.run(feed.filters) } }, modifier = Modifier.testTag("live-refresh")) {
      Icon(painterResource(R.drawable.ic_refresh), "Refresh")
    }
  }
}

/** A live dashboard's filters and age, above its sections. */
@Composable
internal fun LiveHeader(feed: LiveFeed) {
  val spec = feed.kept.live ?: return
  val scope = rememberCoroutineScope()
  val now by produceState(Instant.now(), feed.shown) {
    while (true) {
      value = Instant.now()
      delay(LIVE_POLL_MILLIS)
    }
  }
  LiveControls(spec, feed.filters.orEmpty(), feed.shown.live?.refreshedAt, feed.problem, now) { scope.launch { feed.run(it) } }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LiveControls(
  spec: LiveSpec,
  values: Map<String, String>,
  refreshedAt: Double?,
  problem: String?,
  now: Instant,
  onApply: (Map<String, String>) -> Unit,
) {
  var open by rememberSaveable { mutableStateOf(false) }
  val colors = MaterialTheme.colorScheme
  Column(Modifier.fillMaxWidth().testTag("live-header"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
    if (spec.filters.isNotEmpty()) {
      val shown = spec.complete(values)
      FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        spec.filters.forEach { f ->
          val value = shown[f.field.key].orEmpty()
          FilterChip(
            selected = value != f.default,
            onClick = { open = true },
            label = { Text(if (value.isEmpty()) f.field.label else "${f.field.label}: $value", maxLines = 1) },
            trailingIcon = { Icon(painterResource(R.drawable.ic_expand_more), null, Modifier.size(18.dp)) },
            modifier = Modifier.testTag("live-filter-${f.field.key}"),
          )
        }
      }
    }
    age(refreshedAt, now)?.let {
      Text(it, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant, modifier = Modifier.padding(horizontal = 4.dp))
    }
    AnimatedVisibility(problem != null) {
      Text(
        "Couldn't refresh: ${problem.orEmpty()}",
        style = MaterialTheme.typography.bodySmall,
        color = colors.error,
        modifier = Modifier.padding(horizontal = 4.dp).testTag("live-problem"),
      )
    }
  }
  if (open) FilterSheet(spec, values, onDismiss = { open = false }) { open = false; onApply(it) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FilterSheet(spec: LiveSpec, values: Map<String, String>, onDismiss: () -> Unit, onApply: (Map<String, String>) -> Unit) {
  ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
    FilterFields(spec, values, onApply)
  }
}

@Composable
internal fun FilterFields(spec: LiveSpec, values: Map<String, String>, onApply: (Map<String, String>) -> Unit) {
  val picked = remember { mutableStateMapOf<String, String>().apply { putAll(spec.complete(values)) } }
  Column(
    Modifier.verticalScroll(rememberScrollState()).imePadding().padding(start = 24.dp, end = 24.dp, bottom = 24.dp).testTag("live-filters"),
    verticalArrangement = Arrangement.spacedBy(16.dp),
  ) {
    Text("Filters", style = MaterialTheme.typography.titleLarge)
    spec.filters.forEach { f -> FieldInput(f.field, picked[f.field.key].orEmpty()) { picked[f.field.key] = it } }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
      TextButton(onClick = { onApply(emptyMap()) }, modifier = Modifier.testTag("live-reset")) { Text("Reset") }
      Button(onClick = { onApply(picked.toMap()) }, modifier = Modifier.testTag("live-apply")) { Text("Apply") }
    }
  }
}

/** "Updated 5m ago"; null when the script hasn't run yet. */
internal fun age(refreshedAt: Double?, now: Instant): String? {
  val t = io.github.rashkash103.hermes.ui.threads.relativeTime(refreshedAt ?: return null, now)
  return when {
    t == "now" -> "Updated just now"
    t.last() in "mh" && t.first().isDigit() -> "Updated $t ago"
    else -> "Updated $t"
  }
}
