package io.github.rashkash103.hermes.ui.thread

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.rashkash103.hermes.core.rpc.ConnectionState
import io.github.rashkash103.hermes.data.Folder
import io.github.rashkash103.hermes.data.FolderRepository
import io.github.rashkash103.hermes.data.ModelChoice
import io.github.rashkash103.hermes.data.ModelOptions
import io.github.rashkash103.hermes.data.ModelSwitch
import io.github.rashkash103.hermes.data.ThreadRepository
import io.github.rashkash103.hermes.data.Transcript
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** The model picker's state. [busy] is true while a switch is in flight. */
data class ModelPickerState(
  val options: ModelOptions? = null,
  val confirm: ModelSwitch.NeedsConfirmation? = null,
  val busy: Boolean = false,
)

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
) {
  val canSend: Boolean get() = transcript != null && connection == ConnectionState.Connected

  /** The picker shows only when Hermes has more than one model to offer. */
  val canPickModel: Boolean get() = models.options?.hasChoice == true && transcript?.model != null
}

@HiltViewModel
class ThreadViewModel @Inject constructor(
  private val repository: ThreadRepository,
  private val folderRepository: FolderRepository? = null,
) : ViewModel() {
  private val folders = MutableStateFlow<List<Folder>>(emptyList())
  private var folderId: String? = null
  private val mainSession = MutableStateFlow<String?>(null)
  private val models = MutableStateFlow(ModelPickerState())
  private val notice = MutableStateFlow<String?>(null)

  val state: StateFlow<ThreadUiState> =
    combine(
      combine(repository.transcript, repository.connection, repository.error, notice) { t, c, e, n -> ThreadUiState(t, c, e, notice = n) },
      mainSession,
      models,
      folders,
    ) { s, main, m, f -> s.copy(isMain = main != null && s.transcript?.sessionId == main, models = m, folders = f) }
      .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ThreadUiState())

  private var started = false

  init {
    // Reload the catalog when a thread opens, after a reconnect, and when Hermes says it changed.
    val opened = combine(repository.transcript.map { it?.sessionId }, repository.connection) { id, c ->
      id.takeIf { c == ConnectionState.Connected }
    }.distinctUntilChanged()
    viewModelScope.launch {
      merge(opened.map { }, repository.modelCatalogChanged).collect { loadModels() }
    }
  }

  private suspend fun loadModels() {
    if (repository.transcript.value == null) return
    val options = repository.modelOptions() ?: return
    models.value = models.value.copy(options = options)
  }

  /** Opens [sessionId], or a new thread when null. Only the first call counts, so a rotation doesn't reopen it. */
  fun start(sessionId: String?, isMain: Boolean, folderId: String? = null) {
    if (started) return
    started = true
    if (isMain) mainSession.value = sessionId
    this.folderId = folderId
    repository.open(sessionId, folderId)
  }

  /** Loads the folders for the move sheet. */
  fun loadFolders() {
    val repo = folderRepository ?: return
    viewModelScope.launch { runCatching { repo.list() }.onSuccess { folders.value = it } }
  }

  /** Files this thread in [id], or in no folder with null. */
  fun moveToFolder(id: String?) {
    viewModelScope.launch {
      val failed = repository.moveToFolder(id)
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

  fun send(text: String) {
    if (text.isNotBlank()) repository.submit(text.trim())
  }

  fun stop() = repository.interrupt()

  fun answer(promptId: String, generation: Long, answer: String) = repository.answerQuestion(promptId, generation, answer)

  /** A new thread, in the folder this one was started in. */
  fun newThread() = repository.open(null, folderId)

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
