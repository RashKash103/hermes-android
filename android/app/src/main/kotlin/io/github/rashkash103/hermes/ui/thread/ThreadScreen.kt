package io.github.rashkash103.hermes.ui.thread

import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.onClick
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitEachGesture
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.zIndex
import androidx.compose.ui.layout.layout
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
import io.github.rashkash103.hermes.data.ThreadExport
import io.github.rashkash103.hermes.data.ThreadFind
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
  /** What the list called it, until the thread itself is here. */
  title: String? = null,
  folderId: String? = null,
  initialText: String = "",
  /** Files shared from another app, attached once the thread is open. */
  sharedFiles: List<String> = emptyList(),
  /** Start dictating as soon as the composer is ready. */
  dictate: Boolean = false,
  /** Make this new thread temporary as soon as it's open. */
  temporary: Boolean = false,
  /** Start a call as soon as the thread is open and connected. */
  call: Boolean = false,
  onOpenSubagent: (sessionId: String, Subagent) -> Unit = { _, _ -> },
  onReviewMemory: (() -> Unit)? = null,
  /** Opens Hermes' desktop, to watch. */
  onWatchDesktop: (() -> Unit)? = null,
  /** Opens another thread, e.g. a branch just made from this one. */
  onOpenThread: (String) -> Unit = {},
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
  // Once: a rotation or fold doesn't ask again, nor does a thread already under way.
  var madeTemporary by rememberSaveable { mutableStateOf(false) }
  val canMakeTemporary = state.canBeTemporary && state.connection == ConnectionState.Connected
  LaunchedEffect(temporary, canMakeTemporary) {
    if (temporary && !madeTemporary && canMakeTemporary) {
      madeTemporary = true
      viewModel.makeTemporary()
    }
  }
  val pinned by viewModel.pinned.collectAsStateWithLifecycle()
  var callAsked by remember { mutableStateOf(false) }
  var called by rememberSaveable { mutableStateOf(false) }
  // Opened to call: the call's screen shows at once, not the thread, while the call gets going.
  var calling by rememberSaveable { mutableStateOf(call) }
  val canCall = viewModel.calls != null && state.transcript != null && state.connection == ConnectionState.Connected
  LaunchedEffect(call, canCall) {
    if (call && !called && canCall) {
      called = true
      callAsked = true
    }
  }
  val starred by viewModel.starred.collectAsStateWithLifecycle()
  val tracker by viewModel.tracker.collectAsStateWithLifecycle()
  LaunchedEffect(state.branchedTo) {
    state.branchedTo?.let {
      viewModel.branchOpened()
      onOpenThread(it)
    }
  }
  androidx.compose.runtime.CompositionLocalProvider(
    io.github.rashkash103.hermes.ui.components.LocalAskAbout provides viewModel::askAbout,
    io.github.rashkash103.hermes.ui.artifacts.LocalArtifactPins provides io.github.rashkash103.hermes.ui.artifacts.ArtifactPins(pinned, viewModel::togglePin),
    // Already in the thread: a form's "Open thread" is closing the viewer.
    io.github.rashkash103.hermes.ui.artifacts.LocalArtifactThread provides (state.transcript?.sessionId ?: sessionId)?.let { io.github.rashkash103.hermes.ui.artifacts.ArtifactThread(it) },
  ) {
    Box(Modifier.fillMaxSize()) {
    ThreadScreen(
      state = state,
      openingTitle = if (sessionId == null) null else title ?: "Thread",
      tabletopFold = tabletopFold(),
      onSend = viewModel::send,
      onStop = viewModel::stop,
      onAnswer = viewModel::answer,
      onNewThread = viewModel::newThread,
      onDismissError = viewModel::dismissError,
      onUnpair = onUnpair,
      onBack = onBack,
      initialText = initialText,
      dictate = dictate,
      models = ModelActions(
        onPick = viewModel::pickModel,
        onEffort = viewModel::setEffort,
        onConfirm = viewModel::confirmModel,
        onCancelConfirm = viewModel::cancelModelConfirm,
        onDismissNotice = viewModel::dismissNotice,
        onStar = viewModel::toggleStar,
        onRefresh = viewModel::refreshModels,
      ),
      starred = starred,
      events = ThreadEventActions(
        onConnection = viewModel::respondConnection,
        onSwitchModel = viewModel::switchTo,
        onDismissNotification = viewModel::dismissNotification,
        onRevealed = viewModel::revealed,
        onApprove = { item, choice, include -> viewModel.approve(item, choice, include) },
        onValue = viewModel::answerValue,
        onPrefillUsed = viewModel::prefillUsed,
        onCheck = viewModel::checkReply,
        onResend = viewModel::resend,
        onOpenSubagent = onOpenSubagent,
        onStopSubagent = viewModel::stopSubagent,
        onRefreshProcesses = viewModel::refreshProcesses,
        onEdit = viewModel::startEdit,
        onRegenerate = viewModel::regenerate,
        onBranch = viewModel::branch,
        onCancelEdit = viewModel::cancelEdit,
        onOpenCheckpoints = viewModel::openCheckpoints,
        onMakeTemporary = viewModel::makeTemporary,
        onControl = viewModel::control,
        onAddSubgoal = viewModel::addSubgoal,
        onCloseCheckpoints = viewModel::closeCheckpoints,
        onOpenContext = viewModel::openContext,
        onCloseContext = viewModel::closeContext,
        onCheckpointDiff = viewModel::checkpointDiff,
        onRestoreCheckpoint = viewModel::restore,
        onKillProcess = viewModel::killProcess,
        onReviewMemory = onReviewMemory,
        onWatchDesktop = onWatchDesktop,
        onQueued = viewModel::queued,
        onWaiting = viewModel::waiting,
        onSendAfter = viewModel::sendAfter,
        onVoiceNote = viewModel::voiceNote,
        onAttach = viewModel::attach,
        onRemoveAttachment = viewModel::removeAttachment,
      ),
      folders = ThreadFolderActions(viewModel::rename, viewModel::loadFolders, viewModel::moveToFolder, viewModel::createFolderAndMove, viewModel::undoFiling, viewModel::filedShown),
      progress = tracker,
      progressActions = ProgressActions(viewModel::pinTracker, viewModel::hideTracker),
      chores = ThreadChoreActions(viewModel::compress, viewModel::reset, viewModel::closeChore, viewModel::startLoop),
      onCall = viewModel.calls?.let { calls -> { callAsked = true } },
    )
    viewModel.calls?.let { calls ->
      ThreadCall(
        calls,
        asked = callAsked,
        onAsked = { callAsked = false },
        title = if (state.isMain) "Main" else state.transcript?.title ?: title ?: "Thread",
        opening = calling,
        onOpened = { calling = false },
        onLeave = onBack,
      )
    }
    }
  }
}

