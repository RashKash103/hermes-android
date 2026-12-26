package io.github.rashkash103.hermes.ui.thread

import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filter
import io.github.rashkash103.hermes.data.RestoreOutcome
import io.github.rashkash103.hermes.data.Checkpoint
import io.github.rashkash103.hermes.data.CheckpointsState
import io.github.rashkash103.hermes.data.CheckpointRestorer
import io.github.rashkash103.hermes.data.TranscriptReducer
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.rashkash103.hermes.core.rpc.ConnectionState
import io.github.rashkash103.hermes.data.ApprovalOutcome
import io.github.rashkash103.hermes.data.Approvals
import io.github.rashkash103.hermes.data.TranscriptItem
import io.github.rashkash103.hermes.data.Folder
import io.github.rashkash103.hermes.data.ForegroundReporter
import io.github.rashkash103.hermes.data.ValueAnswers
import io.github.rashkash103.hermes.data.OutboxItem
import io.github.rashkash103.hermes.data.Outbox
import io.github.rashkash103.hermes.core.rpc.string
import io.github.rashkash103.hermes.core.rpc.RpcException
import io.github.rashkash103.hermes.data.FileTooLarge
import io.github.rashkash103.hermes.data.FileReader
import io.github.rashkash103.hermes.data.Attachments
import io.github.rashkash103.hermes.data.Attachment
import io.github.rashkash103.hermes.data.SlashCommand
import io.github.rashkash103.hermes.data.SlashCommands
import io.github.rashkash103.hermes.data.CommandOutcome
import io.github.rashkash103.hermes.push.RunBoard
import io.github.rashkash103.hermes.data.FolderRepository
import io.github.rashkash103.hermes.data.ModelChoice
import io.github.rashkash103.hermes.data.ModelOptions
import io.github.rashkash103.hermes.data.ModelSwitch
import io.github.rashkash103.hermes.data.ThreadRepository
import io.github.rashkash103.hermes.data.Transcript
import javax.inject.Inject
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import io.github.rashkash103.hermes.data.SettingsStore

/** The model picker's state. [busy] is true while a switch is in flight. */
data class ModelPickerState(
  val options: ModelOptions? = null,
  val confirm: ModelSwitch.NeedsConfirmation? = null,
  val busy: Boolean = false,
  /** Hermes is asking every provider for its models again. */
  val refreshing: Boolean = false,
)

/** An approval answered here: [choice] sent (or being sent), or why it wasn't. */
data class ApprovalAnswer(val choice: String?, val sending: Boolean = false, val error: String? = null)

/** The tracker floating over the composer, and whether the user pinned it. */
data class ProgressDockState(val tracker: io.github.rashkash103.hermes.data.Tracker, val pinned: Boolean)

/** Compressing a thread or starting it over: what the dialog with the turtle shows. */
sealed interface ThreadChore {
  data object Compressing : ThreadChore

  data class Compressed(val result: io.github.rashkash103.hermes.data.Compression) : ThreadChore

  data object Resetting : ThreadChore

  data object Reset : ThreadChore

  /** It didn't happen; [compress] says which it was. */
  data class Failed(val compress: Boolean, val message: String) : ThreadChore
}

data class ThreadUiState(
  val transcript: Transcript? = null,
  val connection: ConnectionState = ConnectionState.Idle,
  val error: String? = null,
  /** The Matrix DM: replies also post to the room, the user's own messages don't. */
  val isMain: Boolean = false,
  val models: ModelPickerState = ModelPickerState(),
  /** A short message about something the user just did, e.g. a model switch that failed. */
  val notice: String? = null,
  /** Hermes' folders, loaded when the user goes to move this thread. */
  val folders: List<Folder> = emptyList(),
  /** The folder this new thread was just filed in, for a note with Undo. */
  val filed: Folder? = null,
  /** Answers given to approvals on this screen, by prompt id. */
  val approvals: Map<String, ApprovalAnswer> = emptyMap(),
  /** The slash command palette: the app's own commands, then Hermes' and its skills. */
  val commands: List<SlashCommand> = SlashCommands.APP,
  /** Text a command asked to put in the composer, once. */
  val prefill: String? = null,
  /** A passage to quote above whatever is in the composer, once. */
  val quote: String? = null,
  /** Files on their way into the next message. */
  val attachments: List<Attachment> = emptyList(),
  /** This thread's messages in the outbox, oldest first. */
  val outbox: List<OutboxItem> = emptyList(),
  /** A voice note is being turned into text. */
  val transcribing: Boolean = false,
  /** The user message being edited in the composer, by stored row. */
  val editing: Long? = null,
  /** A branch was made: the screen opens this thread once, then calls branchOpened. */
  val branchedTo: String? = null,
  /** The checkpoints sheet, when open. */
  val checkpoints: CheckpointsState? = null,
  /** The context sheet, when open. */
  val context: io.github.rashkash103.hermes.data.ContextState? = null,
  /** Compressing the thread or starting it over, with the turtle, until the user closes it. */
  val chore: ThreadChore? = null,
  /** A temporary thread: nothing saved from it, deleted once the user leaves it (docs/temporary.md). */
  val temporary: Boolean = false,
) {
  /** A new thread with nothing said yet can still be made temporary. */
  val canBeTemporary: Boolean get() = transcript != null && !transcript.cached && transcript.items.isEmpty() && !transcript.running && !isMain
  val canSend: Boolean get() = transcript != null && !transcript.cached && connection == ConnectionState.Connected

  /** Offline in a thread that's already open: a message goes to the outbox. */
  val canQueue: Boolean get() = transcript != null && connection != ConnectionState.Connected

  /** The picker shows only when Hermes has more than one model to offer. */
  val canPickModel: Boolean get() = models.options?.hasChoice == true && transcript?.model != null
}

