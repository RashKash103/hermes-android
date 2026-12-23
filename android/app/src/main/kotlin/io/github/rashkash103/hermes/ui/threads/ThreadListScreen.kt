package io.github.rashkash103.hermes.ui.threads

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import io.github.rashkash103.hermes.R
import io.github.rashkash103.hermes.core.rpc.ConnectionState
import io.github.rashkash103.hermes.data.Folder
import io.github.rashkash103.hermes.data.Snippet
import io.github.rashkash103.hermes.data.ThinkingPhrase
import io.github.rashkash103.hermes.data.ThreadActivity
import io.github.rashkash103.hermes.data.ThreadSummary
import io.github.rashkash103.hermes.ui.components.HermesBanners
import io.github.rashkash103.hermes.ui.components.ShowOnce
import io.github.rashkash103.hermes.ui.mascot.Turtle
import io.github.rashkash103.hermes.ui.mascot.TurtleMood
import io.github.rashkash103.hermes.ui.thread.ConnectionBanner
import io.github.rashkash103.hermes.ui.thread.LocalThinkingStyle
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun ThreadListRoute(
  onOpen: (ThreadSummary, isMain: Boolean) -> Unit,
  onNewThread: (folderId: String?) -> Unit,
  onUnpair: () -> Unit,
  /** A call with Hermes, in a new thread. */
  onCall: ((folderId: String?) -> Unit)? = null,
  /** The thread open beside the list, shown as selected. */
  selectedId: String? = null,
  onOpenMemory: () -> Unit = {},
  onOpenArchived: () -> Unit = {},
  viewModel: ThreadListViewModel = hiltViewModel(),
) {
  val state by viewModel.state.collectAsStateWithLifecycle()
  // Coming back from a thread: its title or last message may have changed.
  LaunchedEffect(Unit) { viewModel.reload() }
  val lifecycle = LocalLifecycleOwner.current
  LaunchedEffect(lifecycle) { lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { viewModel.watchActivity() } }
  ThreadListScreen(
    state = state,
    now = Instant.now(),
    onQueryChange = viewModel::setQuery,
    onRefresh = viewModel::refresh,
    onLoadMore = viewModel::loadMore,
    onOpen = onOpen,
    onNewThread = { onNewThread(state.folderId) },
    onCall = onCall?.let { call -> { call(state.folderId) } },
    onDismissError = viewModel::dismissError,
    onUnpair = onUnpair,
    selectedId = selectedId,
    onOpenMemory = onOpenMemory,
    onDismissSetup = viewModel::dismissSetupError,
    onDismissChallenge = viewModel::dismissChallenge,
    updates = { io.github.rashkash103.hermes.ui.components.UpdateBannersRoute() },
    folderActions = FolderActions(
      onSelect = viewModel::selectFolder,
      onCreate = viewModel::createFolder,
      onEdit = viewModel::editFolder,
      onDelete = viewModel::deleteFolder,
      onMove = viewModel::moveThread,
      onDismissNotice = viewModel::dismissNotice,
    ),
    pinActions = PinActions(onRefresh = viewModel::refreshPin, onUnpin = viewModel::unpin, onPinTracker = viewModel::pinTracker),
    hideActions = HideActions(viewModel::hideThread, viewModel::toggleHidden),
    threadActions = ThreadActions(onRename = viewModel::renameThread, onPin = viewModel::pinThread, onMarkUnread = viewModel::markUnread),
    archiveActions = ArchiveActions(
      onArchive = viewModel::archiveThread,
      onUndo = viewModel::unarchiveThread,
      onShown = viewModel::archivedShown,
      onOpenArchived = onOpenArchived,
    ),
  )
}

/** What a long-pressed thread can do besides moving: Hermes' own rename, pin and unread mark. */
data class ThreadActions(
  val onRename: (ThreadSummary, String) -> Unit = { _, _ -> },
  val onPin: (ThreadSummary, Boolean) -> Unit = { _, _ -> },
  val onMarkUnread: (ThreadSummary, Boolean) -> Unit = { _, _ -> },
)

