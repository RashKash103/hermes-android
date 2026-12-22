package io.github.rashkash103.hermes.ui.jobs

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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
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
import io.github.rashkash103.hermes.data.Gateway
import io.github.rashkash103.hermes.data.GlobalEvents
import io.github.rashkash103.hermes.data.ScheduledJob
import io.github.rashkash103.hermes.data.ScheduledJobs
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class JobsUiState(
  /** Null until first read. */
  val jobs: List<ScheduledJob>? = null,
  val refreshing: Boolean = false,
  val error: String? = null,
  /** Jobs with a pause, resume or remove on its way. */
  val busy: Set<String> = emptySet(),
  /** What just happened, once: shown in a snackbar. */
  val notice: String? = null,
  /** Routines the phone runs on arriving somewhere. */
  val arrivals: List<io.github.rashkash103.hermes.data.Arrival> = emptyList(),
  /** Main is known: arrivals send their prompt there. */
  val canSendArrivals: Boolean = false,
  /** Location is allowed all the time, so arrivals fire with the app closed. */
  val arrivalsWhenClosed: Boolean = false,
  /** Where the phone is, for a new arrival. */
  val here: Here = Here.Unknown,
)

@HiltViewModel
class JobsViewModel @Inject constructor(
  private val jobs: ScheduledJobs,
  gateway: Gateway,
  global: GlobalEvents,
  private val arrivals: io.github.rashkash103.hermes.data.ArrivalStore,
  settings: io.github.rashkash103.hermes.data.SettingsStore,
  @dagger.hilt.android.qualifiers.ApplicationContext private val context: android.content.Context,
) : ViewModel() {
  private val _state = MutableStateFlow(JobsUiState())
  val state: StateFlow<JobsUiState> = _state.asStateFlow()

  init {
    viewModelScope.launch { arrivals.items.collect { list -> _state.update { it.copy(arrivals = list) } } }
    viewModelScope.launch { settings.mainSessionId.collect { id -> _state.update { it.copy(canSendArrivals = id != null) } } }
    permissionsChanged()
    // Read on each (re)connection and whenever Hermes says the jobs changed (cron.changed).
    viewModelScope.launch {
      combine(
        gateway.state.map { it == ConnectionState.Connected }.distinctUntilChanged(),
        global.state.map { it.cronVersion }.distinctUntilChanged(),
      ) { connected, version -> connected to version }
        .filter { it.first }
        .collect { load() }
    }
  }

  fun refresh() {
    viewModelScope.launch {
      _state.update { it.copy(refreshing = true) }
      load()
      _state.update { it.copy(refreshing = false) }
    }
  }

  private suspend fun load() {
    jobs.list().fold(
      onSuccess = { list -> _state.update { it.copy(jobs = list, error = null) } },
      onFailure = { e -> _state.update { it.copy(jobs = it.jobs ?: emptyList(), error = e.message ?: "Couldn't read the scheduled jobs") } },
    )
  }

  /** Pauses or resumes [job], showing the change at once and undoing it if Hermes refuses. */
  fun setPaused(job: ScheduledJob, paused: Boolean) = act(job, { it.copy(paused = paused) }) {
    if (paused) jobs.pause(job.id) else jobs.resume(job.id)
  }

  fun remove(job: ScheduledJob) = act(job, null) { jobs.remove(job.id) }

  private fun act(job: ScheduledJob, change: ((ScheduledJob) -> ScheduledJob)?, call: suspend () -> Result<Unit>) {
    val before = _state.value.jobs
    _state.update { s ->
      s.copy(
        busy = s.busy + job.id,
        jobs = s.jobs?.mapNotNull { if (it.id == job.id) change?.invoke(it) else it },
      )
    }
    viewModelScope.launch {
      val result = call()
      _state.update { s ->
        if (result.isSuccess) {
          s.copy(busy = s.busy - job.id, notice = if (change == null) "Removed ${job.name}" else null)
        } else {
          s.copy(busy = s.busy - job.id, jobs = before, notice = result.exceptionOrNull()?.message ?: "Hermes couldn't do that")
        }
      }
      if (result.isSuccess) load()
    }
  }

  fun noticeShown() = _state.update { it.copy(notice = null) }

  /** Location permissions may have changed: set the alerts again and say whether they work closed. */
  fun permissionsChanged() {
    _state.update { it.copy(arrivalsWhenClosed = io.github.rashkash103.hermes.arrival.ArrivalAlerts.canWatchClosed(context)) }
    io.github.rashkash103.hermes.arrival.ArrivalAlerts.sync(context, arrivals.items.value)
  }

  fun locationDenied() = _state.update { it.copy(here = Here.Failed("Arrivals need the phone's location.")) }

  fun startArrival() = _state.update { it.copy(here = Here.Unknown) }

  /** Reads where the phone is now, for a new arrival's place. */
  @android.annotation.SuppressLint("MissingPermission") // asked for by the route before this
  fun locate() {
    if (!io.github.rashkash103.hermes.arrival.ArrivalAlerts.canWatch(context)) return locationDenied()
    _state.update { it.copy(here = Here.Locating) }
    viewModelScope.launch {
      val manager = context.getSystemService(android.location.LocationManager::class.java)
      val provider = listOf(android.location.LocationManager.FUSED_PROVIDER, android.location.LocationManager.GPS_PROVIDER, android.location.LocationManager.NETWORK_PROVIDER)
        .firstOrNull { manager?.isProviderEnabled(it) == true }
      // A fix from the last two minutes is where the phone is; otherwise wait for a fresh one.
      val recent = manager?.getProviders(true).orEmpty().mapNotNull { runCatching { manager?.getLastKnownLocation(it) }.getOrNull() }
        .filter { android.os.SystemClock.elapsedRealtimeNanos() - it.elapsedRealtimeNanos < 120_000_000_000L }
        .minByOrNull { if (it.hasAccuracy()) it.accuracy else Float.MAX_VALUE }
      val found = recent ?: if (manager == null || provider == null) null else kotlinx.coroutines.withTimeoutOrNull(30_000) {
        kotlinx.coroutines.suspendCancellableCoroutine<android.location.Location?> { cont ->
          val cancel = android.os.CancellationSignal()
          cont.invokeOnCancellation { cancel.cancel() }
          manager.getCurrentLocation(provider, cancel, context.mainExecutor) { cont.resumeWith(Result.success(it)) }
        }
      }
      _state.update {
        it.copy(
          here = when {
            provider == null -> Here.Failed("Location is off. Turn it on in the quick settings.")
            found == null -> Here.Failed("Couldn't tell where you are. Try again outside or by a window.")
            else -> Here.Found(found.latitude, found.longitude, found.accuracy.takeIf { found.hasAccuracy() }?.toInt())
          },
        )
      }
    }
  }

  fun addArrival(name: String, radiusM: Int, prompt: String) {
    val here = _state.value.here as? Here.Found ?: return
    viewModelScope.launch {
      arrivals.add(name, here.lat, here.lon, radiusM, prompt)
      _state.update { it.copy(here = Here.Unknown, notice = "Hermes hears from you when you get to ${name.trim()}") }
    }
  }

  fun setArrivalEnabled(a: io.github.rashkash103.hermes.data.Arrival, enabled: Boolean) {
    viewModelScope.launch { arrivals.setEnabled(a.id, enabled) }
  }

  fun removeArrival(a: io.github.rashkash103.hermes.data.Arrival) {
    viewModelScope.launch {
      arrivals.remove(a.id)
      _state.update { it.copy(notice = "Removed ${a.name}") }
    }
  }
}