/**
 * A call with Hermes over the thread: asks for the microphone, starts the call, and shows it until
 * it is put away. Hidden, it keeps going, with a bar to bring it back.
 */
@Composable
private fun ThreadCall(
  calls: io.github.rashkash103.hermes.voice.CallManager,
  asked: Boolean,
  onAsked: () -> Unit,
  title: String,
  opening: Boolean = false,
  onOpened: () -> Unit = {},
  onLeave: () -> Unit = {},
) {
  val context = androidx.compose.ui.platform.LocalContext.current
  val call by calls.state.collectAsStateWithLifecycle()
  var hidden by rememberSaveable { mutableStateOf(false) }
  // "Show thread" while it was still connecting: the call starts out of sight.
  var putAway by rememberSaveable { mutableStateOf(false) }
  val askMic = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { ok ->
    if (ok) {
      hidden = putAway
      putAway = false
      calls.start()
    } else {
      onOpened()
    }
  }
  val going = call?.let { it.phase != io.github.rashkash103.hermes.voice.CallPhase.Ended } == true
  LaunchedEffect(opening, going) { if (opening && going) onOpened() }
  LaunchedEffect(asked) {
    if (!asked) return@LaunchedEffect
    onAsked()
    if (call?.let { it.phase != io.github.rashkash103.hermes.voice.CallPhase.Ended } == true) {
      hidden = false
    } else if (androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
      calls.dismiss()
      hidden = putAway
      putAway = false
      calls.start()
    } else {
      askMic.launch(android.Manifest.permission.RECORD_AUDIO)
    }
  }
  if (opening && !going) {
    // Until the thread is open and the call has started, the call's screen, already connecting.
    val waiting = io.github.rashkash103.hermes.voice.CallState(sessionId = "", live = false)
    androidx.activity.compose.BackHandler { onLeave() }
    io.github.rashkash103.hermes.ui.call.CallScreen(
      waiting,
      title,
      io.github.rashkash103.hermes.ui.call.CallActions(onMute = {}, onHangUp = onLeave, onHide = { putAway = true; onOpened() }, onGoLive = {}, onDismiss = onLeave),
    )
    return
  }
  val c = call ?: return
  val actions = io.github.rashkash103.hermes.ui.call.CallActions(
    onMute = calls::setMuted,
    onHangUp = calls::hangUp,
    onHide = { hidden = true },
    onGoLive = calls::goLive,
    onDismiss = calls::dismiss,
  )
  if (!hidden) {
    androidx.activity.compose.BackHandler { hidden = true }
    io.github.rashkash103.hermes.ui.call.CallScreen(c, title, actions)
  } else if (c.phase != io.github.rashkash103.hermes.voice.CallPhase.Ended) {
    Box(Modifier.fillMaxSize().statusBarsPadding(), contentAlignment = Alignment.TopCenter) {
      androidx.compose.material3.Button(onClick = { hidden = false }, modifier = Modifier.padding(top = 72.dp).testTag("call-return")) {
        Icon(painterResource(R.drawable.ic_call), null, Modifier.padding(end = 8.dp))
        Text("On a call with Hermes. Return.")
      }
    }
  }
}

/** Compressing the thread and starting it over, and closing the dialog that shows it. */
data class ThreadChoreActions(
  val onCompress: () -> Unit = {},
  val onReset: () -> Unit = {},
  val onClose: () -> Unit = {},
  /** Starts a loop: the /loop command the loop sheet built. */
  val onLoop: (String) -> Unit = {},
)

/** What the tracker over the composer can ask for. */
data class ProgressActions(
  val onPin: (io.github.rashkash103.hermes.data.Tracker, Boolean) -> Unit = { _, _ -> },
  val onHide: (io.github.rashkash103.hermes.data.Tracker) -> Unit = {},
)

/** Filing this thread in a folder. */
data class ThreadFolderActions(
  val onRename: (String) -> Unit = {},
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
  /** Stop a running subagent from its row. */
  val onStopSubagent: ((Subagent) -> Unit)? = null,
  /** Edit a message, ask again, or branch the thread from a reply. */
  val onEdit: ((TranscriptItem.User) -> Unit)? = null,
  val onRegenerate: ((String) -> Unit)? = null,
  val onBranch: ((TranscriptItem.Assistant) -> Unit)? = null,
  val onCancelEdit: () -> Unit = {},
  /** A goal, loop or heartbeat action (session.control). */
  val onControl: (String) -> Unit = {},
  val onAddSubgoal: (String, io.github.rashkash103.hermes.data.Goal) -> Unit = { _, _ -> },
  /** The checkpoints sheet: open, close, read a diff, restore one. */
  val onOpenCheckpoints: () -> Unit = {},
  /** Makes a new thread temporary, before anything is said in it. */
  val onMakeTemporary: () -> Unit = {},
  val onCloseCheckpoints: () -> Unit = {},
  /** The context sheet: what fills the window (session.context_breakdown). */
  val onOpenContext: () -> Unit = {},
  val onCloseContext: () -> Unit = {},
  val onCheckpointDiff: (String) -> Unit = {},
  val onRestoreCheckpoint: (io.github.rashkash103.hermes.data.Checkpoint) -> Unit = {},
  /** Read the thread's background processes again, and stop one. */
  val onRefreshProcesses: () -> Unit = {},
  val onKillProcess: ((String) -> Unit)? = null,
  /** Open the memory writes waiting for review. */
  val onReviewMemory: (() -> Unit)? = null,
  val onWatchDesktop: (() -> Unit)? = null,
  val onQueued: (key: String, retry: Boolean) -> Unit = { _, _ -> },
  val onWaiting: (key: String, steer: Boolean) -> Unit = { _, _ -> },
  val onSendAfter: (String) -> Unit = {},
  /** Send a recorded voice note; null offers dictation only. */
  val onVoiceNote: ((ByteArray, String) -> Unit)? = null,
  val onConnection: (opId: String, skip: List<String>, finish: Boolean) -> Unit = { _, _, _ -> },
  val onSwitchModel: (model: String, provider: String?) -> Unit = { _, _ -> },
  val onDismissNotification: (String) -> Unit = {},
  val onRevealed: () -> Unit = {},
  val onApprove: (TranscriptItem.Approval, String, List<Int>?) -> Unit = { _, _, _ -> },
  val onValue: (TranscriptItem.ValueRequest, String?) -> Unit = { _, _ -> },
  /** The composer took the text a command asked for. */
  val onPrefillUsed: () -> Unit = {},
  val onCheck: () -> Unit = {},
  val onResend: (TranscriptItem.User) -> Unit = {},
)

