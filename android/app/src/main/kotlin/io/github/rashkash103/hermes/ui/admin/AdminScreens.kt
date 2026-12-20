package io.github.rashkash103.hermes.ui.admin

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.rashkash103.hermes.R
import io.github.rashkash103.hermes.data.AdminEdits
import io.github.rashkash103.hermes.data.AdminRepository
import io.github.rashkash103.hermes.data.EditOutcome
import io.github.rashkash103.hermes.data.HermesUsage
import io.github.rashkash103.hermes.data.InstalledPlugin
import io.github.rashkash103.hermes.data.LearnedDetail
import io.github.rashkash103.hermes.data.Learning
import io.github.rashkash103.hermes.data.McpServer
import io.github.rashkash103.hermes.data.MemoryStatus
import io.github.rashkash103.hermes.data.Soul
import io.github.rashkash103.hermes.ui.artifacts.DashboardView
import javax.inject.Inject
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Something read from Hermes: on its way, there, or not (with why). */
sealed interface Loadable<out T> {
  data object Loading : Loadable<Nothing>
  data class Ready<T>(val value: T) : Loadable<T>
  data class Failed(val message: String) : Loadable<Nothing>
}

/** What the Memory & learning screen shows. */
data class LearningState(val learning: Learning, val status: MemoryStatus?)

/** What the Plugins & MCP screen shows. */
data class ExtensionsState(val plugins: List<InstalledPlugin>, val servers: List<McpServer>)

@HiltViewModel
class AdminViewModel @Inject constructor(private val repo: AdminRepository, private val edits: AdminEdits) : ViewModel() {
  /** One line for the snackbar after an edit: what happened, or why nothing did. */
  private val _notice = MutableSharedFlow<String>(extraBufferCapacity = 4)
  val notice: SharedFlow<String> = _notice.asSharedFlow()
  private val _busy = MutableStateFlow(false)
  val busy: StateFlow<Boolean> = _busy.asStateFlow()

  /** Runs an edit, says how it went, and on success (or a stale one) [reload]s. True when it was made. */
  private suspend fun edit(done: String, reload: () -> Unit, block: suspend () -> EditOutcome): Boolean {
    _busy.value = true
    val outcome = try {
      block()
    } finally {
      _busy.value = false
    }
    when (outcome) {
      EditOutcome.Done -> _notice.tryEmit(done)
      EditOutcome.Cancelled -> Unit
      is EditOutcome.Stale -> _notice.tryEmit("It changed elsewhere, so nothing was saved. Here's the latest.")
      is EditOutcome.Failed -> _notice.tryEmit(outcome.message)
    }
    if (outcome == EditOutcome.Done || outcome is EditOutcome.Stale) reload()
    return outcome == EditOutcome.Done
  }

  /** Saves [text] as the soul; [onSaved] runs once it's saved. */
  fun saveSoul(base: Soul, text: String, onSaved: () -> Unit) {
    viewModelScope.launch {
      if (edit("Saved. New threads use it.", ::loadSoul) { edits.saveSoul(text, base.sha256) }) onSaved()
    }
  }

  fun editMemory(detail: LearnedDetail, content: String) {
    viewModelScope.launch {
      if (edit("Hermes remembers it this way now.", ::loadLearning) { edits.editMemory(detail.id, content) }) closeDetail()
    }
  }

  fun forgetMemory(detail: LearnedDetail) {
    viewModelScope.launch {
      if (edit("Hermes forgot it.", ::loadLearning) { edits.forgetMemory(detail.id, detail.content) }) closeDetail()
    }
  }

  fun pauseCurator(paused: Boolean) {
    viewModelScope.launch {
      edit(if (paused) "The curator is paused." else "The curator is back on.", ::loadLearning) { edits.pauseCurator(paused) }
    }
  }