@Composable
fun JobsRoute(
  onBack: (() -> Unit)?,
  onOpen: (ScheduledJob) -> Unit = {},
  onChange: (ScheduledJob) -> Unit = {},
  viewModel: JobsViewModel = hiltViewModel(),
) {
  val state by viewModel.state.collectAsStateWithLifecycle()
  androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
    viewModel.permissionsChanged()
    onPauseOrDispose {}
  }
  val askLocation = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()) { granted ->
    if (granted[android.Manifest.permission.ACCESS_FINE_LOCATION] == true) viewModel.locate() else viewModel.locationDenied()
    viewModel.permissionsChanged()
  }
  // Android takes "all the time" on its own settings page; the result comes back on resume.
  val askAlways = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) {
    viewModel.permissionsChanged()
  }
  JobsScreen(
    state,
    onBack = onBack,
    onOpen = onOpen,
    onChange = onChange,
    onRefresh = viewModel::refresh,
    onPause = viewModel::setPaused,
    onRemove = viewModel::remove,
    onNoticeShown = viewModel::noticeShown,
    arrivalActions = remember(viewModel) {
      ArrivalActions(
        onAdd = viewModel::startArrival,
        onEnabled = viewModel::setArrivalEnabled,
        onRemove = viewModel::removeArrival,
        onAllowAlways = { askAlways.launch(android.Manifest.permission.ACCESS_BACKGROUND_LOCATION) },
      )
    },
    onLocate = { askLocation.launch(arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION)) },
    onSaveArrival = viewModel::addArrival,
  )
}

