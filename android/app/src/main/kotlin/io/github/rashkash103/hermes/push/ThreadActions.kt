package io.github.rashkash103.hermes.push

import io.github.rashkash103.hermes.core.bridge.BridgeCredentials
import io.github.rashkash103.hermes.core.bridge.BridgeException
import kotlinx.coroutines.CancellationException

/** What a run's notifications can do without the app: reply to the thread, or stop the run. */
class ThreadActions(
  private val credentials: suspend () -> BridgeCredentials?,
  private val send: suspend (BridgeCredentials, sessionId: String, text: String) -> Unit,
  private val interrupt: suspend (BridgeCredentials, sessionId: String) -> Unit,
) {
  sealed interface Outcome {
    data object Done : Outcome
    data class Failed(val why: String) : Outcome
  }

  suspend fun reply(sessionId: String, text: String): Outcome {
    val t = text.trim()
    if (t.isEmpty()) return Outcome.Failed("Nothing to send")
    return call { send(it, sessionId, t) }
  }

  suspend fun stop(sessionId: String): Outcome = call { interrupt(it, sessionId) }

  private suspend fun call(block: suspend (BridgeCredentials) -> Unit): Outcome {
    val creds = credentials() ?: return Outcome.Failed("This phone isn't paired")
    return try {
      block(creds)
      Outcome.Done
    } catch (e: CancellationException) {
      throw e
    } catch (e: BridgeException) {
      Outcome.Failed(
        when (e.error) {
          "commands_not_allowed" -> "Commands can't be sent from here"
          "approval_requires_signature" -> "Answer the open approval in Hermes"
          "not_found" -> "That thread is gone"
          else -> "Couldn't send it. Try again"
        },
      )
    } catch (_: Exception) {
      Outcome.Failed("Couldn't reach the bridge. Try again")
    }
  }
}