/** Hiding from the list: long-press a thread to hide it (or show it again), and open the Hidden section. */
data class HideActions(
  val onHide: (ThreadSummary, Boolean) -> Unit = { _, _ -> },
  val onToggleSection: () -> Unit = {},
)

/** Archiving from the list: swipe or long-press a thread, undo from the snackbar, see the archived ones. */
data class ArchiveActions(
  val onArchive: (ThreadSummary) -> Unit = {},
  val onUndo: (ThreadSummary) -> Unit = {},
  val onShown: () -> Unit = {},
  val onOpenArchived: () -> Unit = {},
)

/** What the pinned row can do: fetch a pin's newest version, and unpin it. */
data class PinActions(
  val onRefresh: (String) -> Unit = {},
  val onUnpin: (String) -> Unit = {},
  val onPinTracker: (io.github.rashkash103.hermes.data.Tracker, Boolean) -> Unit = { _, _ -> },
)

@Composable
fun ThreadListScreen(
  state: ThreadListUiState,
  now: Instant,
  onQueryChange: (String) -> Unit,
  onRefresh: () -> Unit,
  onLoadMore: () -> Unit,
  onOpen: (ThreadSummary, isMain: Boolean) -> Unit,
  onNewThread: () -> Unit,
  onDismissError: () -> Unit,
  onUnpair: () -> Unit,
  selectedId: String? = null,
  /** A call with Hermes, in a new thread; null where calls can't be made. */
  onCall: (() -> Unit)? = null,
  onOpenMemory: () -> Unit = {},
  onDismissSetup: () -> Unit = {},
  onDismissChallenge: () -> Unit = {},
  /** The update banners: a slot, so previews draw the screen without the app's update state. */
  updates: @Composable () -> Unit = {},
  folderActions: FolderActions = FolderActions(),
  pinActions: PinActions = PinActions(),
  archiveActions: ArchiveActions = ArchiveActions(),
  hideActions: HideActions = HideActions(),
  threadActions: ThreadActions = ThreadActions(),
) {
  var renaming by remember { mutableStateOf<ThreadSummary?>(null) }
  // Folder dialogs: the thread being filed, the folder being made (and for which thread) or edited.
  var moving by remember { mutableStateOf<ThreadSummary?>(null) }
  var creatingFor by remember { mutableStateOf<String?>(null) }
  var creating by remember { mutableStateOf(false) }
  var editing by remember { mutableStateOf<Folder?>(null) }
  var deleting by remember { mutableStateOf<Folder?>(null) }
  var trackerOpen by remember { mutableStateOf<String?>(null) }
  fun openThread(id: String) {
    val known = (listOfNotNull(state.main) + state.threads).firstOrNull { it.id == id }
    onOpen(known ?: ThreadSummary(id, null, "", "", null, false, null), id == state.main?.id)
  }
  (state.trackers + state.waitingTrackers).firstOrNull { it.ref == trackerOpen }?.let { t ->
    io.github.rashkash103.hermes.ui.progress.ProgressSheet(
      t,
      pinned = state.trackers.any { it.ref == t.ref },
      onPin = { pinActions.onPinTracker(t, it) },
      onClose = { trackerOpen = null },
      onOpenThread = t.sessionId?.let { id -> { trackerOpen = null; openThread(id) } },
    )
  }
  val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
  val listState = rememberLazyListState()
  val snackbar = remember { SnackbarHostState() }
  ShowOnce(state.error, onDismissError) { snackbar.showSnackbar(it, withDismissAction = true) }
  ShowOnce(state.notice, folderActions.onDismissNotice) { snackbar.showSnackbar(it) }
  ShowOnce(state.archived, archiveActions.onShown) { thread ->
    val result = snackbar.showSnackbar("Archived “${thread.label}”", actionLabel = "Undo", duration = SnackbarDuration.Long)
    if (result == SnackbarResult.ActionPerformed) archiveActions.onUndo(thread)
  }
  val nearEnd by remember {
    derivedStateOf {
      val info = listState.layoutInfo
      val last = info.visibleItemsInfo.lastOrNull()?.index ?: 0
      info.totalItemsCount > 0 && last >= info.totalItemsCount - 5
    }
  }
  LaunchedEffect(nearEnd, state.nextCursor) { if (nearEnd && state.nextCursor != null) onLoadMore() }
  // A list short enough to be at its end already reads on after every refresh: that's no news to
  // the user, so only someone who scrolled down to the end sees it loading.
  val scrolled by remember { derivedStateOf { listState.canScrollBackward } }
  val fabExpanded by remember { derivedStateOf { listState.firstVisibleItemIndex == 0 } }

  Scaffold(
    modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
    topBar = {
      LargeFlexibleTopAppBar(
        title = { Text("Threads") },
        actions = {
          IconButton(onClick = archiveActions.onOpenArchived, modifier = Modifier.testTag("threads-archived")) {
            Icon(painterResource(R.drawable.ic_archive), contentDescription = "Archived threads")
          }
        },
        scrollBehavior = scrollBehavior,
      )
    },
    floatingActionButton = {
      Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        onCall?.let { call ->
          androidx.compose.material3.SmallFloatingActionButton(
            onClick = call,
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
            modifier = Modifier.testTag("threads-call"),
          ) { Icon(painterResource(R.drawable.ic_call), contentDescription = "Call Hermes") }
        }
        ExtendedFloatingActionButton(
          onClick = onNewThread,
          expanded = fabExpanded,
          icon = { Icon(painterResource(R.drawable.ic_add), contentDescription = null) },
          text = { Text("New thread") },
          modifier = Modifier.testTag("threads-new"),
        )
      }
    },
    snackbarHost = { SnackbarHost(snackbar) },
  ) { padding ->
    Column(Modifier.fillMaxSize().padding(padding)) {
      ConnectionBanner(state.connection)
      HermesBanners(state.global, onDismissSetup, onDismissChallenge)
      updates()
      val pullState = rememberPullToRefreshState()
      PullToRefreshBox(
        isRefreshing = state.refreshing,
        onRefresh = onRefresh,
        state = pullState,
        indicator = {
          PullToRefreshDefaults.LoadingIndicator(
            state = pullState,
            isRefreshing = state.refreshing,
            modifier = Modifier.align(Alignment.TopCenter),
          )
        },
        modifier = Modifier.fillMaxSize(),
      ) {
        io.github.rashkash103.hermes.ui.components.SyncBar((state.syncing || state.loading) && state.connection == ConnectionState.Connected, Modifier.align(Alignment.TopCenter).zIndex(1f))
        LazyColumn(
          state = listState,
          contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 96.dp),
          verticalArrangement = Arrangement.spacedBy(2.dp),
          modifier = Modifier.fillMaxSize().testTag("threads-list"),
        ) {
          item(key = "search") {
            SearchField(state.query, onQueryChange, Modifier.padding(bottom = 12.dp))
          }
          // Always there, so the list below doesn't jump when the app reconnects (e.g. back from
          // Recents); a new folder needs Hermes, so that chip waits for the connection.
          item(key = "folders") {
            FolderChips(
              state.folders, state.folderId, folderActions.onSelect, onNew = { creating = true }, Modifier.padding(bottom = 16.dp),
              canCreate = state.connection == ConnectionState.Connected,
            )
          }
          val folder = state.folder
          val main = state.main.takeIf { folder == null }
          if (folder != null) {
            item(key = "folder-header") {
              FolderHeader(folder, onEdit = { editing = folder }, onDelete = { deleting = folder }, Modifier.padding(bottom = 8.dp).animateItem())
            }
          }
          // Main sits among the threads by when it was last active, in its own colour.
          val threads = state.visibleThreads.let { list -> if (main != null && !state.searching) withMain(list, main) else list }
          val waiting = state.inbox.items
          if ((waiting.isNotEmpty() || state.memoryPending > 0 || state.waitingTrackers.isNotEmpty()) && folder == null && !state.searching) {
            item(key = "inbox") {
              InboxSection(
                waiting,
                onOpen = { onOpen(it.asThread(), it.sessionId == main?.id) },
                Modifier.padding(bottom = 24.dp).animateItem(),
                memory = state.memoryPending,
                onOpenMemory = onOpenMemory,
                trackers = state.waitingTrackers,
                onOpenTracker = { t -> t.sessionId?.let(::openThread) ?: run { trackerOpen = t.ref } },
              )
            }
          }
          if (state.trackers.isNotEmpty() && folder == null && !state.searching) {
            item(key = "trackers") {
              androidx.compose.foundation.layout.Column(
                Modifier.padding(bottom = 16.dp).animateItem(),
                verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
              ) {
                state.trackers.forEach { t -> io.github.rashkash103.hermes.ui.progress.TrackerCard(t, onClick = { trackerOpen = t.ref }) }
              }
            }
          }
          if (state.pins.isNotEmpty() && folder == null && !state.searching) {
            item(key = "pins") {
              PinnedSection(
                state.pins,
                onRefresh = pinActions.onRefresh,
                onUnpin = pinActions.onUnpin,
                onOpenThread = { id ->
                  val known = (listOfNotNull(state.main) + state.threads).firstOrNull { it.id == id }
                  onOpen(known ?: ThreadSummary(id, null, "", "", null, false, null), id == state.main?.id)
                },
                modifier = Modifier.padding(bottom = 16.dp).animateItem(),
              )
            }
          }
          when {
            // The bar above says it's reading; nothing to show in the list yet.
            state.loading || (folder != null && state.folderLoading) -> {}
            threads.isEmpty() && folder != null && !state.searching -> item(key = "none") {
              EmptyNote("Nothing in this folder yet. Long-press a thread to move it here, or start one.")
            }
            threads.isEmpty() && state.searching && state.messageHits.isEmpty() -> item(key = "none") {
              EmptyNote("No threads match “${state.query.trim()}”.")
            }
            threads.isEmpty() -> item(key = "none") {
              EmptyNote("No threads yet. Start one and it shows up here.")
            }
            else -> {
              if (threads.isNotEmpty() && !state.searching && folder == null) {
                item(key = "header") {
                  Text(
                    "Recent",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 4.dp, bottom = 8.dp).semantics { heading() },
                  )
                }
              }
              itemsIndexed(threads, key = { _, t -> t.id }) { index, thread ->
                val isMain = thread.id == main?.id
                ThreadRow(
                  thread = thread,
                  now = now,
                  thinking = state.global.thinking[thread.id],
                  activity = state.activityOf(thread),
                  shape = segmentShape(index, threads.size),
                  selected = thread.id == selectedId,
                  onClick = { onOpen(thread, isMain) },
                  // Main stays where Matrix put it: no folder, no archive.
                  onMove = if (isMain) null else { { moving = thread } },
                  onArchive = if (isMain) null else { { archiveActions.onArchive(thread) } },
                  isMain = isMain,
                  modifier = Modifier.animateItem(),
                )
              }
            }
          }
          if (state.searching && state.messageHits.isNotEmpty()) {
            item(key = "hits-header") {
              Text(
                "In messages",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 4.dp, top = 16.dp, bottom = 8.dp).semantics { heading() }.animateItem(),
              )
            }
            itemsIndexed(state.messageHits, key = { i, h -> "hit-${h.sessionId}-${h.rowId ?: i}" }) { index, hit ->
              MessageHitRow(
                hit,
                shape = segmentShape(index, state.messageHits.size),
                onClick = {
                  val known = (listOfNotNull(main) + threads).firstOrNull { it.id == hit.sessionId }
                  onOpen(known ?: ThreadSummary(hit.sessionId, hit.title.ifBlank { null }, "", "", null, false, null), hit.sessionId == main?.id)
                },
                modifier = Modifier.animateItem(),
              )
            }
          }
          val hiddenThreads = state.hiddenThreads
          if (!state.loading && hiddenThreads.isNotEmpty()) {
            item(key = "hidden-header") {
              Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                  .fillMaxWidth()
                  .padding(top = 16.dp)
                  .clip(MaterialTheme.shapes.large)
                  .clickable(role = Role.Button, onClickLabel = if (state.showHidden) "Collapse" else "Expand", onClick = hideActions.onToggleSection)
                  .padding(horizontal = 4.dp, vertical = 8.dp)
                  .semantics { heading() }
                  .testTag("threads-hidden")
                  .animateItem(),
              ) {
                Text(
                  "Hidden · ${hiddenThreads.size}",
                  style = MaterialTheme.typography.titleSmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                  modifier = Modifier.weight(1f),
                )
                Icon(
                  painterResource(if (state.showHidden) R.drawable.ic_expand_less else R.drawable.ic_expand_more),
                  contentDescription = null,
                  tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
            }
            if (state.showHidden) {
              itemsIndexed(hiddenThreads, key = { _, t -> "hidden-" + t.id }) { index, thread ->
                ThreadRow(
                  thread = thread,
                  now = now,
                  thinking = state.global.thinking[thread.id],
                  activity = state.activityOf(thread),
                  shape = segmentShape(index, hiddenThreads.size),
                  selected = thread.id == selectedId,
                  onClick = { onOpen(thread, false) },
                  onMove = { moving = thread },
                  onArchive = { archiveActions.onArchive(thread) },
                  isMain = false,
                  modifier = Modifier.animateItem(),
                )
              }
            }
          }
          if (state.loadingMore && scrolled) item(key = "more") { CenteredLoading() }
        }
      }
    }
  }
  moving?.let { thread ->
    MoveToFolderSheet(
      label = thread.label,
      folders = state.folders,
      current = state.folderId,
      onPick = { id ->
        moving = null
        folderActions.onMove(thread.id, id)
      },
      onNewFolder = {
        moving = null
        creatingFor = thread.id
        creating = true
      },
      onDismiss = { moving = null },
      onArchive = {
        moving = null
        archiveActions.onArchive(thread)
      },
      hidden = thread.id in state.hidden,
      onHide = { hide ->
        moving = null
        hideActions.onHide(thread, hide)
      },
      onRename = {
        moving = null
        renaming = thread
      },
      pinned = thread.pinned,
      onPin = { pin ->
        moving = null
        threadActions.onPin(thread, pin)
      },
      unread = thread.unread,
      onMarkUnread = { unread ->
        moving = null
        threadActions.onMarkUnread(thread, unread)
      },
    )
  }
  renaming?.let { thread ->
    RenameThreadDialog(
      current = thread.title?.takeIf { it.isNotBlank() } ?: thread.label,
      onConfirm = { title ->
        renaming = null
        threadActions.onRename(thread, title)
      },
      onDismiss = { renaming = null },
    )
  }
  if (creating) {
    FolderDialog(
      folder = null,
      onConfirm = { name, color ->
        folderActions.onCreate(name, color, creatingFor)
        creating = false
        creatingFor = null
      },
      onDismiss = {
        creating = false
        creatingFor = null
      },
    )
  }
  editing?.let { f ->
    FolderDialog(f, onConfirm = { name, color -> folderActions.onEdit(f.id, name, color).also { editing = null } }, onDismiss = { editing = null })
  }
  deleting?.let { f ->
    DeleteFolderDialog(f, onConfirm = { folderActions.onDelete(f.id).also { deleting = null } }, onDismiss = { deleting = null })
  }
}

