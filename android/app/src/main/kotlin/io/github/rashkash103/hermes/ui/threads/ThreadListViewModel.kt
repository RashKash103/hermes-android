package io.github.rashkash103.hermes.ui.threads

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.rashkash103.hermes.core.rpc.ConnectionState
import io.github.rashkash103.hermes.core.rpc.RpcException
import io.github.rashkash103.hermes.data.Folder
import io.github.rashkash103.hermes.data.FolderRepository
import io.github.rashkash103.hermes.data.Gateway
import io.github.rashkash103.hermes.data.GlobalEvents
import io.github.rashkash103.hermes.data.GlobalState
import io.github.rashkash103.hermes.data.Inbox
import io.github.rashkash103.hermes.data.InboxState
import io.github.rashkash103.hermes.data.ThreadActivity
import io.github.rashkash103.hermes.data.ThreadArchiveException
import io.github.rashkash103.hermes.data.ThreadListRepository
import io.github.rashkash103.hermes.data.ThreadSummary
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

data class ThreadListUiState(
  val main: ThreadSummary? = null,
  val threads: List<ThreadSummary> = emptyList(),
  val query: String = "",
  /** Nothing loaded yet. */
  val loading: Boolean = true,
  val refreshing: Boolean = false,
  /** Reading again in the background, e.g. on coming back to the list: a thin bar, not the pull indicator. */
  val syncing: Boolean = false,
  val loadingMore: Boolean = false,
  val nextCursor: String? = null,
  val error: String? = null,
  val connection: ConnectionState = ConnectionState.Idle,
  val global: GlobalState = GlobalState(),
  /** Hermes' projects, shown as folders. */
  val folders: List<Folder> = emptyList(),
  /** The folder being shown, or null for every thread. */
  val folderId: String? = null,
  /** The threads in [folderId], newest first. */
  val folderThreads: List<ThreadSummary> = emptyList(),
  val folderLoading: Boolean = false,
  /** A short note after a folder action, e.g. "Moved to Work". */
  val notice: String? = null,
  /** Prompts waiting for the user in any thread. */
  val inbox: InboxState = InboxState(),
  /** Memory writes Hermes staged for the user to review. */
  val memoryPending: Int = 0,
  /** Artifacts the user pinned, newest pin first. */
  val pins: List<io.github.rashkash103.hermes.data.PinnedArtifact> = emptyList(),
  /** Progress trackers the user pinned, in pin order, as the plugin has them now. */
  val trackers: List<io.github.rashkash103.hermes.data.Tracker> = emptyList(),
  /** Trackers waiting on the user, pinned or not: they go under "Needs you". */
  val waitingTrackers: List<io.github.rashkash103.hermes.data.Tracker> = emptyList(),
  /** The newest scheduled run worth a look, for the Routines row; runs aren't listed as threads. */
  val routine: ThreadSummary? = null,
  /** The thread just archived, once: the snackbar offers to undo it. */
  val archived: ThreadSummary? = null,
  /** Threads hidden in Hermes, by id: out of Recent and folders, still found by search. */
  val hidden: Set<String> = emptySet(),
  /** Whether the list's Hidden section is open. */
  val showHidden: Boolean = false,
  /** What Hermes' open threads are doing, by id. */
  val activity: Map<String, ThreadActivity> = emptyMap(),
  /** Messages that match [query], best first: what was said, beyond the titles. */
  val messageHits: List<io.github.rashkash103.hermes.data.MessageHit> = emptyList(),
) {
  /** What [thread] is doing: as Hermes last said, else as it was listed. */
  fun activityOf(thread: ThreadSummary): ThreadActivity =
    activity[thread.id] ?: if (thread.running) ThreadActivity.Working else ThreadActivity.Idle

  val searching: Boolean get() = query.isNotBlank()
  val folder: Folder? get() = folders.firstOrNull { it.id == folderId }

  /** What the list shows under the chips: the folder's threads (searched, if searching), or all. */
  val visibleThreads: List<ThreadSummary>
    get() {
      val shown = if (searching) threads else threads.filterNot { it.id in hidden }
      if (folderId == null) return shown
      if (!searching) return folderThreads.filterNot { it.id in hidden }
      val inFolder = folderThreads.mapTo(HashSet()) { it.id }
      return threads.filter { it.id in inFolder }
    }

  /** The hidden threads loaded so far, for the Hidden section under Recent. */
  val hiddenThreads: List<ThreadSummary>
    get() = if (searching || folderId != null) emptyList() else threads.filter { it.id in hidden }
}