/** What the model picker can do. */
data class ModelActions(
  val onPick: (ModelChoice) -> Unit = {},
  val onEffort: (String?) -> Unit = {},
  val onConfirm: () -> Unit = {},
  val onCancelConfirm: () -> Unit = {},
  val onDismissNotice: () -> Unit = {},
  val onStar: (ModelChoice) -> Unit = {},
  val onRefresh: () -> Unit = {},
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
  starred: Set<String> = emptySet(),
  events: ThreadEventActions = ThreadEventActions(),
  folders: ThreadFolderActions = ThreadFolderActions(),
  initialSheetOpen: Boolean = false,
  initialProcessesOpen: Boolean = false,
  initialText: String = "",
  dictate: Boolean = false,
  /** Opens with find showing these words (previews). */
  initialFind: String? = null,
  /** In tabletop posture, the height of the flat half: the composer sits there, the thread above. */
  tabletopFold: androidx.compose.ui.unit.Dp? = null,
  /** The progress tracker floating over the composer, when Hermes keeps one here. */
  progress: ProgressDockState? = null,
  progressActions: ProgressActions = ProgressActions(),
  initialProgressOpen: Boolean = false,
  /** The top bar's title until the thread itself is here; null for a new thread. */
  openingTitle: String? = null,
  chores: ThreadChoreActions = ThreadChoreActions(),
  /** Calls Hermes on this thread; null where calls can't be made. */
  onCall: (() -> Unit)? = null,
) {
  var sheetOpen by rememberSaveable { mutableStateOf(initialSheetOpen) }
  var progressOpen by rememberSaveable { mutableStateOf(initialProgressOpen) }
  if (progressOpen && progress != null) {
    io.github.rashkash103.hermes.ui.progress.ProgressSheet(
      progress.tracker,
      progress.pinned,
      onPin = { progressActions.onPin(progress.tracker, it) },
      onClose = { progressOpen = false },
      onHide = {
        progressOpen = false
        progressActions.onHide(progress.tracker)
      },
    )
  }
  var processesOpen by rememberSaveable { mutableStateOf(initialProcessesOpen) }
  var moving by rememberSaveable { mutableStateOf(false) }
  var newFolder by rememberSaveable { mutableStateOf(false) }
  var renaming by rememberSaveable { mutableStateOf(false) }
  var confirming by rememberSaveable { mutableStateOf<ChoreKind?>(null) }
  confirming?.let { kind ->
    ConfirmChoreDialog(
      kind,
      onConfirm = {
        confirming = null
        if (kind == ChoreKind.Compress) chores.onCompress() else chores.onReset()
      },
      onDismiss = { confirming = null },
    )
  }
  state.chore?.let { ThreadChoreDialog(it, chores.onClose) }
  var looping by rememberSaveable { mutableStateOf(false) }
  if (looping) {
    LoopSheet(replacing = state.transcript?.control?.loop != null, onStart = chores.onLoop, onDismiss = { looping = false })
  }
  if (renaming) {
    io.github.rashkash103.hermes.ui.threads.RenameThreadDialog(
      current = state.transcript?.title.orEmpty(),
      onConfirm = {
        renaming = false
        folders.onRename(it)
      },
      onDismiss = { renaming = false },
    )
  }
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
  var controlOpen by rememberSaveable { mutableStateOf<String?>(null) }
  val control = transcript?.control
  if (controlOpen != null && control != null) {
    ControlSheet(control, controlOpen!!, onAction = events.onControl, onDismiss = { controlOpen = null }, onAddSubgoal = events.onAddSubgoal)
  }
  state.checkpoints?.let { cp ->
    CheckpointsSheet(
      cp,
      running = transcript?.running == true,
      onDiff = events.onCheckpointDiff,
      onRestore = events.onRestoreCheckpoint,
      onDismiss = events.onCloseCheckpoints,
    )
  }
  state.context?.let { ContextSheet(it, onDismiss = events.onCloseContext) }
  if (processesOpen && transcript != null) {
    LaunchedEffect(Unit) { events.onRefreshProcesses() }
    ProcessesSheet(transcript.processes.values, onDismiss = { processesOpen = false }, onStop = events.onKillProcess)
  }
  // Find in thread: the matching rows, the one shown, and scrolling to it.
  var finding by rememberSaveable { mutableStateOf(initialFind != null) }
  var findQuery by rememberSaveable { mutableStateOf(initialFind.orEmpty()) }
  var findAt by rememberSaveable { mutableStateOf(-1) }
  val found = remember(transcript?.items, findQuery, finding) {
    if (finding && transcript != null) ThreadFind.matches(transcript.items, findQuery) else emptyList()
  }
  // A new search starts at the newest match, as a chat is read from the bottom.
  LaunchedEffect(findQuery) { findAt = found.lastIndex }
  val foundKey = found.getOrNull(findAt.coerceAtMost(found.lastIndex))
  LaunchedEffect(foundKey) {
    val key = foundKey ?: return@LaunchedEffect
    // The list's rows fold runs of steps, so find the row that holds the match.
    val index = transcript?.let { t ->
      groupSteps(t.items, t.running).indexOfFirst { e ->
        e.key == key || (e is TranscriptEntry.Steps && e.items.any { it.key == key })
      }
    } ?: -1
    if (index >= 0) listState.animateScrollToItem(index)
  }
  fun closeFind() {
    finding = false
    findQuery = ""
  }
  androidx.activity.compose.BackHandler(enabled = finding) { closeFind() }
  var exporting by rememberSaveable { mutableStateOf(false) }
  if (exporting && transcript != null) {
    ExportSheet(
      transcript,
      title = if (state.isMain) "Main" else transcript.title.orEmpty(),
      onDismiss = { exporting = false },
    )
  }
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
      starred = starred,
      onStar = models.onStar,
      refreshing = state.models.refreshing,
      onRefresh = models.onRefresh,
    )
  }
  state.models.confirm?.let { ModelConfirmDialog(it, models.onConfirm, models.onCancelConfirm) }

  Scaffold(
    modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
    topBar = {
      if (finding) {
        FindBar(
          query = findQuery,
          onQuery = { findQuery = it },
          at = if (found.isEmpty()) -1 else findAt.coerceIn(0, found.lastIndex),
          count = found.size,
          onOlder = { if (findAt > 0) findAt-- },
          onNewer = { if (findAt < found.lastIndex) findAt++ },
          onClose = ::closeFind,
        )
      } else {
        ThreadTopBar(
        state,
        openingTitle,
        scrollBehavior,
        onNewThread,
        onUnpair,
        onBack,
        onMove = {
          folders.onOpen()
          moving = true
        },
        onRename = { renaming = true },
        onCompress = { confirming = ChoreKind.Compress },
        onReset = { confirming = ChoreKind.Reset },
        onLoop = { looping = true },
        onCheckpoints = events.onOpenCheckpoints,
          onFind = { finding = true },
          onExport = { exporting = true },
          onCall = onCall?.takeIf { state.transcript != null },
          onMakeTemporary = events.onMakeTemporary,
        )
      }
    },
    snackbarHost = { SnackbarHost(snackbar) },
    bottomBar = {
      // Finding has its own field: the keyboard is for it, not for the composer.
      if (!finding) {
        androidx.compose.foundation.layout.Box(
          Modifier.fillMaxWidth().then(if (tabletopFold != null) Modifier.heightIn(min = tabletopFold).testTag("tabletop-half") else Modifier),
          contentAlignment = Alignment.BottomCenter,
        ) {
        Column {
        androidx.compose.animation.AnimatedVisibility(
          visible = progress != null,
          enter = androidx.compose.animation.expandVertically(androidx.compose.material3.MaterialTheme.motionScheme.defaultSpatialSpec()) + androidx.compose.animation.fadeIn(),
          exit = androidx.compose.animation.shrinkVertically(androidx.compose.material3.MaterialTheme.motionScheme.defaultSpatialSpec()) + androidx.compose.animation.fadeOut(),
        ) {
          // Kept while it leaves, so it doesn't blank as it folds away.
          var last by androidx.compose.runtime.remember { mutableStateOf(progress) }
          if (progress != null) last = progress
          last?.let { p ->
            io.github.rashkash103.hermes.ui.progress.ProgressDock(p.tracker, p.pinned, onClick = { progressOpen = true }, modifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 6.dp))
          }
        }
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
        onSendAfter = events.onSendAfter,
        onStop = onStop,
        commands = state.commands,
        prefill = state.prefill,
        quote = state.quote,
        onPrefillUsed = events.onPrefillUsed,
        initialText = initialText,
        dictateOnOpen = dictate,
        attachments = state.attachments,
        onAttach = events.onAttach,
        onRemoveAttachment = events.onRemoveAttachment,
        onVoiceNote = events.onVoiceNote,
        transcribing = state.transcribing,
        onCancelEdit = events.onCancelEdit.takeIf { state.editing != null },
        suggestion = transcript?.liveSuggestion?.text,
        status = transcript?.takeIf(::hasStatus)?.let { t -> { ThreadStatusStrip(t, onProcesses = { processesOpen = true }, onControl = { controlOpen = it }) } },
        // The model shows from the thread's first frame (its saved copy knows it); it opens the
        // picker once Hermes has listed the choices, so the composer doesn't grow when they arrive.
        accessory = if (route != null || transcript?.usage?.contextPercent != null) {
          {
            if (route != null) ModelPill(route, state.models.busy, enabled = state.canPickModel, onClick = { sheetOpen = true })
            transcript?.usage?.let { ContextMeter(it, onClick = events.onOpenContext) }
          }
        } else {
          null
        },
      )
        }
        }
      }
    },
  ) { padding ->
    Column(Modifier.fillMaxSize().padding(padding)) {
      Box(Modifier.fillMaxWidth()) {
        io.github.rashkash103.hermes.ui.components.SyncBar(
          transcript?.cached == true && state.error == null && state.connection == ConnectionState.Connected, tag = "thread-syncing",
        )
      }
      ConnectionBanner(state.connection)
      OfflineCopyNote(transcript, state.connection)
      transcript?.let { NotificationBanners(it.notifications, events.onDismissNotification) }
      if (transcript == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
          LoadingIndicator(Modifier.size(64.dp).testTag("thread-loading"))
        }
      } else if (transcript.items.isEmpty() && !transcript.running) {
        EmptyThread(temporary = state.temporary)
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
          onStopSubagent = events.onStopSubagent,
          onReviewMemory = events.onReviewMemory,
          onWatchDesktop = events.onWatchDesktop,
          onQueued = events.onQueued,
          onWaiting = events.onWaiting,
          onSend = onSend.takeIf { state.canSend },
          messageActions = true,
          onEdit = events.onEdit.takeIf { !transcript.running && state.canSend },
          onRegenerate = events.onRegenerate.takeIf { !transcript.running && state.canSend },
          onBranch = events.onBranch.takeIf { !transcript.running && state.canSend },
          turnEnds = io.github.rashkash103.hermes.ui.components.turnEnds(transcript.items, transcript.running),
          // Main also takes messages from Matrix, answered where the app may not see the turn run.
          unanswered = io.github.rashkash103.hermes.ui.components.unanswered(transcript.items, transcript.running).takeUnless { state.isMain },
          onCheck = events.onCheck,
          onResend = events.onResend.takeIf { state.canSend },
          artifactVersions = io.github.rashkash103.hermes.ui.artifacts.ToolArtifacts.versions(transcript.items),
          supersededArtifacts = io.github.rashkash103.hermes.ui.artifacts.ToolArtifacts.superseded(transcript.items),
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
          TranscriptList(shown, actions, listState, found = foundKey)
          FloatingHearts(transcript.vibes)
        }
      }
    }
  }
}