@Composable
private fun SearchField(query: String, onQueryChange: (String) -> Unit, modifier: Modifier = Modifier) {
  val focus = LocalFocusManager.current
  TextField(
    value = query,
    onValueChange = onQueryChange,
    placeholder = { Text("Search threads") },
    leadingIcon = { Icon(painterResource(R.drawable.ic_search), contentDescription = null) },
    trailingIcon = {
      AnimatedVisibility(query.isNotEmpty(), enter = fadeIn(), exit = fadeOut()) {
        IconButton(onClick = { onQueryChange("") }, modifier = Modifier.testTag("threads-search-clear")) {
          Icon(painterResource(R.drawable.ic_close), contentDescription = "Clear search")
        }
      }
    },
    singleLine = true,
    shape = RoundedCornerShape(percent = 50),
    colors = TextFieldDefaults.colors(
      focusedIndicatorColor = Color.Transparent,
      unfocusedIndicatorColor = Color.Transparent,
      focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
      unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    ),
    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
    keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
    modifier = modifier.fillMaxWidth().testTag("threads-search"),
  )
}

@Composable
private fun ThreadRow(
  thread: ThreadSummary,
  now: Instant,
  thinking: String?,
  activity: ThreadActivity,
  shape: Shape,
  onClick: () -> Unit,
  onMove: (() -> Unit)?,
  modifier: Modifier = Modifier,
  selected: Boolean = false,
  onArchive: (() -> Unit)? = null,
  /** The Matrix DM: tinted, with its own badge and name. */
  isMain: Boolean = false,
) {
  val colors = MaterialTheme.colorScheme
  val row = @Composable {
    Surface(
      shape = shape,
      color = when {
        isMain -> colors.primaryContainer
        selected -> colors.secondaryContainer
        else -> colors.surfaceContainer
      },
      contentColor = if (isMain) colors.onPrimaryContainer else colors.onSurface,
      modifier = Modifier.fillMaxWidth()
        .semantics { this.selected = selected }
        .combinedClickable(role = Role.Button, onLongClickLabel = onMove?.let { "Rename, pin, mark unread, move, hide or archive" }, onLongClick = onMove, onClick = onClick)
        .semantics {
          customActions = listOfNotNull(
            onMove?.let { m -> CustomAccessibilityAction("Move to folder") { m(); true } },
            onArchive?.let { a -> CustomAccessibilityAction("Archive") { a(); true } },
          )
        }
        .testTag(if (isMain) "threads-main" else "thread-${thread.id}"),
    ) {
      ListItem(
        colors = ListItemDefaults.colors(
          containerColor = Color.Transparent,
          headlineColor = LocalContentColor.current,
          supportingColor = LocalContentColor.current.copy(alpha = 0.8f),
          trailingIconColor = LocalContentColor.current,
        ),
        leadingContent = { ActivityBadge(activity) { if (isMain) MainBadge() else Badge(thread) } },
        headlineContent = {
          Text(
            if (isMain) "Main" else thread.label,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = when {
              isMain -> MaterialTheme.typography.titleMediumEmphasized
              thread.unread -> LocalTextStyle.current.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
              else -> LocalTextStyle.current
            },
          )
        },
        supportingContent = {
          val snippet = remember(thread, isMain) {
            Snippet.of(thread.lastReply).ifEmpty { if (thread.title.isNullOrBlank() && !isMain) "" else Snippet.of(thread.preview) }
          }
          if (activity != ThreadActivity.Idle) {
            ActivityLabel(activity, thinking)
          } else if (snippet.isNotBlank()) {
            Text(snippet, maxLines = 2, overflow = TextOverflow.Ellipsis)
          }
        },
        trailingContent = {
          Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (thread.pinned && !isMain) Icon(painterResource(R.drawable.ic_keep), contentDescription = "Pinned", Modifier.size(16.dp))
            thread.lastActive?.let { Text(relativeTime(it, now), style = MaterialTheme.typography.labelMedium) }
            if (thread.unread) UnreadDot()
          }
        },
      )
    }
  }
  if (onArchive == null) {
    Box(modifier) { row() }
    return
  }
  // Swipe toward the start to archive; the list drops the row, and the snackbar can undo it. If
  // the row is still here a moment later (archiving failed and the list put it back), it slides
  // back rather than staying swiped aside.
  val swipe = rememberSwipeToDismissBoxState()
  val scope = rememberCoroutineScope()
  SwipeToDismissBox(
    state = swipe,
    enableDismissFromStartToEnd = false,
    onDismiss = {
      if (it == SwipeToDismissBoxValue.EndToStart) {
        onArchive()
        scope.launch {
          delay(SWIPE_BACK_MS)
          swipe.reset()
        }
      }
    },
    backgroundContent = {
      Box(
        Modifier.fillMaxSize().clip(shape).background(colors.tertiaryContainer).padding(horizontal = 24.dp),
        contentAlignment = Alignment.CenterEnd,
      ) {
        Icon(painterResource(R.drawable.ic_archive), contentDescription = null, tint = colors.onTertiaryContainer)
      }
    },
    modifier = modifier.testTag("swipe-${thread.id}"),
  ) { row() }
}

