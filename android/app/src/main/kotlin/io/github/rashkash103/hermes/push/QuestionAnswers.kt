package io.github.rashkash103.hermes.push

import io.github.rashkash103.hermes.core.bridge.BridgeCredentials
import io.github.rashkash103.hermes.core.bridge.BridgeException
import kotlinx.coroutines.CancellationException

/** Answers a question from its notification (POST /v1/requests/{id}/answer). */
class QuestionAnswers(
  private val credentials: suspend () -> BridgeCredentials?,
  private val send: suspend (BridgeCredentials, promptId: String, sessionId: String, generation: Long, answer: String) -> Unit,
) {
  enum class Outcome { Sent, AlreadySettled, Failed }

  suspend fun answer(sessionId: String, promptId: String, generation: Long, answer: String): Outcome {
    val text = answer.trim().take(MAX)
    if (text.isEmpty()) return Outcome.Failed
    val creds = credentials() ?: return Outcome.Failed
    return try {
      send(creds, promptId, sessionId, generation, text)
      Outcome.Sent
    } catch (e: CancellationException) {
      throw e
    } catch (e: BridgeException) {
      if (e.status == 409 && e.error == "already_resolved") Outcome.AlreadySettled else Outcome.Failed
    } catch (_: Exception) {
      Outcome.Failed
    }
  }

  private companion object {
    const val MAX = 4096
  }
}
