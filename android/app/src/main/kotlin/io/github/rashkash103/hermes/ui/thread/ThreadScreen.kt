package io.github.rashkash103.hermes.ui.thread

import io.github.rashkash103.hermes.data.Attachment
import androidx.compose.ui.semantics.Role
import androidx.compose.material3.InputChipDefaults
import androidx.compose.material3.InputChip
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.runtime.snapshotFlow
import io.github.rashkash103.hermes.ui.theme.CodeStyle
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import io.github.rashkash103.hermes.ui.threads.MoveToFolderSheet
import io.github.rashkash103.hermes.ui.threads.FolderDialog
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
import androidx.lifecycle.compose.LifecycleResumeEffect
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
import io.github.rashkash103.hermes.data.SlashCommand
import io.github.rashkash103.hermes.data.SlashCommands
import io.github.rashkash103.hermes.data.Subagent
import io.github.rashkash103.hermes.ui.components.TranscriptActions
import io.github.rashkash103.hermes.ui.components.TranscriptRow

@Composable
fun ThreadRoute(
  sessionId: String?,
  isMain: Boolean,
  onBack: () -> Unit,
  onUnpair: () -> Unit,
  folderId: String? = null,
  initialText: String = "",
  /** Files shared from another app, attached once the thread is open. */
  sharedFiles: List<String> = emptyList(),
  onOpenSubagent: (sessionId: String, Subagent) -> Unit = { _, _ -> },
  onReviewMemory: (() -> Unit)? = null,
  viewModel: ThreadViewModel = hiltViewModel(),
) {
  LaunchedEffect(Unit) { viewModel.start(sessionId, isMain, folderId) }
  // Saved so a rotation or fold doesn't attach them twice.
  var sharedTaken by rememberSaveable { mutableStateOf(false) }
  LaunchedEffect(Unit) {
    if (!sharedTaken && sharedFiles.isNotEmpty()) {
      sharedTaken = true
      viewModel.attach(sharedFiles)
    }
  }
  LifecycleResumeEffect(Unit) {
    viewModel.setOnScreen(true)
    onPauseOrDispose { viewModel.setOnScreen(false) }
  }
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
    initialText = initialText,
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
      onApprove = viewModel::approve,
      onValue = viewModel::answerValue,
      onPrefillUsed = viewModel::prefillUsed,
      onOpenSubagent = onOpenSubagent,
      onReviewMemory = onReviewMemory,
      onQueued = viewModel::queued,
      onAttach = viewModel::attach,
      onRemoveAttachment = viewModel::removeAttachment,
    ),
    folders = ThreadFolderActions(viewModel::loadFolders, viewModel::moveToFolder, viewModel::createFolderAndMove, viewModel::undoFiling, viewModel::filedShown),
  )
}

/** Filing this thread in a folder. */
data class ThreadFolderActions(
  val onOpen: () -> Unit = {},
  val onMove: (String?) -> Unit = {},
  val onCreate: (String, String?) -> Unit = { _, _ -> },
  val onUndoFiling: () -> Unit = {},
  val onFiledShown: () -> Unit = {},
)