/** Main's badge: the chat icon on the primary colour, so it reads apart from the initials. */
@Composable
private fun MainBadge() {
  val colors = MaterialTheme.colorScheme
  Box(Modifier.size(40.dp).background(colors.primary, MaterialShapes.Cookie9Sided.toShape()), contentAlignment = Alignment.Center) {
    Icon(painterResource(R.drawable.ic_forum), contentDescription = null, tint = colors.onPrimary, modifier = Modifier.size(22.dp))
  }
}

/** Main placed among [threads] (newest first) by when it was last active; unknown goes first. */
internal fun withMain(threads: List<ThreadSummary>, main: ThreadSummary): List<ThreadSummary> {
  val rest = threads.filterNot { it.id == main.id }
  val at = main.lastActive ?: return listOf(main) + rest
  val index = rest.indexOfFirst { (it.lastActive ?: Double.NEGATIVE_INFINITY) < at }
  return if (index < 0) rest + main else rest.take(index) + main + rest.drop(index)
}

/** A shaped initial; the shape varies by thread so the list has some rhythm. */
@Composable
private fun Badge(thread: ThreadSummary) {
  // Shapes that look even at avatar size: Pill and Gem sit on a diagonal and read as lopsided.
  val shapes = listOf(MaterialShapes.Cookie4Sided, MaterialShapes.Clover4Leaf, MaterialShapes.Sunny, MaterialShapes.Cookie6Sided, MaterialShapes.Pentagon)
  val shape = shapes[Math.floorMod(thread.id.hashCode(), shapes.size)].toShape()
  val colors = MaterialTheme.colorScheme
  Box(Modifier.size(40.dp).background(colors.secondaryContainer, shape), contentAlignment = Alignment.Center) {
    Text(
      thread.label.firstOrNull { it.isLetterOrDigit() }?.uppercase() ?: "#",
      style = MaterialTheme.typography.titleMedium,
      color = colors.onSecondaryContainer,
    )
  }
}

