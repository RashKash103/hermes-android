package io.github.rashkash103.hermes.ui.thread

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.rashkash103.hermes.core.rpc.ConnectionState
import io.github.rashkash103.hermes.data.SettingsStore
import io.github.rashkash103.hermes.data.ThreadRepository
import io.github.rashkash103.hermes.data.Transcript
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class ThreadUiState(
  val transcript: Transcript? = null,
  val connection: ConnectionState = ConnectionState.Idle,
  val error: String? = null,
) {
  val canSend: Boolean get() = transcript != null && connection == ConnectionState.Connected
}

@HiltViewModel
class ThreadViewModel @Inject constructor(
  private val repository: ThreadRepository,
  settings: SettingsStore,
) : ViewModel() {
  val state: StateFlow<ThreadUiState> = combine(repository.transcript, repository.connection, repository.error) { t, c, e ->
    ThreadUiState(t, c, e)
  }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ThreadUiState())

  init {
    // Reopen the last thread, or start one. The thread list replaces this in M2.
    if (repository.transcript.value == null) {
      viewModelScope.launch { repository.open(settings.lastSessionId.first()) }
    }
  }

  fun send(text: String) {
    if (text.isNotBlank()) repository.submit(text.trim())
  }

  fun stop() = repository.interrupt()

  fun answer(promptId: String, generation: Long, answer: String) = repository.answerQuestion(promptId, generation, answer)

  fun newThread() = repository.open(null)

  fun dismissError() = repository.clearError()
}
