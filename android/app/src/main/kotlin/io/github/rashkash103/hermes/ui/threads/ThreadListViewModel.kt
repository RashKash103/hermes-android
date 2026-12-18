package io.github.rashkash103.hermes.ui.threads

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.rashkash103.hermes.core.rpc.ConnectionState
import io.github.rashkash103.hermes.core.rpc.RpcException
import io.github.rashkash103.hermes.data.Gateway
import io.github.rashkash103.hermes.data.ThreadListRepository
import io.github.rashkash103.hermes.data.ThreadSummary
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
) {
  val searching: Boolean get() = query.isNotBlank()
}

@HiltViewModel
class ThreadListViewModel @Inject constructor(
  private val repository: ThreadListRepository,
  private val gateway: Gateway,
) : ViewModel() {
  private val _state = MutableStateFlow(ThreadListUiState())
  val state: StateFlow<ThreadListUiState> = _state.asStateFlow()

  private var loadJob: Job? = null

  init {
    viewModelScope.launch { gateway.state.collect { c -> _state.update { it.copy(connection = c) } } }
    // Each new socket: the list may have changed while the app was away.
    viewModelScope.launch { gateway.connectedCount.collect { if (it > 0) load(showRefresh = false) } }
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

  fun dismissError() = _state.update { it.copy(error = null) }

  private fun load(showRefresh: Boolean, debounceMillis: Long = 0) {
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
          else it.copy(main = page.main, threads = page.threads, nextCursor = page.nextCursor, loading = false, refreshing = false, error = null)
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
  }
}