/** What the cards and status strip can ask for. */
data class ThreadEventActions(
  /** Attach files (content:// URIs) to the next message. */
  val onAttach: ((List<String>) -> Unit)? = null,
  val onRemoveAttachment: (String) -> Unit = {},
  /** Open a subagent of this thread: session id, then the subagent. */
  val onOpenSubagent: (sessionId: String, Subagent) -> Unit = { _, _ -> },
  /** Open the memory writes waiting for review. */
  val onReviewMemory: (() -> Unit)? = null,
  val onQueued: (key: String, retry: Boolean) -> Unit = { _, _ -> },
  val onConnection: (opId: String, skip: List<String>, finish: Boolean) -> Unit = { _, _, _ -> },
  val onSwitchModel: (model: String, provider: String?) -> Unit = { _, _ -> },
  val onDismissNotification: (String) -> Unit = {},
  val onRevealed: () -> Unit = {},
  val onApprove: (TranscriptItem.Approval, String) -> Unit = { _, _ -> },
  val onValue: (TranscriptItem.ValueRequest, String?) -> Unit = { _, _ -> },
  /** The composer took the text a command asked for. */
  val onPrefillUsed: () -> Unit = {},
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
  folders: ThreadFolderActions = ThreadFolderActions(),
  initialSheetOpen: Boolean = false,
  initialProcessesOpen: Boolean = false,
  initialText: String = "",
) {
  var sheetOpen by rememberSaveable { mutableStateOf(initialSheetOpen) }
  var processesOpen by rememberSaveable { mutableStateOf(initialProcessesOpen) }
  var moving by rememberSaveable { mutableStateOf(false) }
  var newFolder by rememberSaveable { mutableStateOf(false) }
  if (moving) {
    MoveToFolderSheet(
      label = state.transcript?.title?.takeIf { it.isNotBlank() } ?: "this thread",
      folders = state.folders,
      current = null,
      onPick = {
        moving = false
        folders.onMove(it)
      },
      onNewFolder = {
        moving = false
        newFolder = true
      },
      onDismiss = { moving = false },
    )
  }
  if (newFolder) {
    FolderDialog(null, onConfirm = { name, color -> folders.onCreate(name, color).also { newFolder = false } }, onDismiss = { newFolder = false })
  }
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
  LaunchedEffect(state.filed) {
    val folder = state.filed ?: return@LaunchedEffect
    val result = snackbar.showSnackbar("Filed in ${folder.name}", actionLabel = "Undo", withDismissAction = true)
    if (result == SnackbarResult.ActionPerformed) folders.onUndoFiling() else folders.onFiledShown()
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
      ThreadTopBar(
        state,
        scrollBehavior,
        onNewThread,
        onUnpair,
        onBack,
        onMove = {
          folders.onOpen()
          moving = true
        },
      )
    },
    snackbarHost = { SnackbarHost(snackbar) },
    bottomBar = {
      Composer(
        enabled = state.canSend || state.canQueue,
        running = state.transcript?.running == true,
        hint = if (state.isMain) "Hermes' reply also goes to your Matrix chat. Your message stays here." else null,
        onSend = { text ->
          // The app's own commands act here; the rest go to the view model.
          when (SlashCommands.parse(text)?.first?.let(SlashCommands::key)) {
            "new" -> onNewThread()
            "model" -> if (state.canPickModel) sheetOpen = true
            else -> onSend(text)
          }
        },
        onStop = onStop,
        commands = state.commands,
        prefill = state.prefill,
        onPrefillUsed = events.onPrefillUsed,
        initialText = initialText,
        attachments = state.attachments,
        onAttach = events.onAttach,
        onRemoveAttachment = events.onRemoveAttachment,
        suggestion = transcript?.liveSuggestion?.text,
        status = transcript?.takeIf(::hasStatus)?.let { t -> { ThreadStatusStrip(t, onProcesses = { processesOpen = true }) } },
        accessory = if ((state.canPickModel && route != null) || transcript?.usage?.contextPercent != null) {
          {
            if (state.canPickModel && route != null) ModelPill(route, state.models.busy, onClick = { sheetOpen = true })
            transcript?.usage?.let { ContextMeter(it) }
          }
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
          onApprove = events.onApprove,
          approvals = state.approvals,
          onValue = events.onValue,
          onOpenSubagent = { agent -> events.onOpenSubagent(transcript.sessionId, agent) },
          onReviewMemory = events.onReviewMemory,
          onQueued = events.onQueued,
        )
        val shown = if (state.outbox.isEmpty()) {
          transcript
        } else {
          transcript.copy(
            items = transcript.items + state.outbox.map {
              TranscriptItem.User(QUEUED_KEY + it.id, it.text, pending = it.error == null, queued = true, queuedError = it.error)
            },
          )
        }
        Box(Modifier.fillMaxSize()) {
          TranscriptList(shown, actions, listState)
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
  onMove: () -> Unit,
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
          // Main is the Matrix chat: Hermes keeps messaging sessions out of projects.
          if (!state.isMain && state.transcript != null) {
            DropdownMenuItem(
              text = { Text("Move to folder") },
              leadingIcon = { Icon(painterResource(R.drawable.ic_drive_file_move), contentDescription = null) },
              onClick = {
                menu = false
                onMove()
              },
              modifier = Modifier.testTag("thread-move"),
            )
          }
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
internal fun TranscriptList(transcript: Transcript, actions: TranscriptActions, listState: LazyListState) {
  // Stuck to the newest message until the reader scrolls away; scrolling back to the end sticks
  // again. Only the reader's own scrolling changes it: a tall new item or the keyboard opening
  // must not count as "scrolled away".
  var stuck by remember { mutableStateOf(true) }
  LaunchedEffect(listState) {
    snapshotFlow { listState.isScrollInProgress to listState.canScrollForward }
      .collect { (scrolling, more) -> if (scrolling) stuck = !more }
  }
  val lastItem = transcript.items.lastOrNull()
  val followKey = Triple(transcript.items.size, (lastItem as? TranscriptItem.Assistant)?.text?.length, transcript.running)
  // The reader's own new message always brings them to the end.
  val mine = (lastItem as? TranscriptItem.User)?.takeIf { it.pending }?.key
  LaunchedEffect(mine) { if (mine != null) stuck = true }
  LaunchedEffect(followKey, stuck) { if (stuck) listState.scrollToEnd() }
  // The keyboard or the composer growing shrinks the list: keep the end in view.
  LaunchedEffect(listState) {
    snapshotFlow { listState.layoutInfo.viewportSize.height }.collect { if (stuck) listState.scrollToEnd() }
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
    if (transcript.running) {
      item(key = "working") {
        WorkingRow(transcript, Modifier.animateItem().testTag("awaiting-reply"))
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
  commands: List<SlashCommand> = emptyList(),
  prefill: String? = null,
  onPrefillUsed: () -> Unit = {},
  initialText: String = "",
  attachments: List<Attachment> = emptyList(),
  /** Pick files for the next message (content:// URIs); null offers no attach button. */
  onAttach: ((List<String>) -> Unit)? = null,
  onRemoveAttachment: (String) -> Unit = {},
) {
  var text by rememberSaveable { mutableStateOf(initialText) }
  val canDictate = rememberCanDictate()
  val uploading = attachments.any { it.state == Attachment.State.Uploading }
  val withFiles = attachments.any { it.state == Attachment.State.Ready }
  LaunchedEffect(prefill) {
    if (prefill != null) {
      text = prefill
      onPrefillUsed()
    }
  }
  val palette = remember(commands, text) { SlashCommands.matches(commands, text) }
  // While Hermes works: Stop, or Steer with words for the running turn. A command still runs.
  val action = when {
    running && text.isBlank() -> ComposerAction.Stop
    running && SlashCommands.parse(text) == null -> ComposerAction.Steer
    else -> ComposerAction.Send
  }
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
      AnimatedVisibility(action == ComposerAction.Steer, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
        Text(
          "Hermes reads this as it works, without stopping",
          style = MaterialTheme.typography.labelMedium,
          color = MaterialTheme.colorScheme.primary,
          modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 8.dp).testTag("steer-hint"),
        )
      }
      AnimatedVisibility(palette.isNotEmpty(), enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
        CommandPalette(palette, onPick = { text = "/${it.name} " })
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
      if (attachments.isNotEmpty()) AttachmentChips(attachments, onRemoveAttachment)
      Row(
        Modifier
          .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        if (onAttach != null && !running) AttachButton(enabled, onAttach)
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
          trailingIcon = if (enabled && canDictate) {
            { DictateButton(onText = { heard -> text = if (text.isBlank()) heard else text.trimEnd() + " " + heard }) }
          } else {
            null
          },
          modifier = Modifier.weight(1f).widthIn(min = 0.dp).testTag("composer-input"),
        )
        AnimatedContent(targetState = action, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "send-stop") { a ->
          FilledIconButton(
            onClick = {
              if (a == ComposerAction.Stop) {
                onStop()
              } else {
                onSend(text)
                text = ""
              }
            },
            enabled = enabled && (a == ComposerAction.Stop || (!uploading && (text.isNotBlank() || (withFiles && a == ComposerAction.Send)))),
            shapes = IconButtonDefaults.shapes(),
            modifier = Modifier.size(56.dp).testTag("composer-" + a.name.lowercase()),
          ) {
            Icon(painterResource(a.icon), contentDescription = a.name)
          }
        }
      }
    }
  }
}

private enum class ComposerAction(val icon: Int) {
  Send(R.drawable.ic_arrow_upward),
  Steer(R.drawable.ic_alt_route),
  Stop(R.drawable.ic_stop_filled),
}

/** Commands matching what the user typed after "/": tap one to fill it in. */
@Composable
private fun CommandPalette(commands: List<SlashCommand>, onPick: (SlashCommand) -> Unit) {
  Surface(
    color = MaterialTheme.colorScheme.surfaceContainer,
    shape = MaterialTheme.shapes.extraLarge,
    modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 8.dp).fillMaxWidth().testTag("command-palette"),
  ) {
    LazyColumn(Modifier.heightIn(max = 280.dp), contentPadding = PaddingValues(vertical = 8.dp)) {
      items(commands, key = { it.kind.name + it.name }) { c ->
        Row(
          Modifier
            .fillMaxWidth()
            .clickable { onPick(c) }
            .padding(horizontal = 20.dp, vertical = 10.dp)
            .testTag("command-${c.name}"),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          Icon(
            painterResource(
              when (c.kind) {
                SlashCommand.Kind.App -> R.drawable.ic_bolt
                SlashCommand.Kind.Hermes -> R.drawable.ic_terminal
                SlashCommand.Kind.Skill -> R.drawable.ic_extension
              },
            ),
            null,
            Modifier.size(20.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
          )
          Column(Modifier.weight(1f)) {
            Text("/" + c.name, style = MaterialTheme.typography.bodyLarge.merge(CodeStyle))
            if (c.description.isNotBlank()) {
              Text(
                c.description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
              )
            }
          }
        }
      }
    }
  }
}

/** To the end of the last item, which may be taller than the screen. */
private suspend fun LazyListState.scrollToEnd() {
  val count = layoutInfo.totalItemsCount
  if (count > 0) scrollToItem(count - 1, scrollOffset = 100_000)
}

private const val MAX_PICKED = 10

/** Photos and videos from the system picker, or any file. */
@Composable
private fun AttachButton(enabled: Boolean, onAttach: (List<String>) -> Unit) {
  var menu by remember { mutableStateOf(false) }
  val media = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(MAX_PICKED)) { uris ->
    if (uris.isNotEmpty()) onAttach(uris.map { it.toString() })
  }
  val documents = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
    if (uris.isNotEmpty()) onAttach(uris.take(MAX_PICKED).map { it.toString() })
  }
  Box {
    IconButton(onClick = { menu = true }, enabled = enabled, modifier = Modifier.size(56.dp).testTag("composer-attach")) {
      Icon(painterResource(R.drawable.ic_attach_file), contentDescription = "Attach")
    }
    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
      DropdownMenuItem(
        text = { Text("Photos and videos") },
        leadingIcon = { Icon(painterResource(R.drawable.ic_image), null) },
        onClick = {
          menu = false
          media.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
        },
      )
      DropdownMenuItem(
        text = { Text("Files") },
        leadingIcon = { Icon(painterResource(R.drawable.ic_description), null) },
        onClick = {
          menu = false
          documents.launch(arrayOf("*/*"))
        },
      )
    }
  }
}

/** The files going with the next message: each with its state and a way to take it off. */
@Composable
private fun AttachmentChips(attachments: List<Attachment>, onRemove: (String) -> Unit) {
  Row(
    Modifier.padding(horizontal = 16.dp).horizontalScroll(rememberScrollState()).testTag("attachments"),
    horizontalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    attachments.forEach { a ->
      val failed = a.state == Attachment.State.Failed
      InputChip(
        selected = false,
        onClick = {},
        label = {
          Text(
            if (failed) "${a.name}: ${a.error ?: "failed"}" else a.name,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            color = if (failed) MaterialTheme.colorScheme.error else Color.Unspecified,
            modifier = Modifier.widthIn(max = 220.dp),
          )
        },
        avatar = {
          when {
            a.state == Attachment.State.Uploading -> LoadingIndicator(Modifier.size(InputChipDefaults.AvatarSize))
            failed -> Icon(painterResource(R.drawable.ic_error), null, Modifier.size(InputChipDefaults.AvatarSize), tint = MaterialTheme.colorScheme.error)
            else -> Icon(painterResource(if (a.image) R.drawable.ic_image else R.drawable.ic_description), null, Modifier.size(InputChipDefaults.AvatarSize))
          }
        },
        trailingIcon = {
          Icon(
            painterResource(R.drawable.ic_close),
            contentDescription = "Remove ${a.name}",
            modifier = Modifier.size(InputChipDefaults.IconSize).clickable(role = Role.Button) { onRemove(a.id) },
          )
        },
        modifier = Modifier.testTag("attachment-${a.id}"),
      )
    }
  }
}

/** Whether the phone has a speech recognizer to dictate with. */
@Composable
private fun rememberCanDictate(): Boolean {
  val context = androidx.compose.ui.platform.LocalContext.current
  return remember {
    context.packageManager.queryIntentActivities(android.content.Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH), 0).isNotEmpty()
  }
}

/**
 * Dictation: the system's speech recognizer, offline when it can be, puts what it heard in the
 * composer to check before sending. No audio reaches Hermes.
 */
@Composable
private fun DictateButton(onText: (String) -> Unit) {
  val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
    result.data?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.takeIf { it.isNotBlank() }?.let(onText)
  }
  IconButton(
    onClick = {
      launcher.launch(
        android.content.Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
          .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
          .putExtra(android.speech.RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
          .putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT, "Speak to Hermes"),
      )
    },
    modifier = Modifier.testTag("composer-dictate"),
  ) {
    Icon(painterResource(R.drawable.ic_mic), contentDescription = "Dictate")
  }
}

