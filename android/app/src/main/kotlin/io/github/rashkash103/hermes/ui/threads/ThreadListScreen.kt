package io.github.rashkash103.hermes.ui.threads

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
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
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.rashkash103.hermes.R
import io.github.rashkash103.hermes.ui.components.HermesBanners
import io.github.rashkash103.hermes.data.ThinkingPhrase
import io.github.rashkash103.hermes.data.ThreadSummary
import io.github.rashkash103.hermes.ui.thread.LocalThinkingStyle
import io.github.rashkash103.hermes.ui.thread.ConnectionBanner
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.temporal.ChronoUnit

@Composable
fun ThreadListRoute(
  onOpen: (ThreadSummary, isMain: Boolean) -> Unit,
  onNewThread: () -> Unit,
  onUnpair: () -> Unit,
  onSettings: () -> Unit = {},
  viewModel: ThreadListViewModel = hiltViewModel(),
) {
  val state by viewModel.state.collectAsStateWithLifecycle()
  // Coming back from a thread: its title or last message may have changed.
  LaunchedEffect(Unit) { if (!state.loading) viewModel.refresh() }
  ThreadListScreen(
    state = state,
    now = Instant.now(),
    onQueryChange = viewModel::setQuery,
    onRefresh = viewModel::refresh,
    onLoadMore = viewModel::loadMore,
    onOpen = onOpen,
    onNewThread = onNewThread,
    onDismissError = viewModel::dismissError,
    onUnpair = onUnpair,
    onSettings = onSettings,
    onDismissSetup = viewModel::dismissSetupError,
    onDismissChallenge = viewModel::dismissChallenge,
  )
}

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
  onSettings: () -> Unit = {},
  onDismissSetup: () -> Unit = {},
  onDismissChallenge: () -> Unit = {},
) {
  val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
  val listState = rememberLazyListState()
  val snackbar = remember { SnackbarHostState() }
  LaunchedEffect(state.error) {
    val error = state.error ?: return@LaunchedEffect
    snackbar.showSnackbar(error, withDismissAction = true)
    onDismissError()
  }
  val nearEnd by remember {
    derivedStateOf {
      val info = listState.layoutInfo
      val last = info.visibleItemsInfo.lastOrNull()?.index ?: 0
      info.totalItemsCount > 0 && last >= info.totalItemsCount - 5
    }
  }
  LaunchedEffect(nearEnd, state.nextCursor) { if (nearEnd && state.nextCursor != null) onLoadMore() }
  val fabExpanded by remember { derivedStateOf { listState.firstVisibleItemIndex == 0 } }

  Scaffold(
    modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
    topBar = {
      LargeFlexibleTopAppBar(
        title = { Text("Threads") },
        actions = { OverflowMenu(onSettings, onUnpair) },
        scrollBehavior = scrollBehavior,
      )
    },
    floatingActionButton = {
      ExtendedFloatingActionButton(
        onClick = onNewThread,
        expanded = fabExpanded,
        icon = { Icon(painterResource(R.drawable.ic_add), contentDescription = null) },
        text = { Text("New thread") },
        modifier = Modifier.testTag("threads-new"),
      )
    },
    snackbarHost = { SnackbarHost(snackbar) },
  ) { padding ->
    Column(Modifier.fillMaxSize().padding(padding)) {
      ConnectionBanner(state.connection)
      HermesBanners(state.global, onDismissSetup, onDismissChallenge)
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
        LazyColumn(
          state = listState,
          contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 96.dp),
          verticalArrangement = Arrangement.spacedBy(2.dp),
          modifier = Modifier.fillMaxSize().testTag("threads-list"),
        ) {
          item(key = "search") {
            SearchField(state.query, onQueryChange, Modifier.padding(bottom = 16.dp))
          }
          val main = state.main
          if (main != null && !state.searching) {
            item(key = "main") {
              MainCard(main, now, state.global.thinking[main.id], onClick = { onOpen(main, true) }, modifier = Modifier.padding(bottom = 16.dp).animateItem())
            }
          }
          when {
            state.loading -> item(key = "loading") { CenteredLoading() }
            state.threads.isEmpty() && state.searching -> item(key = "none") {
              EmptyNote("No threads match “${state.query.trim()}”.")
            }
            state.threads.isEmpty() && main == null -> item(key = "none") {
              EmptyNote("No threads yet. Start one and it shows up here.")
            }
            else -> {
              if (state.threads.isNotEmpty() && !state.searching) {
                item(key = "header") {
                  Text(
                    "Recent",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 4.dp, bottom = 8.dp).semantics { heading() },
                  )
                }
              }
              itemsIndexed(state.threads, key = { _, t -> t.id }) { index, thread ->
                ThreadRow(
                  thread = thread,
                  now = now,
                  thinking = state.global.thinking[thread.id],
                  shape = segmentShape(index, state.threads.size),
                  onClick = { onOpen(thread, false) },
                  modifier = Modifier.animateItem(),
                )
              }
            }
          }
          if (state.loadingMore) item(key = "more") { CenteredLoading() }
        }
      }
    }
  }
}

