package io.github.rashkash103.hermes.ui.thread

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.rashkash103.hermes.R
import io.github.rashkash103.hermes.core.rpc.ConnectionState
import io.github.rashkash103.hermes.data.ModelChoice
import io.github.rashkash103.hermes.data.Transcript
import io.github.rashkash103.hermes.data.TranscriptItem
import io.github.rashkash103.hermes.ui.components.TranscriptActions
import io.github.rashkash103.hermes.ui.components.TranscriptRow

@Composable
fun ThreadRoute(
  sessionId: String?,
  isMain: Boolean,
  onBack: () -> Unit,
  onUnpair: () -> Unit,
  viewModel: ThreadViewModel = hiltViewModel(),
) {
  LaunchedEffect(Unit) { viewModel.start(sessionId, isMain) }
  val state by viewModel.state.collectAsStateWithLifecycle()
  ThreadScreen(
    state = state,
    onSend = viewModel::send,
    onStop = viewModel::stop,
    onAnswer = viewModel::answer,
    onNewThread = viewModel::newThread,
    onDismissError = viewModel::dismissError,
    onUnpair = onUnpair,
    onBack = onBack,
    models = ModelActions(
      onPick = viewModel::pickModel,
      onEffort = viewModel::setEffort,
      onConfirm = viewModel::confirmModel,
      onCancelConfirm = viewModel::cancelModelConfirm,
      onDismissNotice = viewModel::dismissNotice,
    ),
    events = ThreadEventActions(
      onConnection = viewModel::respondConnection,
      onSwitchModel = viewModel::switchTo,
      onDismissNotification = viewModel::dismissNotification,
      onRevealed = viewModel::revealed,
    ),
  )
}

/** What the cards and status strip can ask for. */
data class ThreadEventActions(
  val onConnection: (opId: String, skip: List<String>, finish: Boolean) -> Unit = { _, _, _ -> },
  val onSwitchModel: (model: String, provider: String?) -> Unit = { _, _ -> },
  val onDismissNotification: (String) -> Unit = {},
  val onRevealed: () -> Unit = {},
)

/** What the model picker can do. */
data class ModelActions(
  val onPick: (ModelChoice) -> Unit = {},
  val onEffort: (String?) -> Unit = {},
  val onConfirm: () -> Unit = {},
  val onCancelConfirm: () -> Unit = {},
  val onDismissNotice: () -> Unit = {},
)

@Composable
fun ThreadScreen(
  state: ThreadUiState,
  onSend: (String) -> Unit,
  onStop: () -> Unit,
  onAnswer: (String, Long, String) -> Unit,
  onNewThread: () -> Unit,
  onDismissError: () -> Unit,
  onUnpair: () -> Unit,
  onBack: (() -> Unit)? = null,
  models: ModelActions = ModelActions(),
  events: ThreadEventActions = ThreadEventActions(),
  initialSheetOpen: Boolean = false,
  initialProcessesOpen: Boolean = false,
) {
  var sheetOpen by rememberSaveable { mutableStateOf(initialSheetOpen) }
  var processesOpen by rememberSaveable { mutableStateOf(initialProcessesOpen) }
  val listState = rememberLazyListState()
  val transcript = state.transcript
  // pane.reveal: Hermes asks for a pane; show the phone's closest equivalent once.
  LaunchedEffect(transcript?.reveal) {
    when (transcript?.reveal ?: return@LaunchedEffect) {
      "sessions" -> onBack?.invoke()
      "terminal" -> processesOpen = true
      "chat" -> if (listState.layoutInfo.totalItemsCount > 0) listState.animateScrollToItem(listState.layoutInfo.totalItemsCount - 1)
    }
    events.onRevealed()
  }
  if (processesOpen && transcript != null) ProcessesSheet(transcript.processes.values, onDismiss = { processesOpen = false })
  val scrollBehavior = TopAppBarDefaults.enterAlwaysScrollBehavior()
  val snackbar = remember { SnackbarHostState() }
  LaunchedEffect(state.error) {
    val error = state.error ?: return@LaunchedEffect
    val result = snackbar.showSnackbar(error, actionLabel = "New thread", withDismissAction = true)
    if (result == SnackbarResult.ActionPerformed) onNewThread()
    onDismissError()
  }
  LaunchedEffect(state.notice) {
    val notice = state.notice ?: return@LaunchedEffect
    snackbar.showSnackbar(notice, withDismissAction = true)
    models.onDismissNotice()
  }
  val route = state.transcript?.model
  val options = state.models.options
  if (sheetOpen && route != null && options != null) {
    ModelSheet(
      options = options,
      current = route,
      onPick = {
        sheetOpen = false
        models.onPick(it)
      },
      onEffort = models.onEffort,
      onDismiss = { sheetOpen = false },
    )
  }
  state.models.confirm?.let { ModelConfirmDialog(it, models.onConfirm, models.onCancelConfirm) }

  Scaffold(
    modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
    topBar = {
      ThreadTopBar(state, scrollBehavior, onNewThread, onUnpair, onBack)
    },
    snackbarHost = { SnackbarHost(snackbar) },
    bottomBar = {
      Composer(
        enabled = state.canSend,
        running = state.transcript?.running == true,
        hint = if (state.isMain) "Hermes' reply also goes to your Matrix chat. Your message stays here." else null,
        onSend = onSend,
        onStop = onStop,
        suggestion = transcript?.liveSuggestion?.text,
        status = transcript?.takeIf(::hasStatus)?.let { t -> { ThreadStatusStrip(t, onProcesses = { processesOpen = true }) } },
        accessory = if (state.canPickModel && route != null) {
          { ModelPill(route, state.models.busy, onClick = { sheetOpen = true }) }
        } else {
          null
        },
      )
    },
  ) { padding ->
    Column(Modifier.fillMaxSize().padding(padding)) {
      ConnectionBanner(state.connection)
      transcript?.let { NotificationBanners(it.notifications, events.onDismissNotification) }
      if (transcript == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
          LoadingIndicator(Modifier.size(64.dp).testTag("thread-loading"))
        }
      } else if (transcript.items.isEmpty() && !transcript.running) {
        EmptyThread()
      } else {
        val actions = TranscriptActions(
          onAnswer = onAnswer,
          onConnection = events.onConnection,
          onSwitchModel = events.onSwitchModel,
          pluginState = transcript.pluginState,
        )
        Box(Modifier.fillMaxSize()) {
          TranscriptList(transcript, actions, listState)
          FloatingHearts(transcript.vibes)
        }
      }
    }
  }
}