/** The turtle in place of a thread's [badge] while Hermes works in it (walking) or waits on the user (looking up). */
@Composable
private fun ActivityBadge(activity: ThreadActivity, badge: @Composable () -> Unit) {
  val motion = MaterialTheme.motionScheme
  AnimatedContent(
    targetState = activity,
    transitionSpec = {
      (scaleIn(motion.defaultSpatialSpec(), initialScale = 0.6f) + fadeIn(motion.defaultEffectsSpec()))
        .togetherWith(scaleOut(motion.fastSpatialSpec(), targetScale = 0.6f) + fadeOut(motion.fastEffectsSpec()))
    },
    contentAlignment = Alignment.Center,
    label = "thread badge",
  ) { a ->
    Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
      when (a) {
        ThreadActivity.Idle -> badge()
        ThreadActivity.Working -> Turtle(TurtleMood.Working, Modifier.testTag("thread-working"), size = 40.dp, contentDescription = "Working")
        ThreadActivity.Waiting -> Turtle(TurtleMood.Alert, Modifier.testTag("thread-waiting"), size = 40.dp)
      }
    }
  }
}

/** Under the title while a turn runs: Hermes' thinking words, or that it's waiting on the user. */
@Composable
private fun ActivityLabel(activity: ThreadActivity, thinking: String?, modifier: Modifier = Modifier) {
  val style = LocalThinkingStyle.current
  val label = thinking?.takeIf { style.words }?.let { ThinkingPhrase.parse(it)?.label(style.faces) }?.trimEnd('.', '…', ' ') ?: "Working"
  Text(
    if (activity == ThreadActivity.Waiting) "Waiting for you" else "$label…",
    maxLines = 1,
    overflow = TextOverflow.Ellipsis,
    style = MaterialTheme.typography.labelLarge,
    color = MaterialTheme.colorScheme.primary,
    modifier = modifier,
  )
}