  private val _usage = MutableStateFlow<Loadable<HermesUsage>>(Loadable.Loading)
  val usage: StateFlow<Loadable<HermesUsage>> = _usage.asStateFlow()
  private val _learning = MutableStateFlow<Loadable<LearningState>>(Loadable.Loading)
  val learning: StateFlow<Loadable<LearningState>> = _learning.asStateFlow()
  private val _soul = MutableStateFlow<Loadable<Soul>>(Loadable.Loading)
  val soul: StateFlow<Loadable<Soul>> = _soul.asStateFlow()
  private val _extensions = MutableStateFlow<Loadable<ExtensionsState>>(Loadable.Loading)
  val extensions: StateFlow<Loadable<ExtensionsState>> = _extensions.asStateFlow()
  private val _detail = MutableStateFlow<Loadable<LearnedDetail>?>(null)
  val detail: StateFlow<Loadable<LearnedDetail>?> = _detail.asStateFlow()

  private fun <T> load(into: MutableStateFlow<Loadable<T>>, block: suspend () -> T) {
    viewModelScope.launch {
      if (into.value !is Loadable.Ready) into.value = Loadable.Loading
      into.value = try {
        Loadable.Ready(block())
      } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
      } catch (e: Exception) {
        Loadable.Failed(e.message ?: "Couldn't reach Hermes")
      }
    }
  }

  fun loadUsage(days: Int) = load(_usage) { repo.usage(days) }

  fun loadLearning() = load(_learning) { LearningState(repo.learning(), runCatching { repo.memoryStatus() }.getOrNull()) }

  fun loadSoul() = load(_soul) { repo.soul() }

  fun loadExtensions() = load(_extensions) { ExtensionsState(repo.plugins(), repo.mcpServers()) }

  fun open(node: Learning.Node) {
    _detail.value = Loadable.Loading
    viewModelScope.launch {
      _detail.value = try {
        repo.detail(node.id)?.let { Loadable.Ready(it) } ?: Loadable.Failed("Hermes no longer has this.")
      } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
      } catch (e: Exception) {
        Loadable.Failed(e.message ?: "Couldn't reach Hermes")
      }
    }
  }

  fun closeDetail() {
    _detail.value = null
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AdminScaffold(
  title: String,
  subtitle: String?,
  tag: String,
  onBack: () -> Unit,
  refreshing: Boolean,
  onRefresh: () -> Unit,
  snackbar: SnackbarHostState? = null,
  actions: @Composable RowScope.() -> Unit = {},
  content: @Composable () -> Unit,
) {
  val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
  Scaffold(
    modifier = Modifier.nestedScroll(scroll.nestedScrollConnection).testTag(tag),
    snackbarHost = { snackbar?.let { SnackbarHost(it) } },
    topBar = {
      LargeFlexibleTopAppBar(
        title = { Text(title) },
        subtitle = subtitle?.let { { Text(it) } },
        navigationIcon = {
          IconButton(onClick = onBack, modifier = Modifier.testTag("$tag-back")) { Icon(painterResource(R.drawable.ic_arrow_back), "Back") }
        },
        actions = actions,
        scrollBehavior = scroll,
      )
    },
  ) { padding ->
    PullToRefreshBox(refreshing, onRefresh, Modifier.fillMaxSize().padding(padding)) { content() }
  }
}

@Composable
private fun <T> Loaded(state: Loadable<T>, onRetry: () -> Unit, content: @Composable (T) -> Unit) {
  when (state) {
    is Loadable.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { LoadingIndicator(Modifier.testTag("admin-loading")) }
    is Loadable.Failed -> Column(
      Modifier.fillMaxSize().padding(32.dp),
      verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
      horizontalAlignment = Alignment.CenterHorizontally,
    ) {
      Icon(painterResource(R.drawable.ic_cloud_off), null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
      Text(state.message, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
      OutlinedButton(onClick = onRetry) { Text("Try again") }
    }
    is Loadable.Ready -> content(state.value)
  }
}

// ---------- Usage ----------

private val ranges = listOf(7 to "7 days", 30 to "30 days", 90 to "90 days")

@Composable
fun UsageRoute(onBack: () -> Unit, viewModel: AdminViewModel = hiltViewModel()) {
  var days by remember { mutableStateOf(30) }
  LaunchedEffect(days) { viewModel.loadUsage(days) }
  val state by viewModel.usage.collectAsStateWithLifecycle()
  UsageScreen(state, days, { days = it }, onBack, onRefresh = { viewModel.loadUsage(days) })
}

@Composable
fun UsageScreen(state: Loadable<HermesUsage>, days: Int, onDays: (Int) -> Unit, onBack: () -> Unit, onRefresh: () -> Unit = {}, today: java.time.LocalDate = java.time.LocalDate.now()) {
  AdminScaffold("Usage", "What Hermes spent, and on what", "usage", onBack, false, onRefresh) {
    Column {
      Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
      ) {
        ranges.forEachIndexed { i, (n, label) ->
          ToggleButton(
            checked = days == n,
            onCheckedChange = { onDays(n) },
            shapes = when (i) {
              0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
              ranges.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
              else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
            },
            modifier = Modifier.weight(1f).testTag("usage-days-$n"),
          ) { Text(label) }
        }
      }
      Loaded(state, onRefresh) { usage ->
        val dashboard = remember(usage, today) { usage.toDashboard(today) }
        DashboardView(dashboard, today = today)
      }
    }
  }
}

// ---------- Memory & learning ----------

@Composable
fun LearningRoute(onBack: () -> Unit, onReview: () -> Unit, viewModel: AdminViewModel = hiltViewModel()) {
  LaunchedEffect(Unit) { viewModel.loadLearning() }
  val state by viewModel.learning.collectAsStateWithLifecycle()
  val detail by viewModel.detail.collectAsStateWithLifecycle()
  val busy by viewModel.busy.collectAsStateWithLifecycle()
  val snackbar = remember { SnackbarHostState() }
  LaunchedEffect(Unit) { viewModel.notice.collect { snackbar.showSnackbar(it) } }
  LearningScreen(state, onBack, viewModel::loadLearning, viewModel::open, onReview, snackbar = snackbar, busy = busy, onPauseCurator = viewModel::pauseCurator)
  detail?.let { d -> DetailSheet(d, busy, viewModel::closeDetail, viewModel::editMemory, viewModel::forgetMemory) }
}

@Composable
fun LearningScreen(
  state: Loadable<LearningState>,
  onBack: () -> Unit,
  onRefresh: () -> Unit,
  onOpen: (Learning.Node) -> Unit,
  onReview: () -> Unit,
  snackbar: SnackbarHostState? = null,
  busy: Boolean = false,
  onPauseCurator: (Boolean) -> Unit = {},
) {
  val subtitle = (state as? Loadable.Ready)?.value?.learning?.let { l ->
    val skills = l.nodes.count { !it.memory }
    val memories = l.nodes.size - skills
    "${plural(skills, "skill")} · ${plural(memories, "memory", "memories")}"
  }
  AdminScaffold("Memory & learning", subtitle, "learning", onBack, false, onRefresh, snackbar) {
    Loaded(state, onRefresh) { s ->
      LazyColumn(contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
          Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainer) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
              Text("Constellation", style = MaterialTheme.typography.titleMedium)
              if (s.learning.nodes.isEmpty()) {
                Text("Nothing learned yet. Skills Hermes makes or uses, and what it remembers, show here.", color = MaterialTheme.colorScheme.onSurfaceVariant)
              } else {
                Constellation(s.learning, onOpen)
              }
            }
          }
        }
        s.status?.let { st -> item { StoredMemory(st, onReview) } }
        s.status?.curator?.let { c -> item { CuratorCard(c, busy, onPauseCurator) } }
        nodeList("Skills", s.learning.nodes.filter { !it.memory }.sortedByDescending { it.uses }, onOpen)
        nodeList("Memories", s.learning.nodes.filter { it.memory }, onOpen)
      }
    }
  }
}