@Composable
private fun ThreadTopBar(
  state: ThreadUiState,
  openingTitle: String?,
  scrollBehavior: androidx.compose.material3.TopAppBarScrollBehavior,
  onNewThread: () -> Unit,
  onUnpair: () -> Unit,
  onBack: (() -> Unit)?,
  onMove: () -> Unit,
  onRename: () -> Unit = {},
  onCompress: () -> Unit = {},
  onReset: () -> Unit = {},
  onLoop: () -> Unit = {},
  onCheckpoints: () -> Unit = {},
  onFind: () -> Unit = {},
  onExport: () -> Unit = {},
  onCall: (() -> Unit)? = null,
  onMakeTemporary: () -> Unit = {},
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
            else -> state.transcript?.title?.takeIf { it.isNotBlank() } ?: openingTitle ?: "New thread"
          },
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          style = MaterialTheme.typography.titleLarge,
        )
        if (state.temporary) {
          Text(
            "Temporary thread",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.tertiary,
            maxLines = 1,
            modifier = Modifier.testTag("thread-temporary-note"),
          )
        }
      }
    },
    actions = {
      if (state.temporary || state.canBeTemporary) {
        // On until the user leaves: a temporary thread stays one.
        androidx.compose.material3.IconToggleButton(
          checked = state.temporary,
          onCheckedChange = { if (it) onMakeTemporary() },
          colors = androidx.compose.material3.IconButtonDefaults.iconToggleButtonColors(
            checkedContainerColor = MaterialTheme.colorScheme.tertiaryContainer,
            checkedContentColor = MaterialTheme.colorScheme.onTertiaryContainer,
          ),
          modifier = Modifier.testTag("thread-temporary"),
        ) {
          Icon(
            painterResource(R.drawable.ic_auto_delete),
            contentDescription = if (state.temporary) "Temporary thread" else "Make this thread temporary",
          )
        }
      }
      onCall?.let { call ->
        IconButton(onClick = call, modifier = Modifier.testTag("thread-call")) {
          Icon(painterResource(R.drawable.ic_call), contentDescription = "Call Hermes")
        }
      }
      // Already a new, empty thread: another would be the same.
      if (state.transcript?.items?.isEmpty() != true) {
        IconButton(onClick = onNewThread, modifier = Modifier.testTag("new-thread")) {
          Icon(painterResource(R.drawable.ic_add), contentDescription = "New thread")
        }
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
            DropdownMenuItem(
              text = { Text("Rename") },
              leadingIcon = { Icon(painterResource(R.drawable.ic_edit), contentDescription = null) },
              onClick = {
                menu = false
                onRename()
              },
              modifier = Modifier.testTag("thread-rename"),
            )
          }
          if (state.transcript != null) {
            DropdownMenuItem(
              text = { Text("Find in thread") },
              leadingIcon = { Icon(painterResource(R.drawable.ic_search), contentDescription = null) },
              onClick = {
                menu = false
                onFind()
              },
              modifier = Modifier.testTag("thread-find"),
            )
            DropdownMenuItem(
              text = { Text("Export thread") },
              leadingIcon = { Icon(painterResource(R.drawable.ic_share), contentDescription = null) },
              onClick = {
                menu = false
                onExport()
              },
              modifier = Modifier.testTag("thread-export"),
            )
            DropdownMenuItem(
              text = { Text("Checkpoints") },
              leadingIcon = { Icon(painterResource(R.drawable.ic_history), contentDescription = null) },
              onClick = {
                menu = false
                onCheckpoints()
              },
              modifier = Modifier.testTag("thread-checkpoints"),
            )
            // Main is the Matrix chat: a loop there would post into it.
            if (!state.isMain) {
              DropdownMenuItem(
                text = { Text("Repeat on a loop") },
                leadingIcon = { Icon(painterResource(R.drawable.ic_repeat), contentDescription = null) },
                onClick = {
                  menu = false
                  onLoop()
                },
                modifier = Modifier.testTag("thread-loop"),
              )
            }
            // What /compress and /new do, here as actions; Hermes refuses both while a turn runs.
            DropdownMenuItem(
              text = { Text("Compress") },
              leadingIcon = { Icon(painterResource(R.drawable.ic_compress), contentDescription = null) },
              enabled = !state.transcript.running,
              onClick = {
                menu = false
                onCompress()
              },
              modifier = Modifier.testTag("thread-compress"),
            )
            // Main is the Matrix chat, which starts over there, with /new.
            if (!state.isMain) {
              DropdownMenuItem(
                text = { Text("Start over") },
                leadingIcon = { Icon(painterResource(R.drawable.ic_restart_alt), contentDescription = null) },
                enabled = !state.transcript.running,
                onClick = {
                  menu = false
                  onReset()
                },
                modifier = Modifier.testTag("thread-reset"),
              )
            }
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

/** How long the app tries quietly, with only a thin bar, before it says it can't reach the bridge. */
internal const val CONNECTION_GRACE_MILLIS = 10_000L

/** Out of reach of Hermes, with this phone's copy of the thread: how old that copy is. */
@Composable
internal fun OfflineCopyNote(transcript: Transcript?, connection: ConnectionState, now: Long = System.currentTimeMillis()) {
  val at = transcript?.takeIf { it.cached && connection != ConnectionState.Connected }?.savedAt ?: return
  val ago = android.text.format.DateUtils.getRelativeTimeSpanString(at, now, android.text.format.DateUtils.MINUTE_IN_MILLIS).toString()
  Text(
    "This phone's copy, from ${ago.replaceFirstChar { it.lowercase() }}. It catches up once Hermes is back.",
    style = MaterialTheme.typography.labelMedium,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).testTag("thread-offline-copy"),
  )
}

/**
 * The connection, as little as it needs: a thin bar while the app (re)connects, which on opening
 * is usually over in a moment; a banner only once the bridge has been out of reach for
 * [CONNECTION_GRACE_MILLIS], or at once when the bridge has turned this phone away.
 */
@Composable
internal fun ConnectionBanner(connection: ConnectionState) {
  val reaching = connection is ConnectionState.Connecting || connection is ConnectionState.Waiting || connection == ConnectionState.Restarting
  // Connecting and Waiting alternate while it retries; the wait counts from the first of them.
  var long by remember { mutableStateOf(false) }
  LaunchedEffect(reaching) {
    long = false
    if (reaching) {
      kotlinx.coroutines.delay(CONNECTION_GRACE_MILLIS)
      long = true
    }
  }
  val text = when (connection) {
    ConnectionState.Connected, ConnectionState.Idle -> null
    is ConnectionState.Connecting, is ConnectionState.Waiting -> if (long) "Can't reach your bridge. Retrying…" else null
    // The bridge said so before it went: no grace, and no error.
    ConnectionState.Restarting -> "Hermes is restarting. This reconnects on its own when it's back."
    ConnectionState.Unauthorized -> "The bridge no longer recognises this phone. Unpair and pair again."
    // The app switches to the sign-in screen; this shows only for the moment before it does.
    ConnectionState.SignInRequired -> "Sign in again to reach your bridge."
  }
  // Zero height: the bar draws over what's below rather than pushing it down 2dp and back.
  AnimatedVisibility(
    reaching && text == null,
    modifier = Modifier.zIndex(1f).layout { measurable, constraints ->
      val placeable = measurable.measure(constraints)
      layout(placeable.width, 0) { placeable.place(0, 0) }
    },
    enter = fadeIn(),
    exit = fadeOut(),
  ) {
    androidx.compose.material3.LinearProgressIndicator(
      modifier = Modifier.fillMaxWidth().then(Modifier.height(2.dp)).testTag("connection-progress").semantics { contentDescription = "Connecting to your bridge" },
      color = MaterialTheme.colorScheme.primary.copy(alpha = 0.6f),
      trackColor = androidx.compose.ui.graphics.Color.Transparent,
      gapSize = 0.dp,
    )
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
          // Out of reach: the turtle tucks in and peeks out.
          io.github.rashkash103.hermes.ui.mascot.Turtle(io.github.rashkash103.hermes.ui.mascot.TurtleMood.Offline, size = 32.dp)
        }
        Text(text.orEmpty(), style = MaterialTheme.typography.bodyMedium)
      }
    }
  }
}