@Composable
private fun ThreadTopBar(
  state: ThreadUiState,
  scrollBehavior: androidx.compose.material3.TopAppBarScrollBehavior,
  onNewThread: () -> Unit,
  onUnpair: () -> Unit,
  onBack: (() -> Unit)?,
) {
  var menu by remember { mutableStateOf(false) }
  TopAppBar(
    navigationIcon = {
      if (onBack != null) {
        IconButton(onClick = onBack, modifier = Modifier.testTag("thread-back")) {
          Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = "Threads")
        }
      }
    },
    title = {
      Column {
        Text(
          when {
            state.isMain -> "Main"
            else -> state.transcript?.title?.takeIf { it.isNotBlank() } ?: "New thread"
          },
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          style = MaterialTheme.typography.titleLarge,
        )
        val t = state.transcript
        if (t?.running == true) {
          Text(
            workingLabel(t, LocalThinkingStyle.current) + "…",
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        }
      }
    },
    actions = {
      IconButton(onClick = onNewThread, modifier = Modifier.testTag("new-thread")) {
        Icon(painterResource(R.drawable.ic_add), contentDescription = "New thread")
      }
      Box {
        IconButton(onClick = { menu = true }) {
          Icon(painterResource(R.drawable.ic_more_vert), contentDescription = "More options")
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
          DropdownMenuItem(text = { Text("Unpair this phone") }, onClick = {
            menu = false
            onUnpair()
          })
        }
      }
    },
    scrollBehavior = scrollBehavior,
  )
}

@Composable
internal fun ConnectionBanner(connection: ConnectionState) {
  val text = when (connection) {
    ConnectionState.Connected -> null
    ConnectionState.Idle -> null
    is ConnectionState.Connecting -> "Connecting to your bridge…"
    is ConnectionState.Waiting -> "Can't reach your bridge. Retrying…"
    ConnectionState.Unauthorized -> "The bridge no longer recognises this phone. Unpair and pair again."
    // The app switches to the sign-in screen; this shows only for the moment before it does.
    ConnectionState.SignInRequired -> "Sign in again to reach your bridge."
  }
  AnimatedVisibility(text != null, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
    Surface(
      color = if (connection == ConnectionState.Unauthorized) MaterialTheme.colorScheme.errorContainer
      else MaterialTheme.colorScheme.surfaceContainerHigh,
      modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }.testTag("connection-banner"),
    ) {
      Row(
        Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        if (connection == ConnectionState.Unauthorized) {
          Icon(painterResource(R.drawable.ic_error), null, Modifier.size(20.dp))
        } else {
          Icon(painterResource(R.drawable.ic_cloud_off), null, Modifier.size(20.dp))
        }
        Text(text.orEmpty(), style = MaterialTheme.typography.bodyMedium)
      }
    }
  }
}

