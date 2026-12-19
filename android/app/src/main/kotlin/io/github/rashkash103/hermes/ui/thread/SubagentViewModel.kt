package io.github.rashkash103.hermes.ui.thread

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.rashkash103.hermes.core.rpc.ConnectionState
import io.github.rashkash103.hermes.core.rpc.RpcException
import io.github.rashkash103.hermes.core.rpc.string
import io.github.rashkash103.hermes.data.ChildTranscript
import io.github.rashkash103.hermes.data.Gateway
import io.github.rashkash103.hermes.data.Transcript
import io.github.rashkash103.hermes.data.TranscriptItem
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

data class SubagentUiState(
  val goal: String = "",
  val transcript: Transcript = Transcript(""),
  val running: Boolean = true,
  val loaded: Boolean = false,
  /** False when Hermes no longer knows the child, or it isn't this session's. */
  val available: Boolean = true,
  val connection: ConnectionState = ConnectionState.Idle,
  val error: String? = null,
)

/**
 * One delegated child of a thread: its transcript, polled while it runs, and the person's controls
 * over it, Steer (subagent.steer) and Stop (subagent.interrupt).
 */
@HiltViewModel
class SubagentViewModel @Inject constructor(private val gateway: Gateway) : ViewModel() {
  private val child = MutableStateFlow(ChildTranscript())
  private val goal = MutableStateFlow("")
  private val error = MutableStateFlow<String?>(null)

  /** Steers sent and not yet seen in the child's rows, oldest first. */
  private val steers = MutableStateFlow<List<String>>(emptyList())
  private var sessionId = ""
  private var subagentId = ""
  private var polling: Job? = null

  val state: StateFlow<SubagentUiState> =
    combine(child, goal, error, steers, gateway.state) { c, g, e, pending, connection ->
      val shown = c.transcript()
      val waiting = pending.mapIndexed { i, text -> TranscriptItem.User("steer-$i", text, pending = c.running, steer = true) }
      SubagentUiState(
        goal = g,
        transcript = shown.copy(items = shown.items + waiting, running = c.running && c.loaded),
        running = c.running,
        loaded = c.loaded,
        available = !c.loaded || c.available,
        connection = connection,
        error = e,
      )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SubagentUiState())

  fun start(sessionId: String, subagentId: String, goal: String) {
    if (polling != null) return
    this.sessionId = sessionId
    this.subagentId = subagentId
    this.goal.value = goal
    polling = viewModelScope.launch {
      while (true) {
        val more = read()
        if (!more) break
        delay(POLL_MS)
      }
    }
  }

  /** Reads what the child wrote since the last read. False once there is nothing more to wait for. */
  private suspend fun read(): Boolean {
    val before = child.value
    try {
      val page = gateway.call("session.transcript", ids { before.cursor?.let { put("cursor", it) } }) as? JsonObject
        ?: return before.running
      val next = before.merge(page)
      child.value = next
      val landed = next.userTexts()
      steers.update { pending -> pending.filterNot { it.trim() in landed } }
      if (!next.running) {
        // A steer queued after the child's last tool batch never reaches it ("missed_steer").
        if (steers.value.isNotEmpty()) error.value = "The subagent finished before it read your note."
        steers.value = emptyList()
      }
      return next.available && next.running
    } catch (e: CancellationException) {
      throw e
    } catch (e: RpcException) {
      error.value = e.describe()
      return e.reason != "not_found"
    } catch (_: Exception) {
      // Not connected: try again on the next tick.
      return true
    }
  }

  fun steer(text: String) {
    val words = text.trim()
    if (words.isEmpty()) return
    steers.update { it + words }
    viewModelScope.launch {
      val status = try {
        (gateway.call("subagent.steer", ids { put("text", words) }) as? JsonObject)?.string("status")
      } catch (e: CancellationException) {
        throw e
      } catch (e: RpcException) {
        error.value = e.describe()
        null
      } catch (_: Exception) {
        error.value = "Not connected; your note wasn't sent."
        null
      }
      if (status != "queued") {
        steers.update { pending -> pending - words }
        if (status == "rejected") error.value = "That subagent isn't running anymore."
      }
    }
  }

  fun stop() {
    viewModelScope.launch {
      try {
        gateway.call("subagent.interrupt", ids())
        read()
      } catch (e: CancellationException) {
        throw e
      } catch (e: RpcException) {
        error.value = e.describe()
      } catch (_: Exception) {
        error.value = "Not connected; the subagent wasn't stopped."
      }
    }
  }

  fun dismissError() {
    error.value = null
  }

  private fun ids(extra: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit = {}) = buildJsonObject {
    put("session_id", sessionId)
    put("subagent_id", subagentId)
    extra()
  }

  private companion object {
    const val POLL_MS = 1_500L
  }
}