/**
 * Routines: Hermes' scheduled jobs. When each runs next, how its last run went; pause or remove
 * one, ask Hermes to change it, or open its runs as one timeline.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun JobsScreen(
  state: JobsUiState,
  onBack: (() -> Unit)?,
  onRefresh: () -> Unit,
  onPause: (ScheduledJob, Boolean) -> Unit,
  onRemove: (ScheduledJob) -> Unit,
  onNoticeShown: () -> Unit = {},
  onOpen: (ScheduledJob) -> Unit = {},
  onChange: (ScheduledJob) -> Unit = {},
  now: Instant = Instant.now(),
  zone: ZoneId = ZoneId.systemDefault(),
  oneOffsOpen: Boolean = false,
  openPrompts: Set<String> = emptySet(),
  arrivalActions: ArrivalActions = ArrivalActions(),
  onLocate: () -> Unit = {},
  onSaveArrival: (String, Int, String) -> Unit = { _, _, _ -> },
) {
  var addingArrival by rememberSaveable { mutableStateOf(false) }
  if (addingArrival) {
    ArrivalSheet(
      state.here,
      onLocate = onLocate,
      onSave = { name, radius, prompt ->
        addingArrival = false
        onSaveArrival(name, radius, prompt)
      },
      onDismiss = { addingArrival = false },
    )
  }
  val arrivals = remember(arrivalActions) {
    ArrivalActions({ addingArrival = true; arrivalActions.onAdd() }, arrivalActions.onEnabled, arrivalActions.onRemove, arrivalActions.onAllowAlways)
  }
  val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
  // One-offs sit in their own section at the end, closed until asked for.
  var showOneOffs by rememberSaveable { mutableStateOf(oneOffsOpen) }
  var opened by rememberSaveable { mutableStateOf(openPrompts.toList()) }
  val snackbar = remember { SnackbarHostState() }
  LaunchedEffect(state.notice) {
    // Show, then clear: clearing first changes the key and cancels this effect, snackbar and all.
    state.notice?.let {
      snackbar.showSnackbar(it)
      onNoticeShown()
    }
  }
  var removing by rememberSaveable { mutableStateOf<String?>(null) }
  state.jobs?.firstOrNull { it.id == removing }?.let { job ->
    AlertDialog(
      onDismissRequest = { removing = null },
      title = { Text("Remove ${job.name}?") },
      text = { Text("Hermes stops running it and forgets it. Ask Hermes to schedule it again if you want it back.") },
      confirmButton = {
        TextButton(onClick = {
          removing = null
          onRemove(job)
        }, modifier = Modifier.testTag("job-remove-confirm")) { Text("Remove") }
      },
      dismissButton = { TextButton(onClick = { removing = null }) { Text("Cancel") } },
    )
  }
  val jobs = state.jobs
  Scaffold(
    modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
    snackbarHost = { SnackbarHost(snackbar) },
    topBar = {
      LargeFlexibleTopAppBar(
        title = { Text("Routines") },
        subtitle = {
          Text(
            when {
              jobs == null -> "Reading…"
              jobs.isEmpty() -> "None yet"
              else -> jobs.count { !it.paused }.let { on -> "$on running" + (jobs.size - on).takeIf { it > 0 }?.let { ", $it paused" }.orEmpty() }
            },
          )
        },
        navigationIcon = {
          onBack?.let { back ->
            IconButton(onClick = back, modifier = Modifier.testTag("jobs-back")) {
              Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = "Back")
            }
          }
        },
        scrollBehavior = scrollBehavior,
      )
    },
  ) { padding ->
    PullToRefreshBox(state.refreshing, onRefresh, Modifier.fillMaxSize().padding(padding)) {
      when {
        jobs == null -> io.github.rashkash103.hermes.ui.components.SyncBar(true, tag = "jobs-loading")
        jobs.isEmpty() && state.arrivals.isEmpty() -> NoJobs(state.error) {
          ArrivalsSection(emptyList(), state.arrivalsWhenClosed, state.canSendArrivals, arrivals, Modifier.padding(horizontal = 16.dp))
        }
        else -> LazyColumn(
          contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
          verticalArrangement = Arrangement.spacedBy(12.dp),
          modifier = Modifier.fillMaxSize().testTag("jobs-list"),
        ) {
          state.error?.let { e ->
            item(key = "error") { Text(e, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
          }
          val (oneOffs, routines) = jobs.partition { it.once }
          @Composable
          fun Card(job: ScheduledJob, modifier: Modifier) = JobCard(
            job,
            busy = job.id in state.busy,
            now = now,
            zone = zone,
            promptOpen = job.id in opened,
            onPrompt = { open -> opened = if (open) opened + job.id else opened - job.id },
            onPause = { onPause(job, it) },
            onRemove = { removing = job.id },
            onOpen = { onOpen(job) },
            onChange = { onChange(job) },
            modifier = modifier,
          )
          items(routines, key = { it.id }) { job -> Card(job, Modifier.animateItem()) }
          if (oneOffs.isNotEmpty()) {
            item(key = "one-offs") {
              OneOffsHeader(oneOffs.size, showOneOffs, { showOneOffs = !showOneOffs }, Modifier.animateItem())
            }
            if (showOneOffs) items(oneOffs, key = { it.id }) { job -> Card(job, Modifier.animateItem()) }
          }
          item(key = "arrivals") {
            ArrivalsSection(state.arrivals, state.arrivalsWhenClosed, state.canSendArrivals, arrivals, Modifier.animateItem())
          }
          item(key = "how") {
            Text(
              "To make a new routine, ask Hermes in a thread: \"every weekday at 8, brief me on…\".",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              modifier = Modifier.padding(horizontal = 4.dp),
            )
          }
        }
      }
    }
  }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun NoJobs(error: String?, extra: @Composable () -> Unit = {}) {
  // Scrollable, so pull-to-refresh works on it.
  LazyColumn(Modifier.fillMaxSize().testTag("jobs-empty"), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
    item {
      Box(
        Modifier.size(96.dp).background(MaterialTheme.colorScheme.tertiaryContainer, MaterialShapes.Cookie9Sided.toShape()),
        contentAlignment = Alignment.Center,
      ) {
        io.github.rashkash103.hermes.ui.mascot.Turtle(io.github.rashkash103.hermes.ui.mascot.TurtleMood.Asleep, size = 84.dp)
      }
      Spacer(Modifier.size(24.dp))
      Text(
        error ?: "No routines. Ask Hermes to do something on a schedule, and it shows up here.",
        style = MaterialTheme.typography.bodyLarge,
        color = if (error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.padding(horizontal = 48.dp),
      )
      Spacer(Modifier.size(32.dp))
      extra()
    }
  }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun JobCard(
  job: ScheduledJob,
  busy: Boolean,
  now: Instant,
  zone: ZoneId,
  promptOpen: Boolean,
  onPrompt: (Boolean) -> Unit,
  onPause: (Boolean) -> Unit,
  onRemove: () -> Unit,
  onOpen: () -> Unit,
  onChange: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val colors = MaterialTheme.colorScheme
  Surface(
    onClick = onOpen,
    color = colors.surfaceContainer,
    shape = MaterialTheme.shapes.extraLarge,
    modifier = modifier.fillMaxWidth().animateContentSize().testTag("job-${job.id}"),
  ) {
    Column(Modifier.padding(start = 20.dp, end = 12.dp, top = 16.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
          Text(job.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
          val tint = if (job.paused) colors.onSurfaceVariant else colors.primary
          if (job.schedule.isNotBlank()) ScheduleText(job.schedule, MaterialTheme.typography.bodyMedium, tint)
          when {
            job.state == "completed" -> "Done"
            job.paused -> "Paused"
            else -> job.nextRun?.let { "Next run ${moment(it, now, zone)}" }
          }?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant) }
        }
        if (busy) LoadingIndicator(Modifier.size(32.dp).testTag("job-busy"))
        Switch(
          checked = !job.paused,
          onCheckedChange = { on -> onPause(!on) },
          enabled = !busy && job.state != "completed",
          modifier = Modifier.testTag("job-switch-${job.id}").semantics {
            contentDescription = if (job.paused) "Resume ${job.name}" else "Pause ${job.name}"
          },
        )
      }
      if (job.prompt.isNotBlank()) {
        // Hermes' instructions are Markdown: shown as such, the first few lines, and all of it on "Show all".
        PromptMarkdown(job.prompt, promptOpen, onPrompt, Modifier.testTag("job-prompt-${job.id}"), toggleTag = "job-prompt-toggle-${job.id}")
      }
      if (job.skills.isNotEmpty()) {
        Text("With ${job.skills.joinToString()}", style = MaterialTheme.typography.labelMedium, color = colors.tertiary)
      }
      Row(verticalAlignment = Alignment.CenterVertically) {
        val last = job.lastRun?.let { moment(it, now, zone) }
        if (job.failed) {
          Icon(painterResource(R.drawable.ic_error), null, Modifier.size(16.dp), tint = colors.error)
          Spacer(Modifier.width(6.dp))
        }
        Text(
          when {
            last == null -> "Hasn't run yet"
            job.failed -> "Failed $last" + (job.lastError?.let { ": $it" }.orEmpty())
            else -> "Last ran $last"
          },
          style = MaterialTheme.typography.labelMedium,
          color = if (job.failed) colors.error else colors.onSurfaceVariant,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.weight(1f).testTag("job-last-${job.id}"),
        )
        TextButton(onClick = onChange, enabled = !busy, modifier = Modifier.testTag("job-change-${job.id}")) { Text("Change") }
        TextButton(onClick = onRemove, enabled = !busy, modifier = Modifier.testTag("job-remove-${job.id}")) { Text("Remove") }
      }
    }
  }
}

/** How tall a closed instruction is: about four lines of body text. */
private val ClosedPrompt = 96.dp