@OptIn(kotlinx.coroutines.FlowPreview::class)
@HiltViewModel
class ThreadListViewModel @Inject constructor(
  private val repository: ThreadListRepository,
  private val gateway: Gateway,
  private val global: GlobalEvents? = null,
  private val folders: FolderRepository? = null,
  private val inbox: Inbox? = null,
  private val memory: io.github.rashkash103.hermes.data.MemoryReview? = null,
  private val pinRepository: io.github.rashkash103.hermes.data.PinRepository? = null,
  private val archive: io.github.rashkash103.hermes.data.ThreadArchive? = null,
  private val progress: io.github.rashkash103.hermes.data.ProgressRepository? = null,
  private val settings: io.github.rashkash103.hermes.data.SettingsStore? = null,
  private val sync: io.github.rashkash103.hermes.data.SettingsSync? = null,
) : ViewModel() {
  private val _state = MutableStateFlow(ThreadListUiState())
  val state: StateFlow<ThreadListUiState> = _state.asStateFlow()

  private var loadJob: Job? = null
  private var hiddenMoved = false

  /** The rows shown are the saved list's, not yet Hermes': a refresh replaces them all. */
  @Volatile private var showingSaved = false

  init {
    // The list as it was last time, while Hermes is asked again: not an empty screen.
    viewModelScope.launch {
      val saved = runCatching { repository.saved() }.getOrNull() ?: return@launch
      _state.update {
        if (!it.loading) it
        else {
          showingSaved = true
          it.copy(
          main = saved.main,
          routine = saved.routine,
          threads = saved.threads,
          hidden = saved.threads.filter { t -> t.hidden }.mapTo(HashSet()) { t -> t.id },
          loading = false,
          syncing = true,
        )
        }
      }
    }
    viewModelScope.launch { gateway.state.collect { c -> _state.update { it.copy(connection = c) } } }
    global?.let { g -> viewModelScope.launch { g.state.collect { s -> _state.update { it.copy(global = s) } } } }
    inbox?.let { i -> viewModelScope.launch { i.state.collect { s -> _state.update { it.copy(inbox = s) } } } }
    memory?.let { m -> viewModelScope.launch { m.state.collect { s -> _state.update { it.copy(memoryPending = s.writes.size) } } } }
    pinRepository?.let { p ->
      viewModelScope.launch { p.pins.collect { list -> _state.update { it.copy(pins = list) } } }
      viewModelScope.launch { gateway.connectedCount.collect { p.load() } }
    }
    progress?.let { p ->
      viewModelScope.launch { p.pins.collect { loadTrackers() } }
      viewModelScope.launch { gateway.connectedCount.collect { if (it > 0) { p.loadPins(); loadTrackers() } } }
      viewModelScope.launch {
        gateway.events.filter { it.type == io.github.rashkash103.hermes.data.ProgressRepository.EVENT }.debounce(CHANGE_DEBOUNCE).collect { loadTrackers() }
      }
    }
    // A turn that ended in a thread open here: Hermes' list leaves its reply out while it's open.
    viewModelScope.launch {
      repository.replied.collect { (id, reply) ->
        fun List<ThreadSummary>.said() = map { if (it.id == id) it.copy(lastReply = reply.text) else it }
        _state.update { s ->
          s.copy(main = s.main?.let { if (it.id == id) it.copy(lastReply = reply.text) else it }, threads = s.threads.said(), folderThreads = s.folderThreads.said())
        }
      }
    }
    // Each new socket: the list may have changed while the app was away.
    viewModelScope.launch { gateway.connectedCount.collect { if (it > 0) load(showRefresh = false) } }
    // A thread made temporary goes from the list at once, wherever it shows.
    repository.temporaries?.let { tmp ->
      viewModelScope.launch {
        tmp.ids.collect { ids ->
          _state.update { s -> s.copy(threads = s.threads.filterNot { it.id in ids }, folderThreads = s.folderThreads.filterNot { it.id in ids }) }
        }
      }
    }
    // Hermes broadcasts sessions.changed and projects.changed when state.db or projects.db moves,
    // e.g. a thread started on the desktop or in Matrix. Bursts come together, so wait for a pause.
    viewModelScope.launch {
      gateway.events
        .filter { it.type in LIST_SIGNALS }
        .debounce(CHANGE_DEBOUNCE)
        .collect { load(showRefresh = false, keepLoaded = true) }
    }
  }

  /**
   * Keeps [ThreadListUiState.activity] current until cancelled, so only while the list is on screen.
   * Hermes tells a phone of turns only in threads it has open, so this asks: sooner while something
   * is working, and as soon as a signal says something moved.
   */
  suspend fun watchActivity() {
    while (true) {
      gateway.state.first { it == ConnectionState.Connected }
      val now = repository.activity()
      _state.update { it.copy(activity = now) }
      val wait = if (now.values.any { it != ThreadActivity.Idle }) ACTIVITY_BUSY else ACTIVITY_QUIET
      withTimeoutOrNull(wait) { gateway.events.first { it.type in ACTIVITY_SIGNALS } }
      delay(CHANGE_DEBOUNCE)
    }
  }

  private var trackerJob: Job? = null

  /** Reads the trackers: the pinned ones to show, and any waiting on the user. */
  private fun loadTrackers() {
    val p = progress ?: return
    trackerJob?.cancel()
    trackerJob = viewModelScope.launch {
      if (gateway.state.value != ConnectionState.Connected) return@launch
      val all = p.all().associateBy { it.ref }
      val pinned = p.pins.value.mapNotNull { pin -> all[pin.ref] ?: p.byRef(pin.ref) }
      val waiting = all.values.filter { it.status == io.github.rashkash103.hermes.data.Tracker.Status.Waiting && !it.hidden }
        .sortedByDescending { it.updatedAt ?: 0.0 }
      _state.update { it.copy(trackers = pinned, waitingTrackers = waiting) }
    }
  }

  /** Pins or unpins a tracker. */
  fun pinTracker(t: io.github.rashkash103.hermes.data.Tracker, pinned: Boolean) {
    val p = progress ?: return
    viewModelScope.launch { p.setPinned(t.ref, t.sessionId, pinned)?.let { n -> _state.update { it.copy(notice = n) } } }
  }

  /** Reloads the first page; [showRefresh] shows the pull-to-refresh indicator. */
  fun refresh() {
    load(showRefresh = true)
    pinRepository?.let { viewModelScope.launch { it.load() } }
    loadTrackers()
    inbox?.let { viewModelScope.launch { it.refresh() } }
    memory?.let { viewModelScope.launch { it.refresh() } }
  }

  /** Reads the list again without the pull indicator: on coming back to it. */
  fun reload() {
    if (_state.value.loading) return
    _state.update { it.copy(syncing = true) }
    load(showRefresh = false, keepLoaded = true)
    inbox?.let { viewModelScope.launch { it.refresh() } }
    memory?.let { viewModelScope.launch { it.refresh() } }
    loadTrackers()
  }

  fun setQuery(query: String) {
    _state.update { it.copy(query = query, messageHits = if (query.isBlank()) emptyList() else it.messageHits) }
    load(showRefresh = false, debounceMillis = SEARCH_DEBOUNCE)
    searchJob?.cancel()
    if (query.isBlank()) return
    searchJob = viewModelScope.launch {
      delay(SEARCH_DEBOUNCE)
      val hits = runCatching { repository.searchMessages(query) }.getOrNull().orEmpty()
      _state.update { if (it.query == query) it.copy(messageHits = hits) else it }
    }
  }

  private var searchJob: kotlinx.coroutines.Job? = null

  fun loadMore() {
    val s = _state.value
    val cursor = s.nextCursor ?: return
    if (s.loadingMore || loadJob?.isActive == true) return
    _state.update { it.copy(loadingMore = true) }
    loadJob = viewModelScope.launch {
      try {
        val page = repository.load(s.query, cursor)
        _state.update { st ->
          val known = st.threads.mapTo(HashSet()) { it.id } + listOfNotNull(st.main?.id)
          val added = page.threads.filterNot { it.id in known }
          st.copy(
            threads = st.threads + added,
            hidden = st.hidden + added.filter { it.hidden }.map { it.id },
            nextCursor = page.nextCursor,
            loadingMore = false,
          )
        }
      } catch (e: Exception) {
        if (e is kotlinx.coroutines.CancellationException) throw e
        _state.update { it.copy(error = describe(e)) }
      } finally {
        _state.update { it.copy(loadingMore = false) }
      }
    }
  }

  fun dismissSetupError() = global?.dismissSetupError()

  fun dismissAuth(provider: String) = global?.dismissAuth(provider)

  fun recheckAuth(provider: String) {
    val g = global ?: return
    viewModelScope.launch { g.recheckAuth(provider) }
  }

  fun dismissChallenge() = global?.dismissChallenge()

  fun dismissError() = _state.update { it.copy(error = null) }

  fun dismissNotice() = _state.update { it.copy(notice = null) }

  /** Archives [thread]: it leaves the list at once, and comes back if Hermes refuses. */
  /** Hides [thread] from the list, or shows it again, at once: Hermes' own flag, so its sidebar and every phone follow. */
  fun hideThread(thread: ThreadSummary, hide: Boolean) {
    if (thread.id == _state.value.main?.id) return // the Matrix chat stays in view
    change(thread) { it.copy(hidden = hide) }
    _state.update { it.copy(hidden = if (hide) it.hidden + thread.id else it.hidden - thread.id) }
    folderAction(if (hide) "Couldn't hide the thread." else "Couldn't show the thread.") { repo ->
      try {
        repo.hide(thread.id, hide)
      } finally {
        load(showRefresh = false, keepLoaded = true)
      }
    }
  }

  /** Marks [thread] unread, or read, at once; Hermes keeps it for every client. */
  fun markUnread(thread: ThreadSummary, unread: Boolean) {
    change(thread) { it.copy(unread = unread) }
    _state.update { s -> s.copy(main = s.main?.let { if (it.id == thread.id) it.copy(unread = unread) else it }) }
    folderAction(if (unread) "Couldn't mark the thread unread." else "Couldn't mark the thread read.") { repo ->
      try {
        repo.markUnread(thread.id, unread)
      } finally {
        load(showRefresh = false, keepLoaded = true)
      }
    }
  }

  /**
   * Threads hidden on this phone before Hermes kept the flag: once Hermes can say which threads are
   * hidden, each is hidden there and dropped here, so every phone and Hermes' sidebar agree.
   */
  private suspend fun moveHiddenToHermes() {
    val s = settings ?: return
    val repo = folders ?: return
    val local = s.hiddenThreads.first()
    if (local.isEmpty() || !repository.flagsAvailable) return
    var moved = false
    for (id in local) {
      try {
        repo.hide(id, true)
      } catch (e: Exception) {
        if (e is kotlinx.coroutines.CancellationException) throw e
        // Gone from Hermes: nothing left to hide. Anything else waits for the next time.
        if ((e as? RpcException)?.reason != "not_found") continue
      }
      s.setHidden(id, false)
      sync?.changed(io.github.rashkash103.hermes.data.SettingsStore.hiddenName(id))
      moved = true
    }
    if (moved) load(showRefresh = false, keepLoaded = true)
  }

  fun toggleHidden() = _state.update { it.copy(showHidden = !it.showHidden) }

  fun archiveThread(thread: ThreadSummary) {
    val repo = archive ?: return
    if (thread.id == _state.value.main?.id) return // the Matrix chat stays
    val before = _state.value
    _state.update { s -> s.copy(threads = s.threads.filterNot { it.id == thread.id }, folderThreads = s.folderThreads.filterNot { it.id == thread.id }) }
    viewModelScope.launch {
      try {
        repo.archive(thread.id)
        _state.update { it.copy(archived = thread) }
      } catch (e: Exception) {
        if (e is kotlinx.coroutines.CancellationException) throw e
        // Back where it was, unless a reload already brought it.
        _state.update { s ->
          fun List<ThreadSummary>.restore(old: List<ThreadSummary>): List<ThreadSummary> {
            val at = old.indexOfFirst { it.id == thread.id }
            return if (at < 0 || any { it.id == thread.id }) this else toMutableList().apply { add(at.coerceAtMost(size), thread) }
          }
          s.copy(
            threads = s.threads.restore(before.threads),
            folderThreads = s.folderThreads.restore(before.folderThreads),
            error = (e as? RpcException)?.describe() ?: (e as? ThreadArchiveException)?.message ?: "Couldn't archive the thread.",
          )
        }
      }
    }
  }

  /** Puts an archived thread back in the list. */
  fun unarchiveThread(thread: ThreadSummary) {
    val repo = archive ?: return
    viewModelScope.launch {
      try {
        repo.archive(thread.id, archived = false)
      } catch (e: Exception) {
        if (e is kotlinx.coroutines.CancellationException) throw e
        _state.update { it.copy(error = (e as? RpcException)?.describe() ?: (e as? ThreadArchiveException)?.message ?: "Couldn't bring the thread back.") }
      }
      load(showRefresh = false, keepLoaded = true)
      loadFolder()
    }
  }

  fun archivedShown() = _state.update { it.copy(archived = null) }

  /** Fetches a pin's newest version, for its viewer. */
  fun refreshPin(key: String) {
    pinRepository?.let { p -> viewModelScope.launch { p.refresh(key) } }
  }

  fun unpin(key: String) {
    pinRepository?.let { p -> viewModelScope.launch { p.unpin(key)?.let { why -> _state.update { it.copy(notice = why) } } } }
  }

  /** Shows folder [id]'s threads, or every thread with null. */
  fun selectFolder(id: String?) {
    _state.update { it.copy(folderId = id, folderThreads = emptyList(), folderLoading = id != null) }
    loadFolder()
  }

  /** Makes a folder; files [moveThreadId] in it if given, else opens it. */
  fun createFolder(name: String, color: String?, moveThreadId: String? = null) = folderAction("Couldn't make the folder.") { repo ->
    val f = repo.create(name, color)
    if (moveThreadId != null) {
      repo.move(moveThreadId, f.id)
      _state.update { it.copy(notice = "Moved to ${f.name}") }
    } else {
      _state.update { it.copy(folderId = f.id, folderThreads = emptyList(), folderLoading = true) }
    }
  }

  fun editFolder(id: String, name: String, color: String?) = folderAction("Couldn't change the folder.") { it.update(id, name, color) }

  fun deleteFolder(id: String) = folderAction("Couldn't delete the folder.") { repo ->
    repo.delete(id)
    _state.update { if (it.folderId == id) it.copy(folderId = null, folderThreads = emptyList()) else it }
  }

  /** Files [threadId] in folder [folderId], or takes it out with null. */
  /** Gives [thread] the user's [title], shown at once; Hermes keeps it (and may clean it up). */
  fun renameThread(thread: ThreadSummary, title: String) {
    change(thread) { it.copy(title = title) }
    // Whatever Hermes answers, the list then shows what it kept.
    folderAction("Couldn't rename the thread.") { repo ->
      try {
        repo.rename(thread.id, title)
      } finally {
        load(showRefresh = false, keepLoaded = true)
      }
    }
  }

  /** Pins [thread] to the top of the list, or unpins it, at once; Hermes' sidebar follows. */
  fun pinThread(thread: ThreadSummary, pinned: Boolean) {
    change(thread) { it.copy(pinned = pinned) }
    _state.update { s -> s.copy(threads = s.threads.sortedByDescending { it.pinned }, folderThreads = s.folderThreads.sortedByDescending { it.pinned }) }
    folderAction(if (pinned) "Couldn't pin the thread." else "Couldn't unpin the thread.") { repo ->
      try {
        repo.pin(thread.id, pinned)
        _state.update { it.copy(notice = if (pinned) "Pinned" else "Unpinned") }
      } finally {
        load(showRefresh = false, keepLoaded = true)
      }
    }
  }

  private fun change(thread: ThreadSummary, f: (ThreadSummary) -> ThreadSummary) = _state.update { s ->
    s.copy(
      threads = s.threads.map { if (it.id == thread.id) f(it) else it },
      folderThreads = s.folderThreads.map { if (it.id == thread.id) f(it) else it },
    )
  }

  fun moveThread(threadId: String, folderId: String?) = folderAction("Couldn't move the thread.") { repo ->
    repo.move(threadId, folderId)
    val name = _state.value.folders.firstOrNull { it.id == folderId }?.name
    _state.update { it.copy(notice = if (name != null) "Moved to $name" else "Took it out of its folder") }
  }

  private fun folderAction(failure: String, action: suspend (FolderRepository) -> Unit) {
    val repo = folders ?: return
    viewModelScope.launch {
      try {
        action(repo)
      } catch (e: Exception) {
        if (e is kotlinx.coroutines.CancellationException) throw e
        _state.update { it.copy(error = (e as? RpcException)?.describe() ?: failure) }
      }
      loadFolders()
      loadFolder()
    }
  }

  private suspend fun loadFolders() {
    val repo = folders ?: return
    try {
      val list = repo.list()
      _state.update { s -> s.copy(folders = list, folderId = s.folderId?.takeIf { id -> list.any { it.id == id } }) }
    } catch (e: Exception) {
      if (e is kotlinx.coroutines.CancellationException) throw e
      // A Hermes without projects (or offline): no folders to show.
    }
  }

  private var folderJob: Job? = null

  private fun loadFolder() {
    val repo = folders ?: return
    val id = _state.value.folderId ?: return
    if (gateway.state.value != ConnectionState.Connected) return
    folderJob?.cancel()
    folderJob = viewModelScope.launch {
      try {
        val rows = repository.withReplies(repo.threads(id))
        _state.update { s ->
          if (s.folderId != id) return@update s
          s.copy(folderThreads = rows, folderLoading = false)
        }
      } catch (e: Exception) {
        if (e is kotlinx.coroutines.CancellationException) throw e
        _state.update { it.copy(folderLoading = false, error = (e as? RpcException)?.describe() ?: "Couldn't load the folder.") }
      }
    }
  }

  /**
   * Loads the first page. With [keepLoaded], threads from later pages the user already scrolled
   * to stay below it, so a background refresh doesn't throw away their place.
   */
  private fun load(showRefresh: Boolean, debounceMillis: Long = 0, keepLoaded: Boolean = false) {
    if (gateway.state.value != ConnectionState.Connected) {
      // Loaded again when the socket connects.
      _state.update { it.copy(refreshing = false, syncing = false) }
      return
    }
    loadJob?.cancel()
    if (showRefresh) _state.update { it.copy(refreshing = true) }
    if (debounceMillis == 0L) {
      viewModelScope.launch {
        loadFolders()
        loadFolder()
      }
    }
    loadJob = viewModelScope.launch {
      if (debounceMillis > 0) delay(debounceMillis)
      val query = _state.value.query
      try {
        val page = repository.load(query)
        _state.update {
          if (it.query != query) it
          else {
            val fresh = page.threads.mapTo(HashSet()) { t -> t.id } + listOfNotNull(page.main?.id)
            val older = if (keepLoaded && !showingSaved && it.threads.size > page.threads.size) it.threads.drop(page.threads.size).filterNot { t -> t.id in fresh } else emptyList()
            it.copy(
              main = page.main,
              routine = if (query.isBlank()) page.routine else it.routine,
              threads = page.threads + older,
              hidden = (page.threads + older).filter { t -> t.hidden }.mapTo(HashSet()) { t -> t.id },
              nextCursor = if (older.isEmpty()) page.nextCursor else it.nextCursor,
              loading = false,
              refreshing = false,
              syncing = false,
              error = null,
            )
          }
        }
        if (query.isBlank()) showingSaved = false
        // Once a list has said whether Hermes keeps the hidden flag: move this phone's own over.
        if (!hiddenMoved) {
          hiddenMoved = true
          viewModelScope.launch { moveHiddenToHermes() }
        }
      } catch (e: Exception) {
        if (e is kotlinx.coroutines.CancellationException) throw e
        _state.update { it.copy(loading = false, refreshing = false, syncing = false, error = describe(e)) }
      }
    }
  }

  private fun describe(e: Exception) = when (e) {
    is RpcException -> e.describe()
    else -> "Couldn't load your threads."
  }

  private companion object {
    const val SEARCH_DEBOUNCE = 300L
    const val CHANGE_DEBOUNCE = 500L
    val LIST_SIGNALS = setOf("sessions.changed", "projects.changed")
    const val ACTIVITY_BUSY = 4_000L
    const val ACTIVITY_QUIET = 15_000L
    val ACTIVITY_SIGNALS = setOf("sessions.changed", "message.start", "message.complete")
  }
}