@OptIn(kotlinx.coroutines.FlowPreview::class)
@HiltViewModel
class ThreadViewModel @Inject constructor(
  private val repository: ThreadRepository,
  private val folderRepository: FolderRepository? = null,
  private val settings: SettingsStore? = null,
  private val approvalSender: Approvals? = null,
  private val foreground: ForegroundReporter? = null,
  private val runs: RunBoard? = null,
  private val valueSender: ValueAnswers? = null,
  private val files: FileReader? = null,
  private val outbox: Outbox? = null,
  private val restorer: CheckpointRestorer? = null,
  private val pins: io.github.rashkash103.hermes.data.PinRepository? = null,
  private val stars: io.github.rashkash103.hermes.data.StarredModels? = null,
  private val progress: io.github.rashkash103.hermes.data.ProgressRepository? = null,
  private val chatImages: io.github.rashkash103.hermes.data.ChatImages? = null,
  /** A voice call with Hermes on this thread. */
  val calls: io.github.rashkash103.hermes.voice.CallManager? = null,
) : ViewModel() {
  /** Trackers the user put away for now, by ref, with the status they had: back when it changes. */
  private val putAway = MutableStateFlow<Map<String, io.github.rashkash103.hermes.data.Tracker.Status>>(emptyMap())

  /** The tracker over the composer: this thread's newest that is shown and not concluded. */
  @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
  val tracker: StateFlow<ProgressDockState?> = repository.transcript.map { it?.sessionId }.distinctUntilChanged()
    .flatMapLatest { id -> if (id == null || progress == null) kotlinx.coroutines.flow.flowOf(emptyList()) else progress.watchThread(id) }
    .combine(putAway) { list, away -> list.firstOrNull { !it.hidden && !it.status.concluded && away[it.ref] != it.status } }
    .combine(progress?.pins ?: MutableStateFlow(emptyList())) { t, pins -> t?.let { ProgressDockState(it, pins.any { p -> p.ref == it.ref }) } }
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

  /** Pins a tracker to the thread list and (on each of the user's phones) the lock screen, or unpins it. */
  fun pinTracker(t: io.github.rashkash103.hermes.data.Tracker, pinned: Boolean) {
    val p = progress ?: return
    viewModelScope.launch { p.setPinned(t.ref, t.sessionId ?: repository.transcript.value?.sessionId, pinned)?.let { notice.value = it } }
  }

  /** Puts the tracker away until its status changes. */
  fun hideTracker(t: io.github.rashkash103.hermes.data.Tracker) {
    putAway.value = putAway.value + (t.ref to t.status)
  }

  /** The models starred on any of the user's phones ("provider/model"), first in the picker. */
  val starred: StateFlow<Set<String>> = stars?.starred ?: MutableStateFlow(emptySet())

  fun toggleStar(model: ModelChoice) {
    val s = stars ?: return
    viewModelScope.launch { s.toggle(io.github.rashkash103.hermes.data.StarredModels.key(model))?.let { notice.value = it } }
  }

  /** The pin refs of this thread's pinned artifacts, for the viewer's pin button. */
  val pinned: StateFlow<Set<String>> = (pins?.pins ?: MutableStateFlow(emptyList()))
    .combine(repository.transcript.map { it?.sessionId }.distinctUntilChanged()) { list, id ->
      // A tool artifact is pinned whichever thread pinned it; a fenced block only in its own.
      list.filter { it.pin.thread == id || it.artifact?.id != null }.map { it.pin.ref }.toSet()
    }
    .stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.WhileSubscribed(5_000), emptySet())

  /** Pins or unpins an artifact of this thread. */
  fun togglePin(artifact: io.github.rashkash103.hermes.ui.artifacts.Artifact) {
    val p = pins ?: return
    val thread = repository.transcript.value?.sessionId ?: return
    viewModelScope.launch {
      val ref = io.github.rashkash103.hermes.data.PinRepository.refOf(artifact.pinId)
      val existing = p.pins.value.firstOrNull { it.pin.ref == ref && (it.pin.thread == thread || artifact.id != null) }
      val failure = if (existing != null) p.unpin(existing.pin.key) else p.pin(thread, artifact)
      failure?.let { notice.value = it }
    }
  }

  private val onScreen = MutableStateFlow(false)
  private var reported: String? = null
  private var live: String? = null
  private val approvals = MutableStateFlow<Map<String, ApprovalAnswer>>(emptyMap())
  private val filed = MutableStateFlow<Folder?>(null)

  /** True for a new thread until its first message goes out; that message decides its folder. */
  private var unsent = false
  private val folders = MutableStateFlow<List<Folder>>(emptyList())
  private var folderId: String? = null
  /** Main's session id: from the list that opened this thread, else as last remembered, so a thread
   *  opened from a notification is called Main from the start. */
  private val mainSession = MutableStateFlow<String?>(null)
  private val openedId = MutableStateFlow<String?>(null)
  private val rememberedMain = MutableStateFlow<String?>(null)
  private val models = MutableStateFlow(ModelPickerState())
  private val notice = MutableStateFlow<String?>(null)
  private val commands = MutableStateFlow(SlashCommands.APP)
  private val prefill = MutableStateFlow<String?>(null)
  private val quote = MutableStateFlow<String?>(null)
  private val attachments = MutableStateFlow<List<Attachment>>(emptyList())
  private val transcribing = MutableStateFlow(false)
  private val editing = MutableStateFlow<Long?>(null)
  private val branchedTo = MutableStateFlow<String?>(null)
  private val checkpoints = MutableStateFlow<CheckpointsState?>(null)
  private val context = MutableStateFlow<io.github.rashkash103.hermes.data.ContextState?>(null)
  private val chore = MutableStateFlow<ThreadChore?>(null)

  val state: StateFlow<ThreadUiState> =
    combine(
      combine(repository.transcript, repository.connection, repository.error, notice, approvals) { t, c, e, n, a ->
        ThreadUiState(t, c, e, notice = n, approvals = a)
      },
      combine(mainSession, rememberedMain, openedId) { listed, remembered, opened -> Triple(listed ?: remembered, opened, Unit) },
      models,
      folders,
      filed,
    ) { s, (main, opened), m, f, done ->
      s.copy(isMain = main != null && (s.transcript?.sessionId ?: opened) == main, models = m, folders = f, filed = done)
    }
      .combine(combine(commands, prefill, attachments) { c, p, a -> Triple(c, p, a) }) { s, (c, p, a) ->
        s.copy(commands = c, prefill = p, attachments = a)
      }
      .combine(quote) { s, q -> s.copy(quote = q) }
      .combine(outbox?.items ?: kotlinx.coroutines.flow.flowOf(emptyList())) { s, queued ->
        s.copy(outbox = queued.filter { it.sessionId == s.transcript?.sessionId })
      }
      .combine(transcribing) { s, t -> s.copy(transcribing = t) }
      .combine(combine(editing, branchedTo) { e, b -> e to b }) { s, (e, b) -> s.copy(editing = e, branchedTo = b) }
      .combine(combine(checkpoints, context) { c, x -> c to x }) { s, (c, x) -> s.copy(checkpoints = c, context = x) }
      .combine(chore) { s, c -> s.copy(chore = c) }
      .combine(repository.temporary) { s, t -> s.copy(temporary = t != null && t == s.transcript?.sessionId) }
      .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ThreadUiState())

  private var started = false

  init {
    progress?.let { p -> viewModelScope.launch { p.loadPins() } }
    // Pinned artifacts follow their newest version as the thread changes.
    pins?.let { p ->
      viewModelScope.launch {
        p.load()
        repository.transcript.filterNotNull().filter { !it.running && !it.cached }.debounce(1_000).collect { t -> p.remember(t.sessionId, t.items) }
      }
    }
    // The bridge is back: send the outbox now rather than after the worker's backoff.
    outbox?.let { box -> viewModelScope.launch { repository.connection.collect { if (it == ConnectionState.Connected) box.kick() } } }
    // Reload the catalog when a thread opens, after a reconnect, and when Hermes says it changed.
    val opened = combine(repository.transcript.map { t -> t?.takeUnless { it.cached }?.sessionId }, repository.connection) { id, c ->
      id.takeIf { c == ConnectionState.Connected }
    }.distinctUntilChanged()
    viewModelScope.launch {
      merge(opened.map { }, repository.modelCatalogChanged).collect { loadModels() }
    }
    // Hermes runs commands only in its own threads, not the Matrix chat (session_commands.py:549).
    viewModelScope.launch {
      merge(opened.map { }, repository.commandCatalogChanged).collect {
        if (repository.transcript.value?.sessionId != (mainSession.value ?: rememberedMain.value)) {
          repository.commandCatalog()?.let { commands.value = it }
        }
      }
    }
    // While the thread is on screen, the bridge sends this phone no push for it.
    viewModelScope.launch {
      combine(onScreen, repository.transcript.map { it?.sessionId }) { on, id -> id.takeIf { on } }
        .distinctUntilChanged()
        .collect { id ->
          if (id != null) foreground?.show(id) else foreground?.hide(reported)
          reported = id
        }
    }
    // Read: the thread is on screen, up to date and its turn over, so what the shade says is old news.
    viewModelScope.launch {
      combine(onScreen, repository.transcript) { on, t -> t?.takeIf { on && !it.cached && !it.running }?.sessionId }
        .distinctUntilChanged().filterNotNull().collect { runs?.read(it) }
    }
    // Read in Hermes too, once it settles: opened, or a turn over while it's on screen.
    viewModelScope.launch {
      combine(onScreen, repository.transcript) { on, t -> t?.takeIf { on && !it.cached && !it.running }?.let { it.sessionId to it.items.size } }
        .distinctUntilChanged().filterNotNull().debounce(MARK_READ_AFTER).collect { repository.markRead() }
    }
    // Leaving a thread while Hermes works on it: a live notification follows the run until it ends
    // (the run's push clears it) or the thread is back on screen.
    viewModelScope.launch {
      var since = 0L
      var seen = false
      combine(onScreen, repository.transcript.map { t -> t?.let { Run(it.sessionId, it.title, it.running) } }.distinctUntilChanged()) { on, r -> on to r }
        .collect { (on, r) ->
          if (r == null) return@collect
          live = r.sessionId
          if (r.running && since == 0L) since = System.currentTimeMillis()
          if (!r.running) since = 0L
          seen = seen || on
          val main = r.sessionId == (mainSession.value ?: rememberedMain.value)
          if (seen && !on && r.running) runs?.working(r.sessionId, if (main) "Main" else r.title, since) else runs?.notWorking(r.sessionId)
        }
    }
  }

  private data class Run(val sessionId: String, val title: String?, val running: Boolean)

  /** The screen is resumed ([on]) or paused, the app going to the background included. */
  fun setOnScreen(on: Boolean) {
    onScreen.value = on
  }

  /** Makes this new thread temporary, before anything is said in it. */
  fun makeTemporary() {
    viewModelScope.launch { repository.makeTemporary() }
  }

  override fun onCleared() {
    // Back to the list: a temporary thread goes.
    repository.leaveTemporary()
    // Back to the list inside the app: the list shows the run, so no notification.
    live?.let { runs?.notWorking(it) }
    foreground?.hide(reported)
    super.onCleared()
  }

  private suspend fun loadModels() {
    if (repository.transcript.value == null) return
    val options = repository.modelOptions() ?: return
    models.value = models.value.copy(options = options)
    stars?.load()
    addEndpointPrices()
  }

  /** Prices custom endpoints' models from their own /models, once the picker has them. */
  private fun addEndpointPrices() {
    if (models.value.options?.providers.orEmpty().none { it.models.any { m -> m.price == null } }) return
    viewModelScope.launch {
      val prices = repository.endpointPrices()
      if (prices.byModel.isEmpty() && prices.typed.isEmpty()) return@launch
      models.value.options?.let { models.value = models.value.copy(options = it.withPrices(prices)) }
    }
  }

  /** Has Hermes ask every provider, custom endpoints included, for its models again. */
  fun refreshModels() {
    if (models.value.refreshing) return
    models.value = models.value.copy(refreshing = true)
    viewModelScope.launch {
      val options = try {
        repository.modelOptions(refresh = true)
      } finally {
        models.value = models.value.copy(refreshing = false)
      }
      if (options != null) {
        models.value = models.value.copy(options = options)
        addEndpointPrices()
      }
    }
  }

  /** Opens [sessionId], or a new thread when null. Only the first call counts, so a rotation doesn't reopen it. */
  fun start(sessionId: String?, isMain: Boolean, folderId: String? = null) {
    if (started) return
    started = true
    if (isMain) mainSession.value = sessionId
    openedId.value = sessionId
    if (!isMain && sessionId != null) settings?.let { s -> viewModelScope.launch { rememberedMain.value = s.mainSessionId.first() } }
    this.folderId = folderId
    unsent = sessionId == null
    repository.open(sessionId, folderId)
  }

  /** Answers [item] with [choice], once the user confirms with biometrics; [include]: a job card's kept jobs. */
  fun approve(item: TranscriptItem.Approval, choice: String, include: List<Int>? = null) {
    val sender = approvalSender ?: return
    val sessionId = repository.transcript.value?.sessionId ?: return
    if (approvals.value[item.promptId]?.sending == true) return
    approvals.update { it + (item.promptId to ApprovalAnswer(choice, sending = true)) }
    viewModelScope.launch {
      val outcome = sender.answer(sessionId, item, choice, include)
      approvals.update { m ->
        when (outcome) {
          ApprovalOutcome.Sent -> m + (item.promptId to ApprovalAnswer(choice))
          ApprovalOutcome.Cancelled -> m - item.promptId
          ApprovalOutcome.AlreadySettled -> m + (item.promptId to ApprovalAnswer(null, error = "It was already answered, or it timed out."))
          is ApprovalOutcome.Failed -> m + (item.promptId to ApprovalAnswer(null, error = outcome.message))
        }
      }
    }
  }

  /**
   * Answers a sudo or secret request: [value], once biometrics unlock the approval key, or a skip
   * with null. Answers share the approvals map, by request id ("send" or "skip").
   */
  fun answerValue(item: TranscriptItem.ValueRequest, value: String?) {
    val sender = valueSender ?: return
    val sessionId = repository.transcript.value?.sessionId ?: return
    if (approvals.value[item.requestId]?.sending == true) return
    val choice = if (value == null) "skip" else "send"
    approvals.update { it + (item.requestId to ApprovalAnswer(choice, sending = true)) }
    viewModelScope.launch {
      val outcome = if (value == null) sender.skip(sessionId, item) else sender.send(sessionId, item, value)
      approvals.update { m ->
        when (outcome) {
          ApprovalOutcome.Sent -> m + (item.requestId to ApprovalAnswer(choice))
          ApprovalOutcome.Cancelled -> m - item.requestId
          ApprovalOutcome.AlreadySettled -> m + (item.requestId to ApprovalAnswer(null, error = "It was already answered, or it timed out."))
          is ApprovalOutcome.Failed -> m + (item.requestId to ApprovalAnswer(null, error = outcome.message))
        }
      }
    }
  }

  /** Loads the folders for the move sheet. */
  fun loadFolders() {
    val repo = folderRepository ?: return
    viewModelScope.launch { runCatching { repo.list() }.onSuccess { folders.value = it } }
  }

  /** Files this thread in [id], or in no folder with null. */
  /** Renames this thread; the title shows once Hermes keeps it. */
  fun rename(title: String) {
    viewModelScope.launch { repository.rename(title)?.let { notice.value = it } }
  }

  /** Has Hermes compress this thread's history; [chore] follows it, with the sizes before and after. */
  fun compress() {
    if (chore.value is ThreadChore.Compressing || chore.value is ThreadChore.Resetting) return
    chore.value = ThreadChore.Compressing
    viewModelScope.launch {
      chore.value = repository.compress().fold(
        { ThreadChore.Compressed(it) },
        { ThreadChore.Failed(compress = true, message = it.message ?: "Hermes couldn't compress this thread.") },
      )
    }
  }

  /** Starts this thread over: Hermes keeps the thread and gives it a fresh conversation. */
  fun reset() {
    if (chore.value is ThreadChore.Compressing || chore.value is ThreadChore.Resetting) return
    chore.value = ThreadChore.Resetting
    viewModelScope.launch {
      chore.value = repository.reset()?.let { ThreadChore.Failed(compress = false, message = it) } ?: ThreadChore.Reset
    }
  }

  /** Closes the compress or reset dialog once it's over. */
  fun closeChore() {
    val c = chore.value
    if (c !is ThreadChore.Compressing && c !is ThreadChore.Resetting) chore.value = null
  }

  fun moveToFolder(id: String?) {
    viewModelScope.launch {
      val failed = repository.moveToFolder(id)
      if (failed == null) folderId = id
      val name = folders.value.firstOrNull { it.id == id }?.name
      notice.value = failed ?: if (name != null) "Moved to $name" else "Took it out of its folder"
    }
  }

  /** Makes a folder and files this thread in it. */
  fun createFolderAndMove(name: String, color: String?) {
    val repo = folderRepository ?: return
    viewModelScope.launch {
      try {
        val f = repo.create(name, color)
        folders.value = folders.value + f
        moveToFolder(f.id)
      } catch (e: Exception) {
        if (e is kotlinx.coroutines.CancellationException) throw e
        notice.value = "Couldn't make the folder."
      }
    }
  }

  /**
   * Sends what the user typed: a slash command runs; while Hermes works, words steer the run;
   * otherwise it is a message.
   */
  fun send(text: String) {
    editing.value?.let { rowId ->
      if (text.isBlank()) return
      editing.value = null
      rewind(rowId, text.trim())
      return
    }
    if (repository.connection.value != ConnectionState.Connected) {
      queue(text)
      return
    }
    val files = attachments.value
    if (files.any { it.state == Attachment.State.Uploading }) return
    if (files.any { it.state == Attachment.State.Ready } && repository.transcript.value?.running != true &&
      SlashCommands.parse(text.trim()) == null
    ) {
      val message = Attachments.message(text, files)
      attachments.value = emptyList()
      val first = unsent
      unsent = false
      val pictures = files.filter { it.state == Attachment.State.Ready }.mapNotNull { it.local }
      // A picture says itself: Hermes' "[User attached image: …]" lines needn't show.
      val display = text.trim().ifEmpty { if (pictures.isNotEmpty() && files.all { it.local != null || it.state != Attachment.State.Ready }) "" else message }
      repository.submit(message, display = display, images = pictures)
      if (first && folderId == null && mainSession.value == null && text.isNotBlank()) fileNewThread(text.trim())
      return
    }
    if (text.isBlank()) return
    val message = text.trim()
    if (SlashCommands.parse(message) != null) {
      runCommand(message)
      return
    }
    if (repository.transcript.value?.running == true) {
      repository.steer(message)
      return
    }
    val first = unsent
    unsent = false
    repository.submit(message)
    if (first && folderId == null && mainSession.value == null) fileNewThread(message)
  }

  /** A loop from the loop sheet: its /loop command, through the proxy's check like any other. */
  fun startLoop(command: String) {
    if (SlashCommands.parse(command)?.first?.let(SlashCommands::key) == "loop") runCommand(command)
  }

  private fun runCommand(text: String) {
    when (SlashCommands.parse(text)?.first?.let(SlashCommands::key)) {
      "stop" -> stop()
      "btw" -> {
        val question = SlashCommands.parse(text)?.second.orEmpty()
        if (question.isBlank()) {
          notice.value = "Write your question after /btw"
        } else {
          viewModelScope.launch { repository.btw(question).onFailure { notice.value = it.message ?: "Couldn't ask that" } }
        }
      }
      // /new and /model are the screen's: it opens a thread or the picker before calling here.
      "new", "model" -> Unit
      else -> viewModelScope.launch {
        val outcome = repository.runCommand(text)
        if (outcome is CommandOutcome.Prefill) prefill.value = outcome.text
      }
    }
  }

  /** Offline: a plain message for an open thread goes to the outbox; anything else waits. */
  private fun queue(text: String) {
    val message = text.trim()
    val sessionId = repository.transcript.value?.sessionId
    val box = outbox
    notice.value = when {
      message.isEmpty() -> return
      box == null || sessionId == null -> "You're offline. Try again once Hermes is back."
      SlashCommands.parse(message) != null -> "Commands need Hermes online. Try again once it's back."
      attachments.value.isNotEmpty() -> "Files need Hermes online. Try again once it's back."
      !Outbox.fits(message) -> "That's too long to send offline."
      else -> {
        viewModelScope.launch { box.add(sessionId, message) }
        return
      }
    }
  }

  /** A voice note recorded on the phone: Hermes turns it into text, which goes as a message. */
  fun voiceNote(audio: ByteArray, ext: String) {
    if (transcribing.value) return
    transcribing.value = true
    viewModelScope.launch {
      try {
        val text = repository.transcribe(audio, ext).trim()
        if (text.isEmpty()) notice.value = "Hermes didn't hear any words." else send(text)
      } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
      } catch (e: RpcException) {
        notice.value = e.describe()
      } catch (e: Exception) {
        notice.value = e.message ?: "Couldn't send the voice note."
      } finally {
        transcribing.value = false
      }
    }
  }

  /** Puts one of the user's messages back in the composer; sending replaces it and what followed. */
  fun startEdit(item: TranscriptItem.User) {
    val rowId = item.rowId ?: return
    editing.value = rowId
    prefill.value = item.text
  }

  fun cancelEdit() {
    editing.value = null
  }

  /** Asks again: the turn's own message, sent in its place, so Hermes writes a new reply. */
  fun regenerate(replyKey: String) {
    val t = repository.transcript.value ?: return
    val prompt = TranscriptReducer.turnPrompt(t, replyKey) ?: return
    val rowId = prompt.rowId ?: run {
      notice.value = "That message can't be changed yet."
      return
    }
    rewind(rowId, prompt.text)
  }

  /** Reads the thread again: a reply may have come while the phone was away. */
  fun checkReply() {
    viewModelScope.launch {
      repository.reload()
      val t = repository.transcript.value ?: return@launch
      if (io.github.rashkash103.hermes.ui.components.unanswered(t.items, t.running) != null) notice.value = "Still no reply. Send it again, or edit it."
    }
  }

  /** Sends a message that got no reply again, in its own place rather than as a copy. */
  fun resend(item: TranscriptItem.User) {
    val rowId = item.rowId ?: return
    rewind(rowId, item.text)
  }

  private fun rewind(rowId: Long, text: String) {
    viewModelScope.launch { repository.rewind(rowId, text)?.let { notice.value = it } }
  }

  /** A new thread with this one's history through [item], opened once it exists. */
  fun branch(item: TranscriptItem.Assistant) {
    viewModelScope.launch {
      repository.branch(item.rowId).fold(
        onSuccess = { branchedTo.value = it },
        onFailure = { notice.value = it.message ?: "Couldn't branch the thread." },
      )
    }
  }

  fun branchOpened() {
    branchedTo.value = null
  }

  /** A goal, loop or heartbeat action from its sheet. */
  fun control(action: String) {
    viewModelScope.launch { repository.control(action)?.let { notice.value = it } }
  }

  /** A subgoal typed in the goal's sheet. */
  fun addSubgoal(text: String, goal: io.github.rashkash103.hermes.data.Goal) {
    if (text.isBlank()) return
    viewModelScope.launch { repository.addSubgoal(text, goal)?.let { notice.value = it } }
  }

  fun openCheckpoints() {
    checkpoints.value = CheckpointsState()
    viewModelScope.launch {
      repository.checkpoints().fold(
        onSuccess = { (enabled, list) -> checkpoints.update { it?.copy(loading = false, enabled = enabled, list = list) } },
        onFailure = { e -> checkpoints.update { it?.copy(loading = false, error = e.message) } },
      )
    }
  }

  fun openContext() {
    context.value = io.github.rashkash103.hermes.data.ContextState()
    viewModelScope.launch {
      repository.contextBreakdown().fold(
        onSuccess = { b -> context.update { it?.copy(loading = false, breakdown = b) } },
        onFailure = { e -> context.update { it?.copy(loading = false, error = e.message) } },
      )
    }
  }

  fun closeContext() {
    context.value = null
  }

  fun closeCheckpoints() {
    checkpoints.value = null
  }

  fun checkpointDiff(hash: String) {
    if (checkpoints.value?.diffs?.containsKey(hash) != false) return
    viewModelScope.launch {
      repository.checkpointDiff(hash).fold(
        onSuccess = { d -> checkpoints.update { it?.copy(diffs = it.diffs + (hash to d)) } },
        onFailure = { e -> checkpoints.update { it?.copy(error = e.message) } },
      )
    }
  }

  /** Restores a checkpoint, behind biometrics; the thread is read again since it may lose a turn. */
  fun restore(checkpoint: Checkpoint) {
    val sender = restorer ?: return
    val sessionId = repository.transcript.value?.sessionId ?: return
    checkpoints.update { it?.copy(restoring = checkpoint.hash, error = null) }
    viewModelScope.launch {
      when (val outcome = sender.restore(sessionId, checkpoint)) {
        is RestoreOutcome.Restored -> {
          checkpoints.value = null
          repository.reload()
          notice.value = if (outcome.turnsUndone > 0) "Restored. Hermes undid the last turn with it." else "Restored the files."
        }
        RestoreOutcome.Cancelled -> checkpoints.update { it?.copy(restoring = null) }
        is RestoreOutcome.Failed -> checkpoints.update { it?.copy(restoring = null, error = outcome.message) }
      }
    }
  }

  fun refreshProcesses() {
    viewModelScope.launch { repository.refreshProcesses() }
  }

  /** Stops one background process from the processes sheet. */
  fun killProcess(id: String) {
    viewModelScope.launch {
      try {
        repository.killProcess(id)
      } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
      } catch (e: RpcException) {
        notice.value = e.describe()
      } catch (e: Exception) {
        notice.value = "Not connected; the process wasn't stopped."
      }
    }
  }

  /** Stops one running subagent from its row in the thread. */
  fun stopSubagent(agent: io.github.rashkash103.hermes.data.Subagent) {
    viewModelScope.launch {
      try {
        repository.stopSubagent(agent.id)
      } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
      } catch (e: RpcException) {
        notice.value = e.describe()
      } catch (e: Exception) {
        notice.value = "Not connected; the subagent wasn't stopped."
      }
    }
  }

  /** A refused outbox message: send it again, or drop it. */
  /** Sends [text] to wait behind the running turn instead of steering it in (Hermes 1.1's queue). */
  fun sendAfter(text: String) {
    val message = text.trim()
    if (message.isEmpty() || SlashCommands.parse(message) != null) return
    if (repository.transcript.value?.running != true) {
      send(message)
      return
    }
    repository.submit(message, waiting = true)
  }

  /** A waiting message: steered into the running turn now, or taken back. */
  fun waiting(key: String, steer: Boolean) {
    val item = repository.transcript.value?.items?.firstOrNull { it.key == key } as? TranscriptItem.User ?: return
    viewModelScope.launch {
      (if (steer) repository.steerWaiting(item) else repository.withdraw(item))?.let { notice.value = it }
    }
  }

  fun queued(key: String, retry: Boolean) {
    val box = outbox ?: return
    val id = key.removePrefix(QUEUED_KEY)
    viewModelScope.launch { if (retry) box.retry(id) else box.drop(id) }
  }

  /** Reads and queues each picked or shared file (content:// URIs) for the next message. */
  fun attach(uris: List<String>) {
    val reader = files ?: return
    for (uri in uris) {
      val id = "att-" + java.util.UUID.randomUUID()
      attachments.update { it + Attachment(id, uri.substringAfterLast('/').take(40), image = false) }
      viewModelScope.launch {
        fun set(f: (Attachment) -> Attachment) = attachments.update { list -> list.map { if (it.id == id) f(it) else it } }
        try {
          val file = reader.read(uri)
          set { it.copy(name = file.name, image = file.mime.startsWith("image/")) }
          // A new thread's session may still be on its way.
          withTimeoutOrNull(OPEN_WAIT_MS) { repository.transcript.filterNotNull().first() }
          val reply = repository.attach(file)
          val local = if (file.mime.startsWith("image/")) runCatching { chatImages?.keep(file.bytes) }.getOrNull() else null
          set {
            it.copy(
              local = local,
              state = Attachment.State.Ready,
              path = reply.string("path").takeIf { reply.string("ref_text") == null },
              ref = reply.string("ref_text"),
              note = reply.string("text"),
            )
          }
        } catch (e: kotlinx.coroutines.CancellationException) {
          throw e
        } catch (e: Exception) {
          val why = when (e) {
            is RpcException -> e.describe()
            is FileTooLarge -> e.message
            else -> "Couldn't attach it."
          }
          set { it.copy(state = Attachment.State.Failed, error = why) }
        }
      }
    }
  }

  /** Drops an attachment, and takes it out of Hermes' queue if it got there. */
  fun removeAttachment(id: String) {
    val gone = attachments.value.firstOrNull { it.id == id } ?: return
    attachments.update { list -> list.filterNot { it.id == id } }
    val path = gone.path ?: return
    viewModelScope.launch { runCatching { repository.detach(path) } }
  }

  /** Starts a message quoting a passage of a reply. */
  fun askAbout(text: String) {
    quote.value = text
  }

  fun prefillUsed() {
    prefill.value = null
    quote.value = null
  }

  /**
   * Files a new thread started outside any folder: Hermes picks from the user's folders by its
   * first message, and the app moves it (Hermes' own desktop_project tool only files into folders
   * tied to a directory, which the app's aren't). Off in settings, or with no folders, it does nothing.
   */
  private fun fileNewThread(message: String) {
    val repo = folderRepository ?: return
    viewModelScope.launch {
      if (settings?.autoFile?.first() == false) return@launch
      val sessionId = withTimeoutOrNull(FILE_WAIT_MS) {
        repository.transcript.map { it?.sessionId }.filterNotNull().first()
      } ?: return@launch
      val list = runCatching { repo.list() }.getOrNull().orEmpty()
      if (list.isEmpty()) return@launch
      folders.value = list
      val pick = repo.suggest(sessionId, message, list) ?: return@launch
      // The user may have moved on, or filed it themselves, while Hermes was choosing.
      if (repository.transcript.value?.sessionId != sessionId || folderId != null) return@launch
      if (repository.moveToFolder(pick.id) == null) {
        folderId = pick.id
        filed.value = pick
      }
    }
  }

  /** Takes a thread Hermes just filed back out of its folder. */
  fun undoFiling() {
    filed.value = null
    folderId = null
    viewModelScope.launch { repository.moveToFolder(null)?.let { notice.value = it } }
  }

  fun filedShown() {
    filed.value = null
  }

  fun stop() = repository.interrupt()

  fun answer(promptId: String, generation: Long, answer: String) = repository.answerQuestion(promptId, generation, answer)

  /** A new thread, in the folder this one was started in. */
  fun newThread() {
    unsent = true
    repository.open(null, folderId)
  }

  fun dismissError() = repository.clearError()

  fun dismissNotice() {
    notice.value = null
  }

  fun pickModel(choice: ModelChoice) = switch(choice.id, choice.provider, confirm = null)

  /** The user accepted Hermes' warning: resend with its token. */
  fun confirmModel() {
    val c = models.value.confirm ?: return
    switch(c.model, c.provider, c.token)
  }

  fun cancelModelConfirm() {
    models.value = models.value.copy(confirm = null)
  }

  private fun switch(model: String, provider: String, confirm: String?) {
    if (models.value.busy) return
    models.value = models.value.copy(busy = true, confirm = null)
    viewModelScope.launch {
      when (val r = repository.switchModel(model, provider, confirm)) {
        ModelSwitch.Applied -> models.value = models.value.copy(busy = false)
        is ModelSwitch.NeedsConfirmation -> models.value = models.value.copy(busy = false, confirm = r)
        is ModelSwitch.Failed -> {
          models.value = models.value.copy(busy = false)
          notice.value = r.message
        }
      }
    }
  }

  /** Switches to a model a failure card suggested; the provider is the current one when Hermes didn't name one. */
  fun switchTo(model: String, provider: String?) {
    val p = provider ?: repository.transcript.value?.model?.provider ?: return
    switch(model, p, confirm = null)
  }

  fun respondConnection(opId: String, skip: List<String>, finish: Boolean) = repository.respondConnection(opId, skip, finish)

  fun dismissNotification(key: String) = repository.dismissNotification(key)

  fun revealed() = repository.revealed()

  /** Sets this thread's thinking level; null goes back to Hermes' default. */
  fun setEffort(effort: String?) {
    viewModelScope.launch { repository.setReasoningEffort(effort)?.let { notice.value = it } }
  }
}

/** How long a new thread's first message may take to get a session before filing gives up. */
private const val FILE_WAIT_MS = 30_000L

/** How long an attachment waits for a new thread to open before trying anyway. */
private const val OPEN_WAIT_MS = 15_000L

/** How long an open thread sits still before it is marked read in Hermes. */
private const val MARK_READ_AFTER = 1_500L

/** The transcript key of an outbox message's bubble. */
internal const val QUEUED_KEY = "outbox-"
