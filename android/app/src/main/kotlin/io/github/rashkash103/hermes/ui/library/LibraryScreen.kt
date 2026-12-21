package io.github.rashkash103.hermes.ui.library

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import io.github.rashkash103.hermes.data.ArtifactLibrary
import io.github.rashkash103.hermes.data.ArtifactSummary
import io.github.rashkash103.hermes.data.Gateway
import io.github.rashkash103.hermes.data.PinRepository
import io.github.rashkash103.hermes.ui.artifacts.Artifact
import io.github.rashkash103.hermes.ui.artifacts.ArtifactKind
import io.github.rashkash103.hermes.ui.artifacts.ArtifactPins
import io.github.rashkash103.hermes.ui.artifacts.ArtifactViewer
import io.github.rashkash103.hermes.ui.artifacts.LocalArtifactPins
import io.github.rashkash103.hermes.ui.artifacts.iconRes
import io.github.rashkash103.hermes.ui.threads.relativeTime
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

data class LibraryUiState(
  /** Null until first read. */
  val artifacts: List<ArtifactSummary>? = null,
  /** Refs of the artifacts pinned to Threads, on any phone. */
  val pinned: Set<String> = emptySet(),
  val refreshing: Boolean = false,
  val error: String? = null,
  val notice: String? = null,
  /** Just archived, once: the snackbar offers to undo it. */
  val justArchived: ArtifactSummary? = null,
)

/** What a card's menu does. */
class LibraryActions(
  val onArchive: (ArtifactSummary) -> Unit = {},
  val onRestore: (ArtifactSummary) -> Unit = {},
  val onDelete: (ArtifactSummary) -> Unit = {},
  val onArchivedShown: () -> Unit = {},
)

@HiltViewModel
class LibraryViewModel @Inject constructor(
  private val library: ArtifactLibrary,
  private val gateway: Gateway,
  private val pins: PinRepository,
) : ViewModel() {
  private val _state = MutableStateFlow(LibraryUiState())
  val state: StateFlow<LibraryUiState> = _state.asStateFlow()

  init {
    viewModelScope.launch {
      gateway.state.map { it == ConnectionState.Connected }.distinctUntilChanged().filter { it }.collect { load() }
    }
    viewModelScope.launch { pins.pins.collect { list -> _state.update { s -> s.copy(pinned = list.map { it.pin.ref }.toSet()) } } }
  }

  fun refresh() {
    viewModelScope.launch {
      _state.update { it.copy(refreshing = true) }
      load()
      _state.update { it.copy(refreshing = false) }
    }
  }

  private suspend fun load() {
    try {
      val list = library.list()
      _state.update { it.copy(artifacts = list, error = null) }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      _state.update { it.copy(artifacts = it.artifacts ?: emptyList(), error = e.message ?: "Couldn't read the library") }
    }
  }

  /** Pins it to Threads, or unpins it wherever it was pinned from. */
  fun togglePin(artifact: Artifact) {
    viewModelScope.launch {
      val ref = PinRepository.refOf(artifact.pinId)
      val existing = pins.pins.value.firstOrNull { it.pin.ref == ref }
      // From the Library an artifact has no one thread: its pin opens it, not a thread.
      val why = if (existing != null) pins.unpin(existing.pin.key) else pins.pin("", artifact)
      why?.let { w -> _state.update { it.copy(notice = w) } }
    }
  }

  fun archive(a: ArtifactSummary) = change({ library.setArchived(a.id, true) }) { s ->
    s.copy(artifacts = s.artifacts?.map { if (it.id == a.id) it.copy(archived = true) else it }, justArchived = a)
  }

  fun restore(a: ArtifactSummary) = change({ library.setArchived(a.id, false) }) { s ->
    s.copy(artifacts = s.artifacts?.map { if (it.id == a.id) it.copy(archived = false) else it })
  }

  /** Deletes it from Hermes, and takes its pin off Threads: there's nothing left for it to show. */
  fun delete(a: ArtifactSummary) = change({
    library.delete(a.id)
    pins.pins.value.firstOrNull { it.pin.ref == a.ref }?.let { pins.unpin(it.pin.key) }
  }) { s -> s.copy(artifacts = s.artifacts?.filterNot { it.id == a.id }) }

  private fun change(call: suspend () -> Unit, then: (LibraryUiState) -> LibraryUiState) {
    viewModelScope.launch {
      try {
        call()
        _state.update(then)
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        _state.update { it.copy(notice = e.message ?: "That didn't work. Try again.") }
      }
    }
  }

  fun archivedShown() = _state.update { it.copy(justArchived = null) }

  fun noticeShown() = _state.update { it.copy(notice = null) }
}

@Composable
fun LibraryRoute(viewModel: LibraryViewModel = hiltViewModel()) {
  val state by viewModel.state.collectAsStateWithLifecycle()
  LibraryScreen(
    state,
    onRefresh = viewModel::refresh,
    onTogglePin = viewModel::togglePin,
    onNoticeShown = viewModel::noticeShown,
    actions = remember(viewModel) { LibraryActions(viewModel::archive, viewModel::restore, viewModel::delete, viewModel::archivedShown) },
  )
}