private fun LazyListScope.nodeList(title: String, nodes: List<Learning.Node>, onOpen: (Learning.Node) -> Unit) {
  if (nodes.isEmpty()) return
  item { Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 4.dp, top = 8.dp)) }
  items(nodes, key = { it.id }) { n ->
    val i = nodes.indexOf(n)
    SegmentedListItem(
      onClick = { onOpen(n) },
      shapes = ListItemDefaults.segmentedShapes(index = i, count = nodes.size),
      leadingContent = { Icon(painterResource(if (n.memory) R.drawable.ic_lightbulb else R.drawable.ic_bolt), null) },
      supportingContent = {
        val bits = if (n.memory) listOfNotNull(if (n.source == "user") "About you" else "Agent memory")
        else listOfNotNull(n.category.takeIf { it.isNotBlank() }?.replaceFirstChar { it.uppercase() }, plural(n.uses, "use"), "Pinned".takeIf { n.pinned })
        Text(bits.joinToString(" · "))
      },
      modifier = Modifier.testTag("learning-node-${n.id}"),
    ) { Text(n.label, maxLines = 2, overflow = TextOverflow.Ellipsis) }
  }
}

/**
 * Skills and memories as stars: skills on an outer ring by category, memories on an inner one,
 * lines where Hermes links them. A tap opens the nearest star; the lists below say the same for
 * anyone not using the picture.
 */