@Composable
private fun EmptyThread() {
  Column(
    Modifier.fillMaxSize().padding(32.dp),
    verticalArrangement = Arrangement.Center,
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    Icon(
      painterResource(R.drawable.ic_chat_bubble),
      contentDescription = null,
      modifier = Modifier.size(48.dp),
      tint = MaterialTheme.colorScheme.primary,
    )
    Spacer(Modifier.size(16.dp))
    Text("What should Hermes do?", style = MaterialTheme.typography.headlineSmallEmphasized)
  }
}

@Composable
private fun TranscriptList(transcript: Transcript, actions: TranscriptActions, listState: LazyListState) {
  val atBottom by remember {
    derivedStateOf {
      val info = listState.layoutInfo
      val last = info.visibleItemsInfo.lastOrNull() ?: return@derivedStateOf true
      last.index >= info.totalItemsCount - 2
    }
  }
  val lastItem = transcript.items.lastOrNull()
  val followKey = Triple(transcript.items.size, (lastItem as? TranscriptItem.Assistant)?.text?.length, transcript.awaitingReply)
  // Follow the stream while the reader is at the bottom; leave them alone if they scrolled up.
  LaunchedEffect(followKey) {
    val count = listState.layoutInfo.totalItemsCount
    // A large offset lands on the end of the last item, which may be taller than the screen.
    if (atBottom && count > 0) listState.scrollToItem(count - 1, scrollOffset = 100_000)
  }
  LazyColumn(
    state = listState,
    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp),
    modifier = Modifier.fillMaxSize().testTag("transcript"),
  ) {
    items(transcript.items, key = { it.key }, contentType = { it::class }) { item ->
      TranscriptRow(item, actions, Modifier.animateItem())
    }
    if (transcript.awaitingReply) {
      item(key = "awaiting") {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          modifier = Modifier.animateItem().testTag("awaiting-reply"),
        ) {
          LoadingIndicator(Modifier.size(32.dp))
          Text(workingLabel(transcript, LocalThinkingStyle.current) + "…", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
      }
    }
  }
}

@Composable
fun Composer(
  enabled: Boolean,
  running: Boolean,
  onSend: (String) -> Unit,
  onStop: () -> Unit,
  hint: String? = null,
  suggestion: String? = null,
  status: (@Composable () -> Unit)? = null,
  accessory: (@Composable () -> Unit)? = null,
) {
  var text by rememberSaveable { mutableStateOf("") }
  Surface(
    color = MaterialTheme.colorScheme.surface,
    modifier = Modifier.fillMaxWidth(),
  ) {
    Column(Modifier.navigationBarsPadding().imePadding()) {
      if (hint != null) {
        Text(
          hint,
          style = MaterialTheme.typography.labelMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 8.dp).testTag("composer-hint"),
        )
      }
      if (status != null) {
        Box(Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp)) { status() }
      }
      if (accessory != null || (suggestion != null && text.isBlank())) {
        Row(
          Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp).horizontalScroll(rememberScrollState()),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          accessory?.invoke()
          if (suggestion != null && text.isBlank()) SuggestionRow(suggestion, onUse = { text = it })
        }
      }
      Row(
        Modifier
          .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        TextField(
          value = text,
          onValueChange = { text = it },
          placeholder = { Text(if (running) "Hermes is working…" else "Message Hermes") },
          maxLines = 6,
          shape = MaterialTheme.shapes.extraLarge,
          colors = TextFieldDefaults.colors(
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
            disabledIndicatorColor = Color.Transparent,
            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
          ),
          keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
          modifier = Modifier.weight(1f).widthIn(min = 0.dp).testTag("composer-input"),
        )
        val showStop = running && text.isBlank()
        AnimatedContent(targetState = showStop, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "send-stop") { stop ->
          FilledIconButton(
            onClick = {
              if (stop) {
                onStop()
              } else {
                onSend(text)
                text = ""
              }
            },
            enabled = enabled && (stop || text.isNotBlank()),
            shapes = IconButtonDefaults.shapes(),
            modifier = Modifier.size(56.dp).testTag(if (stop) "composer-stop" else "composer-send"),
          ) {
            Icon(
              painterResource(if (stop) R.drawable.ic_stop_filled else R.drawable.ic_arrow_upward),
              contentDescription = if (stop) "Stop" else "Send",
            )
          }
        }
      }
    }
  }
}