/**
 * Library: every artifact Hermes has shown, from any thread or routine, newest first. A card opens
 * it full screen at its newest version; the viewer pins it to Threads. A card's menu archives or
 * deletes it, and the top bar opens what was archived.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun LibraryScreen(
  state: LibraryUiState,
  onRefresh: () -> Unit,
  onTogglePin: (Artifact) -> Unit,
  onNoticeShown: () -> Unit = {},
  now: Instant = Instant.now(),
  actions: LibraryActions = LibraryActions(),
) {
  val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
  val snackbar = remember { SnackbarHostState() }
  io.github.rashkash103.hermes.ui.components.ShowOnce(state.notice, onNoticeShown) { snackbar.showSnackbar(it) }
  var kind by rememberSaveable { mutableStateOf<ArtifactKind?>(null) }
  io.github.rashkash103.hermes.ui.components.ShowOnce(state.justArchived, actions.onArchivedShown) { a ->
    val result = snackbar.showSnackbar("Archived “${a.title}”", actionLabel = "Undo", duration = SnackbarDuration.Long)
    if (result == SnackbarResult.ActionPerformed) actions.onRestore(a)
  }
  var showArchived by rememberSaveable { mutableStateOf(false) }
  var deleting by rememberSaveable { mutableStateOf<String?>(null) }
  var open by rememberSaveable { mutableStateOf<String?>(null) }
  val all = state.artifacts
  val anyArchived = all.orEmpty().any { it.archived }
  // The last one restored or deleted: back to the rest.
  val archivedView = showArchived && anyArchived
  BackHandler(archivedView) { showArchived = false }
  val listed = all.orEmpty().filter { it.archived == archivedView }
  val kinds = listed.map { it.kind }.distinctBy { it.label }
  val picked = kind?.takeIf { k -> kinds.any { it.label == k.label } }
  val shown = listed.filter { picked == null || it.kind.label == picked.label }
  all?.firstOrNull { it.id == deleting }?.let { a ->
    AlertDialog(
      onDismissRequest = { deleting = null },
      icon = { Icon(painterResource(R.drawable.ic_delete), contentDescription = null) },
      title = { Text("Delete for good?") },
      text = {
        Text(
          "“${a.title}” is removed from Hermes and from every phone. This can't be undone." +
            if (a.owner != null) " The ${a.owner} skill may make it again the next time it runs." else "",
        )
      },
      confirmButton = {
        TextButton(
          onClick = {
            deleting = null
            actions.onDelete(a)
          },
          modifier = Modifier.testTag("library-delete-confirm"),
        ) { Text("Delete") }
      },
      dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
    )
  }
  all?.firstOrNull { it.id == open }?.let { a ->
    val pins = remember(state.pinned) { ArtifactPins(state.pinned, onTogglePin) }
    CompositionLocalProvider(LocalArtifactPins provides pins) {
      // Empty until the viewer reads the newest version from the plugin.
      ArtifactViewer(Artifact(a.kind, "", a.title, a.version, a.id), onDismiss = { open = null })
    }
  }
  Scaffold(
    modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
    snackbarHost = { SnackbarHost(snackbar) },
    topBar = {
      LargeFlexibleTopAppBar(
        title = { Text(if (archivedView) "Archived" else "Library") },
        navigationIcon = {
          if (archivedView) {
            IconButton(onClick = { showArchived = false }) { Icon(painterResource(R.drawable.ic_arrow_back), "Back to the library") }
          }
        },
        actions = {
          if (anyArchived && !archivedView) {
            IconButton(onClick = { showArchived = true }, modifier = Modifier.testTag("library-archived")) {
              Icon(painterResource(R.drawable.ic_archive), "Archived artifacts")
            }
          }
        },
        subtitle = {
          Text(
            when {
              all == null -> "Reading…"
              all.isEmpty() -> "Nothing yet"
              else -> "${listed.size} ${if (archivedView) "archived" else if (listed.size == 1) "artifact" else "artifacts"}" +
                state.pinned.count { ref -> listed.any { it.ref == ref } }.takeIf { it > 0 }?.let { ", $it pinned" }.orEmpty()
            },
          )
        },
        scrollBehavior = scrollBehavior,
      )
    },
  ) { padding ->
    PullToRefreshBox(state.refreshing, onRefresh, Modifier.fillMaxSize().padding(padding)) {
      when {
        all == null -> io.github.rashkash103.hermes.ui.components.SyncBar(true, tag = "library-loading")
        all.isEmpty() -> EmptyLibrary(state.error)
        else -> LazyVerticalGrid(
          columns = GridCells.Adaptive(minSize = 168.dp),
          contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
          horizontalArrangement = Arrangement.spacedBy(12.dp),
          verticalArrangement = Arrangement.spacedBy(12.dp),
          modifier = Modifier.fillMaxSize().testTag("library-grid"),
        ) {
          state.error?.let { e ->
            item(key = "error", span = { GridItemSpan(maxLineSpan) }) {
              Text(e, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            }
          }
          if (kinds.size > 1) {
            item(key = "kinds", span = { GridItemSpan(maxLineSpan) }) {
              LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item { FilterChip(picked == null, { kind = null }, { Text("All") }) }
                items(kinds, key = { it.label }) { k ->
                  FilterChip(picked?.label == k.label, { kind = if (picked?.label == k.label) null else k }, { Text(k.label + "s") }, modifier = Modifier.testTag("library-kind-${k.label}"))
                }
              }
            }
          }
          if (listed.isEmpty()) {
            item(key = "all-archived", span = { GridItemSpan(maxLineSpan) }) {
              Text("Everything here is archived.", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge)
            }
          }
          items(shown, key = { it.id }) { a ->
            LibraryCard(
              a,
              pinned = a.ref in state.pinned,
              now = now,
              onClick = { open = a.id },
              onPutAway = { if (a.archived) actions.onRestore(a) else actions.onArchive(a) },
              onDelete = { deleting = a.id },
              modifier = Modifier.animateItem(),
            )
          }
        }
      }
    }
  }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun LibraryCard(
  a: ArtifactSummary,
  pinned: Boolean,
  now: Instant,
  onClick: () -> Unit,
  onPutAway: () -> Unit,
  onDelete: () -> Unit,
  modifier: Modifier = Modifier,
) {
  var menu by remember { mutableStateOf(false) }
  val colors = MaterialTheme.colorScheme
  val shape = when (a.kind) {
      ArtifactKind.Dashboard -> MaterialShapes.Cookie9Sided
      ArtifactKind.Markdown -> MaterialShapes.Square
      ArtifactKind.Mermaid -> MaterialShapes.Clover4Leaf
      ArtifactKind.VegaLite, ArtifactKind.Vega -> MaterialShapes.Sunny
      ArtifactKind.Csv -> MaterialShapes.Cookie4Sided
      else -> MaterialShapes.Cookie6Sided
    }.toShape()
  Card(
    onClick = onClick,
    colors = CardDefaults.cardColors(containerColor = colors.surfaceContainer),
    shape = MaterialTheme.shapes.large,
    modifier = modifier.fillMaxWidth().heightIn(min = 136.dp).testTag("library-card-${a.id}"),
  ) {
    Column(Modifier.padding(start = 16.dp, top = 12.dp, bottom = 16.dp)) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(40.dp).clip(shape).background(colors.tertiaryContainer), contentAlignment = Alignment.Center) {
          Icon(painterResource(a.kind.iconRes()), null, Modifier.size(20.dp), tint = colors.onTertiaryContainer)
        }
        Spacer(Modifier.weight(1f))
        if (pinned) Icon(painterResource(R.drawable.ic_keep), "Pinned", Modifier.size(18.dp), tint = colors.primary)
        Box {
          IconButton(onClick = { menu = true }, modifier = Modifier.testTag("library-menu-${a.id}")) {
            Icon(painterResource(R.drawable.ic_more_vert), "More for ${a.title}", Modifier.size(20.dp), tint = colors.onSurfaceVariant)
          }
          DropdownMenu(menu, { menu = false }) {
            DropdownMenuItem(
              text = { Text(if (a.archived) "Restore" else "Archive") },
              leadingIcon = { Icon(painterResource(if (a.archived) R.drawable.ic_unarchive else R.drawable.ic_archive), null) },
              onClick = {
                menu = false
                onPutAway()
              },
            )
            DropdownMenuItem(
              text = { Text("Delete") },
              leadingIcon = { Icon(painterResource(R.drawable.ic_delete), null) },
              onClick = {
                menu = false
                onDelete()
              },
            )
          }
        }
      }
      Spacer(Modifier.size(8.dp))
      Text(a.title, modifier = Modifier.padding(end = 16.dp), style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
      Spacer(Modifier.size(4.dp))
      Text(
        listOfNotNull(a.kind.label, a.version.takeIf { it > 1 }?.let { "v$it" }, a.updatedAt?.let { relativeTime(it.epochSecond.toDouble(), now) })
          .joinToString(" · "),
        modifier = Modifier.padding(end = 16.dp),
        style = MaterialTheme.typography.labelMedium,
        color = colors.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
    }
  }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun EmptyLibrary(error: String?) {
  // Scrollable, so pull-to-refresh works on it.
  androidx.compose.foundation.lazy.LazyColumn(
    Modifier.fillMaxSize().testTag("library-empty"),
    verticalArrangement = Arrangement.Center,
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    item {
      Box(
        Modifier.size(96.dp).background(MaterialTheme.colorScheme.tertiaryContainer, MaterialShapes.Cookie9Sided.toShape()),
        contentAlignment = Alignment.Center,
      ) {
        io.github.rashkash103.hermes.ui.mascot.Turtle(io.github.rashkash103.hermes.ui.mascot.TurtleMood.Asleep, size = 84.dp)
      }
      Spacer(Modifier.size(24.dp))
      Text(
        error ?: "Dashboards, documents and diagrams Hermes makes for you are kept here.",
        style = MaterialTheme.typography.bodyLarge,
        color = if (error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.padding(horizontal = 48.dp),
      )
    }
  }
}