@Composable
private fun CenteredLoading() {
  Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
    LoadingIndicator(Modifier.size(48.dp).testTag("threads-loading"))
  }
}

@Composable
private fun EmptyNote(text: String) {
  Column(
    Modifier.fillMaxWidth().padding(vertical = 32.dp, horizontal = 8.dp).testTag("threads-empty"),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(16.dp),
  ) {
    io.github.rashkash103.hermes.ui.mascot.Turtle(io.github.rashkash103.hermes.ui.mascot.TurtleMood.Asleep, size = 96.dp)
    Text(text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
  }
}

/** Expressive segmented list: the group is rounded at its ends, the rows between only slightly. */
internal fun segmentShape(index: Int, count: Int): Shape {
  val big = 20.dp
  val small = 4.dp
  return RoundedCornerShape(
    topStart = if (index == 0) big else small,
    topEnd = if (index == 0) big else small,
    bottomStart = if (index == count - 1) big else small,
    bottomEnd = if (index == count - 1) big else small,
  )
}

/** "now", "12m", "3h", a weekday within the week, else a short date. */
internal fun relativeTime(seconds: Double, now: Instant, zone: ZoneId = ZoneId.systemDefault()): String {
  val then = Instant.ofEpochMilli((seconds * 1000).toLong())
  val minutes = ChronoUnit.MINUTES.between(then, now)
  return when {
    minutes < 1 -> "now"
    minutes < 60 -> "${minutes}m"
    minutes < 24 * 60 -> "${minutes / 60}h"
    minutes < 7 * 24 * 60 -> DateTimeFormatter.ofPattern("EEE").withZone(zone).format(then)
    else -> DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withZone(zone).format(then)
      .replace(Regex(""",?\s*\d{4}$"""), "")
  }
}

/** Enough of a thread to open it from its inbox row. */
private fun io.github.rashkash103.hermes.data.InboxItem.asThread() =
  ThreadSummary(id = sessionId, title = threadTitle, preview = "", lastReply = "", lastActive = null, running = true, source = null)

private const val SWIPE_BACK_MS = 700L

/** Something new in a thread since it was last read, as Hermes keeps it for every client. */
@Composable
private fun UnreadDot() {
  Box(
    Modifier
      .size(10.dp)
      .background(MaterialTheme.colorScheme.primary, androidx.compose.foundation.shape.CircleShape)
      .semantics { contentDescription = "Unread" },
  )
}

/** A message that matched the search: its thread, who said it, and the excerpt with matches in bold. */
@Composable
private fun MessageHitRow(hit: io.github.rashkash103.hermes.data.MessageHit, shape: androidx.compose.ui.graphics.Shape, onClick: () -> Unit, modifier: Modifier = Modifier) {
  val colors = MaterialTheme.colorScheme
  val (text, ranges) = hit.parts
  val excerpt = androidx.compose.ui.text.buildAnnotatedString {
    append(text)
    ranges.forEach { r -> addStyle(androidx.compose.ui.text.SpanStyle(fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, color = colors.primary), r.first, r.last + 1) }
  }
  androidx.compose.material3.Surface(
    onClick = onClick,
    shape = shape,
    color = colors.surfaceContainer,
    modifier = modifier.fillMaxWidth().padding(bottom = 2.dp).testTag("thread-hit-${hit.sessionId}"),
  ) {
    androidx.compose.foundation.layout.Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
      Text(
        (hit.title.ifBlank { "Untitled thread" }) + " · " + if (hit.fromYou) "You" else "Hermes",
        style = MaterialTheme.typography.labelLarge,
        color = colors.onSurfaceVariant,
        maxLines = 1,
        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
      )
      Text(excerpt, style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
    }
  }
}