@Composable
private fun Constellation(learning: Learning, onOpen: (Learning.Node) -> Unit) {
  val nodes = remember(learning) { learning.nodes.take(MAX_STARS) }
  val positions = remember(nodes) { layout(nodes) }
  val index = remember(nodes) { nodes.withIndex().associate { (i, n) -> n.id to i } }
  val colors = MaterialTheme.colorScheme
  val measurer = androidx.compose.ui.text.rememberTextMeasurer()
  val labelStyle = MaterialTheme.typography.labelSmall.copy(color = colors.onSurfaceVariant, textAlign = TextAlign.Center)
  Canvas(
    Modifier.fillMaxWidth().aspectRatio(1f)
      .semantics { contentDescription = "${nodes.size} things Hermes learned, linked. They're listed below." }
      .pointerInput(nodes) {
        detectTapGestures { tap ->
          val near = positions.withIndex().minByOrNull { (_, p) -> hypot(p.x * size.width - tap.x, p.y * size.height - tap.y) }
          if (near != null && hypot(near.value.x * size.width - tap.x, near.value.y * size.height - tap.y) < 32.dp.toPx()) onOpen(nodes[near.index])
        }
      }
      .testTag("learning-constellation"),
  ) {
    learning.edges.forEach { (a, b) ->
      val i = index[a] ?: return@forEach
      val j = index[b] ?: return@forEach
      drawLine(colors.outlineVariant, Offset(positions[i].x * size.width, positions[i].y * size.height), Offset(positions[j].x * size.width, positions[j].y * size.height), strokeWidth = 1.5.dp.toPx())
    }
    nodes.forEachIndexed { i, n ->
      val c = Offset(positions[i].x * size.width, positions[i].y * size.height)
      val r = (if (n.memory) 5.dp else (6 + sqrt(n.uses.toFloat()).coerceAtMost(6f)).dp).toPx()
      val tint: Color = if (n.memory) colors.tertiary else colors.primary
      drawCircle(tint.copy(alpha = 0.18f), r * 2.2f, c)
      drawCircle(tint, r, c)
      // Names under the stars while there's room for them; a crowded sky leaves them to the lists.
      if (nodes.size <= MAX_LABELLED) {
        val width = 92.dp.toPx().toInt()
        val text = measurer.measure(
          n.label, labelStyle, overflow = TextOverflow.Ellipsis, maxLines = 2,
          constraints = androidx.compose.ui.unit.Constraints(maxWidth = width),
        )
        val x = (c.x - text.size.width / 2f).coerceIn(0f, size.width - text.size.width)
        val y = (c.y + r * 2.2f + 2.dp.toPx()).coerceAtMost(size.height - text.size.height)
        drawText(text, topLeft = Offset(x, y))
      }
    }
  }
}