/**
 * A job's instruction as Markdown, in the card's muted colour. Closed, it's cut at [ClosedPrompt]
 * and fades out. "Show all" or "Show less" follows when there's more than that; the instruction and
 * the button are measured in one pass, so the card has its size from the first frame.
 */
@Composable
private fun PromptMarkdown(prompt: String, open: Boolean, onOpen: (Boolean) -> Unit, modifier: Modifier = Modifier, toggleTag: String = "") {
  val colors = MaterialTheme.colorScheme
  val fade = colors.surfaceContainer
  val type = MaterialTheme.typography
  // Where the last measure cut it, in px, or 0 for not cut: only the fade reads it, when drawing.
  val cut = remember { mutableStateOf(0f) }
  androidx.compose.ui.layout.Layout(
    content = {
      Box(
        Modifier.fillMaxWidth().drawWithContent {
          val at = cut.value
          // Closed, only what's above the cut draws; the rest is under "Show all".
          if (at > 0f) clipRect(bottom = at) { this@drawWithContent.drawContent() } else drawContent()
          if (at > 0f) {
            // Into the card's own colour, over the last part shown.
            val from = at - ClosedPrompt.toPx() * 0.45f
            drawRect(
              androidx.compose.ui.graphics.Brush.verticalGradient(0f to Color.Transparent, 1f to fade, startY = from, endY = at),
              topLeft = androidx.compose.ui.geometry.Offset(0f, from),
              size = androidx.compose.ui.geometry.Size(size.width, at - from),
            )
          }
        },
      ) {
        com.mikepenz.markdown.m3.Markdown(
          com.mikepenz.markdown.model.rememberMarkdownState(prompt, immediate = true),
          colors = com.mikepenz.markdown.m3.markdownColor(text = colors.onSurfaceVariant),
          typography = com.mikepenz.markdown.m3.markdownTypography(
            h1 = type.titleMedium, h2 = type.titleSmall, h3 = type.titleSmall, h4 = type.labelLarge, h5 = type.labelLarge, h6 = type.labelLarge,
            text = type.bodyMedium, paragraph = type.bodyMedium, bullet = type.bodyMedium, list = type.bodyMedium, ordered = type.bodyMedium,
          ),
          modifier = Modifier.fillMaxWidth(),
        )
      }
      TextButton(onClick = { onOpen(!open) }, contentPadding = PaddingValues(horizontal = 0.dp), modifier = Modifier.testTag(toggleTag)) {
        Text(if (open) "Show less" else "Show all")
      }
    },
    modifier = modifier.fillMaxWidth().clipToBounds(),
  ) { (text, toggle), constraints ->
    val limit = ClosedPrompt.roundToPx()
    val full = text.measure(constraints.copy(minHeight = 0, maxHeight = androidx.compose.ui.unit.Constraints.Infinity))
    val more = full.height > limit
    val shown = if (open || !more) full.height else limit
    // The button always measures (a measurable measures once a pass), and places only when there's more.
    val button = toggle.measure(constraints.copy(minWidth = 0, minHeight = 0))
    cut.value = if (!open && more) shown.toFloat() else 0f
    layout(constraints.maxWidth, shown + if (more) button.height else 0) {
      // Taller than what's shown when closed: the Layout's clip cuts the rest, the fade softens it.
      full.place(0, 0)
      if (more) button.place(0, shown)
    }
  }
}

