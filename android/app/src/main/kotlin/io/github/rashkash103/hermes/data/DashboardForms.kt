package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.objects
import io.github.rashkash103.hermes.core.rpc.string
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Where a form's message stands, for its status panel. */
sealed interface FormStatus {
  data object Sending : FormStatus

  /** Hermes has it and is working; [needsYou] once it opened a prompt (an approval, a question). */
  data class Working(val needsYou: Boolean = false) : FormStatus

  /** The turn ended; [reply] is Hermes' last words, when they could be read. */
  data class Done(val reply: String?) : FormStatus

  data class Failed(val why: String) : FormStatus
}

/**
 * Sends a dashboard form's message to its thread, as the user's own message through the bridge
 * (which checks it like any other: no slash commands, no bare "yes" to an open approval), then
 * follows the turn by the hermes-android plugin's broadcasts, which carry IDs only.
 */
class DashboardForms(
  private val gateway: Gateway,
  private val send: suspend (sessionId: String, text: String, submissionId: String) -> Unit,
) {
  fun submit(sessionId: String, text: String): Flow<FormStatus> = channelFlow {
    send(FormStatus.Sending)
    val ended = CompletableDeferred<Unit>()
    var needsYou = false
    // The watcher and the sender both report Working; the lock keeps "needs you" from being undone.
    val lock = Mutex()
    // Listening starts before the message goes, so a quick turn's end isn't missed.
    val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
      gateway.events
        .filter { (it.type == TURN_ENDED || it.type == PROMPT_OPENED) && (it.payload.string("session_id") ?: it.sessionId) == sessionId }
        .collect { e ->
          if (e.type == PROMPT_OPENED) {
            lock.withLock {
              needsYou = true
              send(FormStatus.Working(needsYou = true))
            }
          } else {
            ended.complete(Unit)
          }
        }
    }
    try {
      this@DashboardForms.send(sessionId, text, "form_" + UUID.randomUUID().toString().replace("-", ""))
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      watcher.cancel()
      send(FormStatus.Failed(e.message ?: "Couldn't send it."))
      return@channelFlow
    }
    lock.withLock { if (!needsYou) send(FormStatus.Working()) }
    val finished = withTimeoutOrNull(MAX_WAIT_MILLIS) { ended.await() } != null
    watcher.cancel()
    send(FormStatus.Done(if (finished) lastReply(sessionId) else null))
  }

  /** Hermes' newest reply in the thread, read without attaching to it. */
  private suspend fun lastReply(sessionId: String): String? = try {
    val page = gateway.call(
      "session.transcript",
      buildJsonObject {
        put("session_id", sessionId)
        put("order", "latest")
        put("limit", 8)
      },
    ) as? JsonObject
    page?.objects("rows")?.lastOrNull { it.string("role") == "assistant" && !it.string("text").isNullOrBlank() }?.string("text")
  } catch (e: CancellationException) {
    throw e
  } catch (_: Exception) {
    null
  }

  private companion object {
    const val TURN_ENDED = "plugin.hermes-android.turn.ended"
    const val PROMPT_OPENED = "plugin.hermes-android.prompt.opened"
    const val MAX_WAIT_MILLIS = 15 * 60_000L
  }
}
