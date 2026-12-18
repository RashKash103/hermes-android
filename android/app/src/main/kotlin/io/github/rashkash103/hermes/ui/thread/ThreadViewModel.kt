package io.github.rashkash103.hermes.ui.thread

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.rashkash103.hermes.core.rpc.ConnectionState
import io.github.rashkash103.hermes.data.ThreadRepository
import io.github.rashkash103.hermes.data.Transcript
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

data class ThreadUiState(
  val transcript: Transcript? = null,
  val connection: ConnectionState = ConnectionState.Idle,
  val error: String? = null,
  /** The Matrix DM: replies also post to the room, the user's own messages don't. */
  val isMain: Boolean = false,
) {
  val canSend: Boolean get() = transcript != null && connection == ConnectionState.Connected
}

@HiltViewModel
class ThreadViewModel @Inject constructor(
  private val repository: ThreadRepository,
) : ViewModel() {
  private val mainSession = MutableStateFlow<String?>(null)

  val state: StateFlow<ThreadUiState> =
    combine(repository.transcript, repository.connection, repository.error, mainSession) { t, c, e, main ->
      ThreadUiState(t, c, e, isMain = main != null && t?.sessionId == main)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ThreadUiState())

  private var started = false

  /** Opens [sessionId], or a new thread when null. Only the first call counts, so a rotation doesn't reopen it. */
  fun start(sessionId: String?, isMain: Boolean) {
    if (started) return
    started = true
    if (isMain) mainSession.value = sessionId
    repository.open(sessionId)
  }

  fun send(text: String) {
    if (text.isNotBlank()) repository.submit(text.trim())
  }

  fun stop() = repository.interrupt()

  fun answer(promptId: String, generation: Long, answer: String) = repository.answerQuestion(promptId, generation, answer)

  fun newThread() = repository.open(null)

  fun dismissError() = repository.clearError()
}