@Composable
private fun EmptyThread(temporary: Boolean = false) {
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
    if (temporary) {
      Spacer(Modifier.size(12.dp))
      Text(
        "A temporary thread. Hermes won't save memories or skills from it, and it's deleted, here and in Hermes, when you leave it.",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
      )
    }
  }
}

@Composable
internal fun TranscriptList(transcript: Transcript, actions: TranscriptActions, listState: LazyListState, found: String? = null) {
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
  // Runs of tool calls fold into one "N steps" card; the run still working stays open.
  val entries = remember(transcript.items, transcript.running) { groupSteps(transcript.items, transcript.running) }
  // Rows from the data, not the last layout's count: when a thread's saved copy gives way to Hermes'
  // longer one, the last layout still counts the copy's rows, and its "last" row is mid-thread now.
  val rows by rememberUpdatedState(entries.size + (if (transcript.running) 1 else 0))
  LaunchedEffect(followKey, stuck) { if (stuck) listState.scrollToEnd(rows) }
  // The keyboard or the composer growing shrinks the list, and a row that fills in once it has
  // loaded (a picture, a pull request, a page) grows it: either way keep the end in view.
  LaunchedEffect(listState) {
    snapshotFlow { listState.layoutInfo.viewportSize.height to listState.canScrollForward }
      .collect { (_, more) -> if (stuck && more && !listState.isScrollInProgress) listState.scrollToEnd(rows) }
  }
  // Hermes' copy of a thread replacing the phone's saved one keys every row anew: that is the same
  // thread, not new rows, so it swaps in place rather than fading every row out and in again.
  val keys = remember(entries) { entries.mapTo(HashSet()) { it.key } }
  val shown = remember { object { var keys: Set<String> = emptySet() } }
  val replaced = shown.keys.let { before -> before.isNotEmpty() && keys.count { it in before } < minOf(keys.size, before.size) / 2 }
  SideEffect { shown.keys = keys }
  val rowMotion: androidx.compose.foundation.lazy.LazyItemScope.() -> Modifier = {
    if (replaced) Modifier else Modifier.animateItem()
  }
  // When a turn ends the turtle reacts for a moment, as Hermes' pet does: a wave, a jump when every
  // to-do is done, or a worried look if the run failed.
  var reaction by remember { mutableStateOf<io.github.rashkash103.hermes.ui.mascot.TurtleMood?>(null) }
  var wasRunning by remember { mutableStateOf(transcript.running) }
  LaunchedEffect(transcript.running) {
    if (wasRunning && !transcript.running) {
      reaction = endingMood(transcript)
      kotlinx.coroutines.delay(2_400)
      reaction = null
    }
    wasRunning = transcript.running
  }
  Box(Modifier.fillMaxSize()) {
    LazyColumn(
      state = listState,
      contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
      modifier = Modifier.fillMaxSize().testTag("transcript"),
    ) {
      items(entries, key = { it.key }, contentType = { if (it is TranscriptEntry.Single) it.item::class else TranscriptEntry.Steps::class }) { entry ->
        when (entry) {
          is TranscriptEntry.Single -> TranscriptRow(entry.item, actions, rowMotion().foundHighlight(entry.item.key == found))
          is TranscriptEntry.Steps -> StepsGroup(entry, actions, forceOpen = found != null && entry.items.any { it.key == found }, rowMotion())
        }
      }
      if (transcript.running) {
        item(key = "working") {
          WorkingRow(transcript, Modifier.animateItem().testTag("awaiting-reply"))
        }
      }
      reaction?.takeIf { !transcript.running }?.let { mood ->
        item(key = "reaction") {
          io.github.rashkash103.hermes.ui.mascot.Turtle(mood, Modifier.animateItem().testTag("turn-reaction"), size = 48.dp)
        }
      }
    }
    // Scrolled up while Hermes works, the working line is off screen: say so here, and come back down.
    androidx.compose.animation.AnimatedVisibility(
      visible = !stuck && listState.canScrollForward,
      enter = androidx.compose.animation.fadeIn() + androidx.compose.animation.scaleIn(),
      exit = androidx.compose.animation.fadeOut() + androidx.compose.animation.scaleOut(),
      modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp),
    ) {
      androidx.compose.material3.Surface(
        onClick = { stuck = true },
        shape = androidx.compose.foundation.shape.CircleShape,
        color = MaterialTheme.colorScheme.secondaryContainer,
        shadowElevation = 3.dp,
        modifier = Modifier.testTag("jump-latest"),
      ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
          if (transcript.running) {
            androidx.compose.material3.LoadingIndicator(Modifier.size(20.dp))
            Spacer(Modifier.size(8.dp))
            Text("${workingLabel(transcript)}…", style = MaterialTheme.typography.labelLarge, maxLines = 1)
          } else {
            Icon(painterResource(R.drawable.ic_expand_more), null, Modifier.size(18.dp))
            Spacer(Modifier.size(8.dp))
            Text("Latest", style = MaterialTheme.typography.labelLarge)
          }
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
  /** While Hermes works: send to wait behind the turn instead of steering it in; null offers only Steer. */
  onSendAfter: ((String) -> Unit)? = null,
  hint: String? = null,
  suggestion: String? = null,
  status: (@Composable () -> Unit)? = null,
  accessory: (@Composable () -> Unit)? = null,
  commands: List<SlashCommand> = emptyList(),
  prefill: String? = null,
  onPrefillUsed: () -> Unit = {},
  /** Put above the draft rather than in place of it. */
  quote: String? = null,
  initialText: String = "",
  /** Open dictation once, as soon as the mic is there (a new thread from the widget's mic). */
  dictateOnOpen: Boolean = false,
  attachments: List<Attachment> = emptyList(),
  /** Pick files for the next message (content:// URIs); null offers no attach button. */
  onAttach: ((List<String>) -> Unit)? = null,
  onRemoveAttachment: (String) -> Unit = {},
  /** Send a recorded voice note (bytes, extension); null offers dictation only. */
  onVoiceNote: ((ByteArray, String) -> Unit)? = null,
  transcribing: Boolean = false,
  /** Sending replaces one of the user's earlier messages; null when not editing. */
  onCancelEdit: (() -> Unit)? = null,
) {
  var text by rememberSaveable { mutableStateOf(initialText) }
  var recordingSince by remember { mutableStateOf<Long?>(null) }
  // Saved, so a rotation doesn't open dictation again.
  var dictatedOnOpen by rememberSaveable { mutableStateOf(false) }
  val canDictate = rememberCanDictate()
  val uploading = attachments.any { it.state == Attachment.State.Uploading }
  val withFiles = attachments.any { it.state == Attachment.State.Ready }
  LaunchedEffect(prefill) {
    if (prefill != null) {
      text = prefill
      onPrefillUsed()
    }
  }
  LaunchedEffect(quote) {
    if (quote != null) {
      text = quote + text.trimStart()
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
      AnimatedVisibility(onCancelEdit != null, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          modifier = Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, top = 4.dp).testTag("editing-banner"),
        ) {
          Icon(painterResource(R.drawable.ic_edit), null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
          Text(
            "  Editing · sending replaces it and everything after",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.weight(1f),
          )
          androidx.compose.material3.TextButton(onClick = {
            text = ""
            onCancelEdit?.invoke()
          }) { Text("Cancel") }
        }
      }
      AnimatedVisibility(recordingSince != null || transcribing, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
        VoiceStatus(recordingSince, transcribing)
      }
      AnimatedVisibility(action == ComposerAction.Steer, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 24.dp, end = 12.dp, top = 4.dp)) {
          Text(
            "Hermes reads this as it works, without stopping",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.weight(1f).testTag("steer-hint"),
          )
          if (onSendAfter != null && attachments.isEmpty()) {
            androidx.compose.material3.TextButton(
              onClick = {
                onSendAfter(text)
                text = ""
              },
              enabled = enabled && text.isNotBlank(),
              modifier = Modifier.testTag("composer-send-after"),
            ) { Text("Send after") }
          }
        }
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
          trailingIcon = if (enabled && (canDictate || onVoiceNote != null)) {
            {
              VoiceButton(
                canDictate = canDictate,
                onText = { heard -> text = if (text.isBlank()) heard else text.trimEnd() + " " + heard },
                onVoiceNote = onVoiceNote,
                busy = transcribing,
                onRecording = { recordingSince = if (it) System.currentTimeMillis() else null },
                dictateNow = dictateOnOpen && !dictatedOnOpen,
                onDictated = { dictatedOnOpen = true },
              )
            }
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
private suspend fun LazyListState.scrollToEnd(rows: Int) {
  if (rows > 0) scrollToItem(rows - 1, scrollOffset = 100_000)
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
 * The mic. A tap dictates: the system's speech recognizer, offline when it can be, puts what it
 * heard in the composer to check before sending, and no audio reaches Hermes. Holding it records a
 * voice note instead; letting go sends it to Hermes, whose own speech-to-text turns it into the
 * message (the hermes-android plugin).
 */
@Composable
private fun VoiceButton(
  canDictate: Boolean,
  onText: (String) -> Unit,
  onVoiceNote: ((ByteArray, String) -> Unit)?,
  busy: Boolean,
  onRecording: (Boolean) -> Unit,
  dictateNow: Boolean = false,
  onDictated: () -> Unit = {},
) {
  val context = androidx.compose.ui.platform.LocalContext.current
  val recorder = remember { io.github.rashkash103.hermes.capture.VoiceRecorder(context) }
  var recording by remember { mutableStateOf(false) }
  DisposableEffect(Unit) { onDispose { recorder.stop() } }
  val dictate = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
    result.data?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.takeIf { it.isNotBlank() }?.let(onText)
  }
  val askMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
  val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
  val tap = {
    if (canDictate) {
      dictate.launch(
        android.content.Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
          .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
          .putExtra(android.speech.RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
          .putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT, "Speak to Hermes"),
      )
    }
  }
  LaunchedEffect(dictateNow) {
    if (dictateNow && canDictate) {
      onDictated()
      tap()
    }
  }
  val holdable = onVoiceNote != null && !busy
  Box(
    contentAlignment = Alignment.Center,
    modifier = Modifier
      .size(48.dp)
      .clip(androidx.compose.foundation.shape.CircleShape)
      .background(if (recording) MaterialTheme.colorScheme.errorContainer else Color.Transparent)
      .semantics(mergeDescendants = true) {
        role = Role.Button
        contentDescription = if (holdable) "Dictate, or hold to record a voice note" else "Dictate"
        onClick(label = "Dictate") { tap(); true }
      }
      .pointerInput(holdable, canDictate) {
        // The Initial pass, consumed: the text field around the mic must not take the press for its
        // own long press (text selection), which would cancel the recording.
        awaitEachGesture {
          awaitFirstDown(pass = PointerEventPass.Initial).consume()
          val up = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) { awaitRelease() }
          if (up != null || !holdable) {
            if (up != null) tap() else awaitRelease()
            return@awaitEachGesture
          }
          if (androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
          ) {
            askMic.launch(android.Manifest.permission.RECORD_AUDIO)
            return@awaitEachGesture
          }
          if (!recorder.start()) return@awaitEachGesture
          haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
          recording = true
          onRecording(true)
          val released = awaitRelease()
          recording = false
          onRecording(false)
          val note = recorder.stop()
          if (released && note != null) onVoiceNote?.invoke(note, io.github.rashkash103.hermes.capture.VoiceRecorder.EXT)
        }
      }
      .testTag("composer-voice"),
  ) {
    if (busy) {
      LoadingIndicator(Modifier.size(28.dp))
    } else {
      Icon(
        painterResource(R.drawable.ic_mic),
        contentDescription = null,
        tint = if (recording) MaterialTheme.colorScheme.onErrorContainer else LocalContentColor.current,
      )
    }
  }
}

/** Above the composer while a voice note records or turns into text. */
@Composable
private fun VoiceStatus(since: Long?, transcribing: Boolean) {
  var now by remember { mutableStateOf(System.currentTimeMillis()) }
  LaunchedEffect(since) {
    while (since != null) {
      now = System.currentTimeMillis()
      kotlinx.coroutines.delay(250)
    }
  }
  val text = if (since != null) {
    val s = ((now - since) / 1000).coerceAtLeast(0)
    "Recording %d:%02d · let go to send".format(s / 60, s % 60)
  } else if (transcribing) {
    "Hermes is turning your voice note into text…"
  } else {
    ""
  }
  Text(
    text,
    style = MaterialTheme.typography.labelMedium,
    color = if (since != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
    modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 8.dp).testTag("voice-status"),
  )
}

/** Waits for every finger to lift, taking each event before the views under it see it. */
private suspend fun androidx.compose.ui.input.pointer.AwaitPointerEventScope.awaitRelease(): Boolean {
  while (true) {
    val event = awaitPointerEvent(PointerEventPass.Initial)
    event.changes.forEach { it.consume() }
    if (event.changes.none { it.pressed }) return true
  }
}


/** The row find is showing: a tonal wash behind it, a little wider than the row, fading in and out. */
@Composable
private fun Modifier.foundHighlight(on: Boolean): Modifier {
  val color by androidx.compose.animation.animateColorAsState(
    if (on) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0f),
    MaterialTheme.motionScheme.defaultEffectsSpec(),
    label = "found",
  )
  return this.drawBehind {
    if (color.alpha == 0f) return@drawBehind
    val dx = 8.dp.toPx()
    val dy = 6.dp.toPx()
    drawRoundRect(
      color,
      topLeft = androidx.compose.ui.geometry.Offset(-dx, -dy),
      size = androidx.compose.ui.geometry.Size(size.width + 2 * dx, size.height + 2 * dy),
      cornerRadius = androidx.compose.ui.geometry.CornerRadius(16.dp.toPx()),
    )
  }
}

/** The top bar while finding: the words, which match of how many, and older and newer. */
@Composable
internal fun FindBar(
  query: String,
  onQuery: (String) -> Unit,
  at: Int,
  count: Int,
  onOlder: () -> Unit,
  onNewer: () -> Unit,
  onClose: () -> Unit,
) {
  val focus = remember { androidx.compose.ui.focus.FocusRequester() }
  LaunchedEffect(Unit) { focus.requestFocus() }
  TopAppBar(
    navigationIcon = {
      IconButton(onClick = onClose, modifier = Modifier.testTag("find-close")) {
        Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = "Close find")
      }
    },
    title = {
      TextField(
        value = query,
        onValueChange = onQuery,
        placeholder = { Text("Find in thread") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search),
        keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { onOlder() }),
        colors = TextFieldDefaults.colors(
          focusedContainerColor = androidx.compose.ui.graphics.Color.Transparent,
          unfocusedContainerColor = androidx.compose.ui.graphics.Color.Transparent,
          focusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
          unfocusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
        ),
        modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("find-field"),
      )
    },
    actions = {
      if (query.isNotBlank()) {
        Text(
          if (count == 0) "None" else "${at + 1} of $count",
          style = MaterialTheme.typography.labelLarge,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          modifier = Modifier.padding(horizontal = 4.dp).testTag("find-count"),
        )
      }
      IconButton(onClick = onOlder, enabled = at > 0, modifier = Modifier.testTag("find-older")) {
        Icon(painterResource(R.drawable.ic_expand_less), contentDescription = "Earlier match")
      }
      IconButton(onClick = onNewer, enabled = at in 0 until count - 1, modifier = Modifier.testTag("find-newer")) {
        Icon(painterResource(R.drawable.ic_expand_more), contentDescription = "Later match")
      }
    },
  )
}