/** The one-offs' heading: jobs that run once, closed until tapped. */
@Composable
private fun OneOffsHeader(count: Int, open: Boolean, onToggle: () -> Unit, modifier: Modifier = Modifier) {
  val colors = MaterialTheme.colorScheme
  Surface(
    onClick = onToggle,
    color = colors.surface,
    shape = MaterialTheme.shapes.large,
    modifier = modifier.fillMaxWidth().padding(top = 12.dp).testTag("jobs-one-offs").semantics {
      contentDescription = (if (open) "Hide" else "Show") + " one-offs, $count"
    },
  ) {
    Row(Modifier.padding(horizontal = 4.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
      Text("One-offs", style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
      Spacer(Modifier.width(8.dp))
      Text(
        "$count",
        style = MaterialTheme.typography.labelMedium,
        color = colors.onSecondaryContainer,
        modifier = Modifier.background(colors.secondaryContainer, MaterialTheme.shapes.small).padding(horizontal = 8.dp, vertical = 2.dp),
      )
      Spacer(Modifier.weight(1f))
      Icon(painterResource(if (open) R.drawable.ic_expand_less else R.drawable.ic_expand_more), null, tint = colors.onSurfaceVariant)
    }
  }
}

/** "today 08:00", "tomorrow 10:00", "Thu 10:00", or "Dec 28, 10:00", in the phone's zone. */
internal fun moment(at: Instant, now: Instant, zone: ZoneId): String {
  val day = at.atZone(zone).toLocalDate()
  val today = LocalDate.ofInstant(now, zone)
  val time = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withZone(zone).format(at)
  return when (day) {
    today -> "today $time"
    today.plusDays(1) -> "tomorrow $time"
    today.minusDays(1) -> "yesterday $time"
    in today.minusDays(6)..today.plusDays(6) -> DateTimeFormatter.ofPattern("EEE").withZone(zone).format(at) + " " + time
    else -> DateTimeFormatter.ofPattern("MMM d").withZone(zone).format(at) + ", " + time
  }
}