private const val MAX_STARS = 120
private const val MAX_LABELLED = 30

private data class Point(val x: Float, val y: Float)

/** Where each star goes, as fractions of the square: deterministic, so the sky stays put between loads. */
private fun layout(nodes: List<Learning.Node>): List<Point> {
  val skills = nodes.withIndex().filter { !it.value.memory }.sortedWith(compareBy({ it.value.category }, { it.value.id }))
  val memories = nodes.withIndex().filter { it.value.memory }
  val out = MutableList(nodes.size) { Point(0.5f, 0.5f) }
  fun ring(items: List<IndexedValue<Learning.Node>>, radius: Float, turn: Float) {
    items.forEachIndexed { k, (i, _) ->
      val a = 2 * PI * k / items.size.coerceAtLeast(1) + turn
      // Every other star a little in or out, so a full ring doesn't read as a circle.
      val r = radius + if (k % 2 == 0) 0.03f else -0.03f
      out[i] = Point((0.5 + r * cos(a)).toFloat(), (0.5 + r * sin(a)).toFloat())
    }
  }
  ring(skills, if (memories.isEmpty()) 0.34f else 0.37f, -PI.toFloat() / 2)
  ring(memories, if (skills.isEmpty()) 0.36f else 0.20f, -PI.toFloat() / 2 + PI.toFloat() / memories.size.coerceAtLeast(1))
  return spread(out, nodes.size <= MAX_LABELLED)
}

/**
 * Moves stars apart until no two of their boxes (the star with its label under it, while labels
 * show) overlap, each step along the axis that overlaps least; the same input always settles the
 * same way.
 */
private fun spread(start: List<Point>, labelled: Boolean): List<Point> {
  val p = start.map { floatArrayOf(it.x, it.y) }
  // Half the box's width, and how far it reaches above and below the star, as fractions of the sky.
  val half = if (labelled) 0.13f else 0.03f
  val up = 0.035f
  val down = if (labelled) 0.13f else 0.035f
  repeat(200) {
    var moved = false
    for (i in p.indices) for (j in i + 1 until p.size) {
      val ox = 2 * half - kotlin.math.abs(p[j][0] - p[i][0])
      // j below i: i's label against j's top; j above: the other way round.
      val below = p[j][1] >= p[i][1]
      val oy = (up + down) - kotlin.math.abs(p[j][1] - p[i][1])
      if (ox <= 0f || oy <= 0f) continue
      moved = true
      if (ox < oy) {
        val d = ox / 2 + 0.002f
        val sign = if (p[j][0] >= p[i][0]) 1f else -1f
        p[i][0] -= sign * d; p[j][0] += sign * d
      } else {
        val d = oy / 2 + 0.002f
        val sign = if (below) 1f else -1f
        p[i][1] -= sign * d; p[j][1] += sign * d
      }
    }
    p.forEach { it[0] = it[0].coerceIn(half, 1 - half); it[1] = it[1].coerceIn(up + 0.02f, 1 - down) }
    if (!moved) return p.map { Point(it[0], it[1]) }
  }
  return p.map { Point(it[0], it[1]) }
}

@Composable
private fun StoredMemory(s: MemoryStatus, onReview: () -> Unit) {
  Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainer) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Text("Stored memory", style = MaterialTheme.typography.titleMedium)
      KeyValue("Agent memory", bytes(s.memoryBytes))
      KeyValue("About you", bytes(s.userBytes))
      if (s.provider.isNotBlank()) KeyValue("Memory provider", s.provider)
      OutlinedButton(onClick = onReview, modifier = Modifier.testTag("learning-review")) { Text("Review what Hermes asked to remember") }
    }
  }
}