/** A thread's text is shared as text up to this many characters; longer, it's saved as a file. */
private const val MAX_SHARED_TEXT = 200_000

/** Export a thread as Markdown: share it as text, or save it as a file through the system picker. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun ExportSheet(transcript: Transcript, title: String, onDismiss: () -> Unit) {
  val context = androidx.compose.ui.platform.LocalContext.current
  var tools by rememberSaveable { mutableStateOf(false) }
  var note by remember { mutableStateOf<String?>(null) }
  val markdown = remember(transcript.items, tools) { ThreadExport.markdown(transcript, title, tools) }
  val save = androidx.activity.compose.rememberLauncherForActivityResult(
    androidx.activity.result.contract.ActivityResultContracts.CreateDocument("text/markdown"),
  ) { uri ->
    if (uri == null) return@rememberLauncherForActivityResult
    note = runCatching {
      context.contentResolver.openOutputStream(uri)?.use { it.write(markdown.toByteArray()) } ?: error("no stream")
    }.fold(onSuccess = { onDismiss(); null }, onFailure = { "Couldn't save it there" })
  }
  androidx.compose.material3.ModalBottomSheet(onDismissRequest = onDismiss, modifier = Modifier.testTag("export-sheet")) {
    ExportOptions(
      tools = tools,
      onTools = { tools = it },
      note = note,
      onSave = { save.launch(ThreadExport.fileName(title)) },
      onShare = {
        if (markdown.length > MAX_SHARED_TEXT) {
          note = "Too long to share as text. Save it to Files instead."
        } else {
          val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain")
            .putExtra(android.content.Intent.EXTRA_SUBJECT, title.ifBlank { "Hermes thread" })
            .putExtra(android.content.Intent.EXTRA_TEXT, markdown)
          context.startActivity(android.content.Intent.createChooser(send, "Share thread"))
          onDismiss()
        }
      },
    )
  }
}

/** The export sheet's content: whether to include tool calls, then save or share. */
@Composable
fun ExportOptions(tools: Boolean, onTools: (Boolean) -> Unit, note: String?, onSave: () -> Unit, onShare: () -> Unit) {
  Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
    Text("Export thread", style = MaterialTheme.typography.titleLarge)
    Text(
      "As Markdown: your messages and Hermes' replies, without its reasoning.",
      style = MaterialTheme.typography.bodyMedium,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
      Text("Include tool calls", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
      androidx.compose.material3.Switch(checked = tools, onCheckedChange = onTools, modifier = Modifier.testTag("export-tools"))
    }
    note?.let { io.github.rashkash103.hermes.ui.components.ErrorNote(it) }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
      androidx.compose.material3.OutlinedButton(
        onClick = onSave,
        shapes = androidx.compose.material3.ButtonDefaults.shapes(),
        modifier = Modifier.testTag("export-save"),
      ) { Text("Save to Files") }
      androidx.compose.material3.Button(
        onClick = onShare,
        shapes = androidx.compose.material3.ButtonDefaults.shapes(),
        modifier = Modifier.testTag("export-share"),
      ) {
        Icon(painterResource(R.drawable.ic_share), null, Modifier.size(androidx.compose.material3.ButtonDefaults.IconSize))
        androidx.compose.foundation.layout.Spacer(Modifier.size(androidx.compose.material3.ButtonDefaults.IconSpacing))
        Text("Share")
      }
    }
  }
}
