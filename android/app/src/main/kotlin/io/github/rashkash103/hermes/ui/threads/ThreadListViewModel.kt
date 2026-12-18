package io.github.rashkash103.hermes.ui.threads

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.rashkash103.hermes.core.rpc.ConnectionState
import io.github.rashkash103.hermes.core.rpc.RpcException
import io.github.rashkash103.hermes.data.Gateway
import io.github.rashkash103.hermes.data.GlobalEvents
import io.github.rashkash103.hermes.data.GlobalState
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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ThreadListUiState(
  val main: ThreadSummary? = null,
  val threads: List<ThreadSummary> = emptyList(),
  val query: String = "",
  /** Nothing loaded yet. */
  val loading: Boolean = true,
  val refreshing: Boolean = false,
  val loadingMore: Boolean = false,
  val nextCursor: String? = null,
  val error: String? = null,
  val connection: ConnectionState = ConnectionState.Idle,
  val global: GlobalState = GlobalState(),
) {
  val searching: Boolean get() = query.isNotBlank()
}

@OptIn(kotlinx.coroutines.FlowPreview::class)
@HiltViewModel
class ThreadListViewModel @Inject constructor(
  private val repository: ThreadListRepository,
  private val gateway: Gateway,
  private val global: GlobalEvents? = null,
) : ViewModel() {
  private val _state = MutableStateFlow(ThreadListUiState())
  val state: StateFlow<ThreadListUiState> = _state.asStateFlow()

  private var loadJob: Job? = null

  init {
    viewModelScope.launch { gateway.state.collect { c -> _state.update { it.copy(connection = c) } } }
    global?.let { g -> viewModelScope.launch { g.state.collect { s -> _state.update { it.copy(global = s) } } } }
    // Each new socket: the list may have changed while the app was away.
    viewModelScope.launch { gateway.connectedCount.collect { if (it > 0) load(showRefresh = false) } }
    // Hermes broadcasts sessions.changed and projects.changed when state.db or projects.db moves,
    // e.g. a thread started on the desktop or in Matrix. Bursts come together, so wait for a pause.
    viewModelScope.launch {
      gateway.events
        .filter { it.type in LIST_SIGNALS }
        .debounce(CHANGE_DEBOUNCE)
        .collect { load(showRefresh = false, keepLoaded = true) }
    }
  }

  /** Reloads the first page; [showRefresh] shows the pull-to-refresh indicator. */
  fun refresh() = load(showRefresh = true)

  fun setQuery(query: String) {
    _state.update { it.copy(query = query) }
    load(showRefresh = false, debounceMillis = SEARCH_DEBOUNCE)
  }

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
          st.copy(threads = st.threads + page.threads.filterNot { it.id in known }, nextCursor = page.nextCursor, loadingMore = false)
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

  fun dismissChallenge() = global?.dismissChallenge()

  fun dismissError() = _state.update { it.copy(error = null) }

  /**
   * Loads the first page. With [keepLoaded], threads from later pages the user already scrolled
   * to stay below it, so a background refresh doesn't throw away their place.
   */
  private fun load(showRefresh: Boolean, debounceMillis: Long = 0, keepLoaded: Boolean = false) {
    if (gateway.state.value != ConnectionState.Connected) {
      // Loaded again when the socket connects.
      _state.update { it.copy(refreshing = false) }
      return
    }
    loadJob?.cancel()
    if (showRefresh) _state.update { it.copy(refreshing = true) }
    loadJob = viewModelScope.launch {
      if (debounceMillis > 0) delay(debounceMillis)
      val query = _state.value.query
      try {
        val page = repository.load(query)
        _state.update {
          if (it.query != query) it
          else {
            val fresh = page.threads.mapTo(HashSet()) { t -> t.id } + listOfNotNull(page.main?.id)
            val older = if (keepLoaded && it.threads.size > page.threads.size) it.threads.drop(page.threads.size).filterNot { t -> t.id in fresh } else emptyList()
            it.copy(
              main = page.main,
              threads = page.threads + older,
              nextCursor = if (older.isEmpty()) page.nextCursor else it.nextCursor,
              loading = false,
              refreshing = false,
              error = null,
            )
          }
        }
      } catch (e: Exception) {
        if (e is kotlinx.coroutines.CancellationException) throw e
        _state.update { it.copy(loading = false, refreshing = false, error = describe(e)) }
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
  }
}