@Composable
private fun OverflowMenu(onSettings: () -> Unit, onUnpair: () -> Unit) {
  var open by remember { mutableStateOf(false) }
  Box {
    IconButton(onClick = { open = true }) {
      Icon(painterResource(R.drawable.ic_more_vert), contentDescription = "More options")
    }
    DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
      DropdownMenuItem(text = { Text("Settings") }, modifier = Modifier.testTag("menu-settings"), onClick = {
        open = false
        onSettings()
      })
      DropdownMenuItem(text = { Text("Unpair this phone") }, onClick = {
        open = false
        onUnpair()
      })
    }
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

/** The Matrix DM, pinned above the other threads. */
@Composable
private fun MainCard(main: ThreadSummary, now: Instant, thinking: String?, onClick: () -> Unit, modifier: Modifier = Modifier) {
  val colors = MaterialTheme.colorScheme
  Surface(
    color = colors.primaryContainer,
    contentColor = colors.onPrimaryContainer,
    shape = MaterialTheme.shapes.extraLarge,
    modifier = modifier
      .fillMaxWidth()
      .clickable(role = Role.Button, onClickLabel = "Open Main", onClick = onClick)
      .testTag("threads-main"),
  ) {
    Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
      Box(
        Modifier.size(56.dp).background(colors.primary, MaterialShapes.Cookie9Sided.toShape()),
        contentAlignment = Alignment.Center,
      ) {
        Icon(painterResource(R.drawable.ic_forum), contentDescription = null, tint = colors.onPrimary, modifier = Modifier.size(28.dp))
      }
      Spacer(Modifier.size(16.dp))
      Column(Modifier.weight(1f)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
          Text("Main", style = MaterialTheme.typography.titleLargeEmphasized, modifier = Modifier.weight(1f))
          main.lastActive?.let { Text(relativeTime(it, now), style = MaterialTheme.typography.labelMedium) }
        }
        Text(
          "Your Matrix chat with Hermes",
          style = MaterialTheme.typography.labelLarge,
          color = colors.onPrimaryContainer.copy(alpha = 0.8f),
        )
        val snippet = main.lastReply.ifBlank { main.preview }
        if (snippet.isNotBlank()) {
          Spacer(Modifier.height(8.dp))
          Text(snippet, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (main.running) WorkingLabel(thinking, Modifier.padding(top = 8.dp))
      }
    }
  }
}

@Composable
private fun ThreadRow(thread: ThreadSummary, now: Instant, thinking: String?, shape: Shape, onClick: () -> Unit, modifier: Modifier = Modifier) {
  val colors = MaterialTheme.colorScheme
  Surface(
    shape = shape,
    color = colors.surfaceContainer,
    modifier = modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).testTag("thread-${thread.id}"),
  ) {
    ListItem(
      colors = ListItemDefaults.colors(containerColor = Color.Transparent),
      leadingContent = { Badge(thread) },
      headlineContent = { Text(thread.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
      supportingContent = {
        val snippet = thread.lastReply.ifBlank { if (thread.title.isNullOrBlank()) "" else thread.preview }
        if (thread.running) {
          WorkingLabel(thinking)
        } else if (snippet.isNotBlank()) {
          Text(snippet, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
      },
      trailingContent = { thread.lastActive?.let { Text(relativeTime(it, now), style = MaterialTheme.typography.labelMedium) } },
    )
  }
}

/** A shaped initial; the shape varies by thread so the list has some rhythm. */
@Composable
private fun Badge(thread: ThreadSummary) {
  val shapes = listOf(MaterialShapes.Cookie4Sided, MaterialShapes.Clover4Leaf, MaterialShapes.Sunny, MaterialShapes.Pill, MaterialShapes.Gem)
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

@Composable
private fun WorkingLabel(thinking: String?, modifier: Modifier = Modifier) {
  val style = LocalThinkingStyle.current
  val label = thinking?.takeIf { style.words }?.let { ThinkingPhrase.parse(it)?.label(style.faces) }?.trimEnd('.', '…', ' ') ?: "Working"
  Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
    LoadingIndicator(Modifier.size(20.dp))
    Text("$label…", maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
  }
}

@Composable
private fun CenteredLoading() {
  Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
    LoadingIndicator(Modifier.size(48.dp).testTag("threads-loading"))
  }
}

@Composable
private fun EmptyNote(text: String) {
  Text(
    text,
    style = MaterialTheme.typography.bodyLarge,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier = Modifier.fillMaxWidth().padding(vertical = 32.dp, horizontal = 8.dp).testTag("threads-empty"),
  )
}

/** Expressive segmented list: the group is rounded at its ends, the rows between only slightly. */
private fun segmentShape(index: Int, count: Int): Shape {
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