@Composable
private fun CuratorCard(c: MemoryStatus.Curator, busy: Boolean, onPause: (Boolean) -> Unit) {
  Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainer) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Text("Skill curator", style = MaterialTheme.typography.titleMedium)
      KeyValue("State", when {
        !c.enabled -> "Off"
        c.paused -> "Paused"
        else -> "On"
      })
      c.intervalHours?.let { KeyValue("Runs every", if (it % 24 == 0) plural(it / 24, "day") else plural(it, "hour")) }
      KeyValue("Last run", c.lastRunAt?.let(::lastRun) ?: "Never")
      Text("Hermes reviews and tidies the skills it learned, in the background.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
      if (c.enabled) {
        OutlinedButton(onClick = { onPause(!c.paused) }, enabled = !busy, modifier = Modifier.testTag("curator-pause")) {
          Icon(painterResource(if (c.paused) R.drawable.ic_play_arrow else R.drawable.ic_pause), null, Modifier.size(ButtonDefaults.IconSize))
          Spacer(Modifier.width(ButtonDefaults.IconSpacing))
          Text(if (c.paused) "Resume" else "Pause")
        }
      }
    }
  }
}

@Composable
private fun KeyValue(key: String, value: String) {
  Row(Modifier.fillMaxWidth()) {
    Text(key, Modifier.weight(1f))
    Text(value, color = MaterialTheme.colorScheme.onSurfaceVariant)
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DetailSheet(
  state: Loadable<LearnedDetail>,
  busy: Boolean,
  onDismiss: () -> Unit,
  onEdit: (LearnedDetail, String) -> Unit,
  onForget: (LearnedDetail) -> Unit,
) {
  ModalBottomSheet(onDismissRequest = onDismiss, modifier = Modifier.testTag("learning-detail")) {
    Column(Modifier.padding(start = 24.dp, end = 24.dp, bottom = 32.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
      when (state) {
        is Loadable.Loading -> LoadingIndicator(Modifier.align(Alignment.CenterHorizontally))
        is Loadable.Failed -> Text(state.message)
        is Loadable.Ready -> LearnedText(state.value, busy, onEdit, onForget)
      }
    }
  }
}

@Composable
private fun LearnedText(d: LearnedDetail, busy: Boolean, onEdit: (LearnedDetail, String) -> Unit, onForget: (LearnedDetail) -> Unit) {
  var draft by rememberSaveable(d.id) { mutableStateOf<String?>(null) }
  Text(if (d.memory) "Memory" else "Skill", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
  val editing = draft
  if (editing != null) {
    OutlinedTextField(
      value = editing,
      onValueChange = { draft = it },
      enabled = !busy,
      modifier = Modifier.fillMaxWidth().testTag("memory-edit-text"),
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      Button(onClick = { onEdit(d, editing.trim()) }, enabled = !busy && editing.isNotBlank() && editing.trim() != d.content.trim(), modifier = Modifier.testTag("memory-save")) { Text("Save") }
      TextButton(onClick = { draft = null }, enabled = !busy) { Text("Cancel") }
    }
    return
  }
  Text(
    d.content.ifBlank { "Empty." },
    style = if (d.memory) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
  )
  if (d.memory) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      OutlinedButton(onClick = { draft = d.content }, enabled = !busy, modifier = Modifier.testTag("memory-edit")) {
        Icon(painterResource(R.drawable.ic_edit), null, Modifier.size(ButtonDefaults.IconSize))
        Spacer(Modifier.width(ButtonDefaults.IconSpacing))
        Text("Edit")
      }
      OutlinedButton(onClick = { onForget(d) }, enabled = !busy, modifier = Modifier.testTag("memory-forget")) {
        Icon(painterResource(R.drawable.ic_delete), null, Modifier.size(ButtonDefaults.IconSize))
        Spacer(Modifier.width(ButtonDefaults.IconSpacing))
        Text("Forget")
      }
    }
  } else {
    Text("Skills come from your Hermes config, so change them there.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
  }
}

// ---------- Soul ----------

@Composable
fun SoulRoute(onBack: () -> Unit, viewModel: AdminViewModel = hiltViewModel()) {
  LaunchedEffect(Unit) { viewModel.loadSoul() }
  val state by viewModel.soul.collectAsStateWithLifecycle()
  val busy by viewModel.busy.collectAsStateWithLifecycle()
  val snackbar = remember { SnackbarHostState() }
  LaunchedEffect(Unit) { viewModel.notice.collect { snackbar.showSnackbar(it) } }
  SoulScreen(state, onBack, viewModel::loadSoul, snackbar, busy, viewModel::saveSoul)
}

@Composable
fun SoulScreen(
  state: Loadable<Soul>,
  onBack: () -> Unit,
  onRefresh: () -> Unit = {},
  snackbar: SnackbarHostState? = null,
  busy: Boolean = false,
  onSave: (Soul, String, () -> Unit) -> Unit = { _, _, _ -> },
  startEditing: Boolean = false,
) {
  val soul = (state as? Loadable.Ready)?.value
  var draft by rememberSaveable { mutableStateOf(if (startEditing) soul?.text else null) }
  val editing = draft
  BackHandler(enabled = editing != null && !busy) { draft = null }
  AdminScaffold(
    "Soul",
    "Hermes' personality and standing instructions",
    "soul",
    onBack,
    false,
    onRefresh,
    snackbar,
    actions = {
      if (editing != null && soul != null) {
        TextButton(onClick = { draft = null }, enabled = !busy) { Text("Cancel") }
        Button(
          onClick = { onSave(soul, editing) { draft = null } },
          enabled = !busy && editing != soul.text,
          modifier = Modifier.padding(end = 8.dp).testTag("soul-save"),
        ) { Text("Save") }
      } else if (soul?.editable == true) {
        FilledTonalButton(onClick = { draft = soul.text }, modifier = Modifier.padding(end = 8.dp).testTag("soul-edit")) {
          Icon(painterResource(R.drawable.ic_edit), null, Modifier.size(ButtonDefaults.IconSize))
          Spacer(Modifier.width(ButtonDefaults.IconSpacing))
          Text("Edit")
        }
      }
    },
  ) {
    Loaded(state, onRefresh) { s ->
      Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        if (editing != null) {
          OutlinedTextField(
            value = editing,
            onValueChange = { draft = it },
            enabled = !busy,
            supportingText = { Text("Saving asks for biometrics. New threads use the new soul.") },
            modifier = Modifier.fillMaxWidth().testTag("soul-edit-text"),
          )
        } else {
          Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
            Text(
              s.text.ifBlank { "Hermes has no soul file, so it uses its built-in personality." },
              style = MaterialTheme.typography.bodyLarge,
              color = if (s.text.isBlank()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
              modifier = Modifier.padding(20.dp).testTag("soul-text"),
            )
          }
          if (s.truncated) {
            Text(
              "This soul is too long to show whole here, so it can't be edited from the phone.",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              modifier = Modifier.padding(16.dp),
            )
          }
        }
      }
    }
  }
}

// ---------- Plugins & MCP ----------

@Composable
fun ExtensionsRoute(onBack: () -> Unit, viewModel: AdminViewModel = hiltViewModel()) {
  LaunchedEffect(Unit) { viewModel.loadExtensions() }
  val state by viewModel.extensions.collectAsStateWithLifecycle()
  ExtensionsScreen(state, onBack, viewModel::loadExtensions)
}

@Composable
fun ExtensionsScreen(state: Loadable<ExtensionsState>, onBack: () -> Unit, onRefresh: () -> Unit = {}) {
  val subtitle = (state as? Loadable.Ready)?.value?.let { s -> "${s.plugins.count { it.enabled }} of ${s.plugins.size} plugins on · ${plural(s.servers.size, "MCP server")}" }
  AdminScaffold("Plugins & MCP", subtitle, "extensions", onBack, false, onRefresh) {
    Loaded(state, onRefresh) { s ->
      LazyColumn(contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        item { Header("MCP servers") }
        if (s.servers.isEmpty()) {
          item { Text("No MCP servers.", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(4.dp)) }
        }
        items(s.servers, key = { "mcp-" + it.name }) { m ->
          SegmentedListItem(
            shapes = ListItemDefaults.segmentedShapes(index = s.servers.indexOf(m), count = s.servers.size),
            leadingContent = { Icon(painterResource(R.drawable.ic_cable), null) },
            supportingContent = {
              Text(listOfNotNull(m.transport.uppercase(), m.tools?.let { plural(it, "tool") }, m.target).joinToString(" · "), maxLines = 1, overflow = TextOverflow.Ellipsis)
            },
            trailingContent = { StatusText(mcpStatus(m), m.enabled && !m.needsAuth && m.status != "error") },
            modifier = Modifier.testTag("mcp-${m.name}"),
          ) { Text(m.name) }
        }
        item { Header("Plugins") }
        items(s.plugins, key = { "plugin-" + it.name }) { p ->
          SegmentedListItem(
            shapes = ListItemDefaults.segmentedShapes(index = s.plugins.indexOf(p), count = s.plugins.size),
            supportingContent = {
              Column {
                Text(p.description, maxLines = 3, overflow = TextOverflow.Ellipsis)
                Text(listOfNotNull(p.version, p.source.takeIf { it.isNotBlank() }).joinToString(" · "), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
              }
            },
            trailingContent = { StatusText(if (p.enabled) "On" else p.status.replace('_', ' ').replaceFirstChar { it.uppercase() }.ifBlank { "Off" }, p.enabled) },
            modifier = Modifier.testTag("plugin-${p.name}"),
          ) { Text(p.name) }
        }
      }
    }
  }
}

private fun mcpStatus(m: McpServer) = when {
  !m.enabled -> "Off"
  m.needsAuth -> "Sign-in needed"
  m.status.isNullOrBlank() -> "On"
  else -> m.status.replace('_', ' ').replaceFirstChar { it.uppercase() }
}

@Composable
private fun Header(text: String) {
  Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 4.dp, top = 12.dp, bottom = 6.dp))
}

@Composable
private fun StatusText(text: String, good: Boolean) {
  Text(text, style = MaterialTheme.typography.labelLarge, color = if (good) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
}

// ---------- words ----------

internal fun plural(n: Int, one: String, many: String = one + "s") = "$n " + if (n == 1) one else many

internal fun bytes(n: Long): String = when {
  n >= 1024 * 1024 -> String.format(java.util.Locale.US, "%.1f MB", n / 1048576.0)
  n >= 1024 -> String.format(java.util.Locale.US, "%.0f KB", n / 1024.0)
  n == 0L -> "Empty"
  else -> "$n bytes"
}

/** "2026-12-17T18:56:00" → "Dec 17, 6:56 PM", in this phone's zone when the time carries none. */
internal fun lastRun(iso: String): String = runCatching {
  val t = runCatching { java.time.OffsetDateTime.parse(iso).atZoneSameInstant(java.time.ZoneId.systemDefault()).toLocalDateTime() }
    .getOrElse { java.time.LocalDateTime.parse(iso) }
  t.format(java.time.format.DateTimeFormatter.ofPattern("MMM d, h:mm a", java.util.Locale.getDefault()))
}.getOrDefault(iso)
