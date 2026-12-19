package io.github.rashkash103.hermes.data

import java.security.InvalidKeyException
import io.github.rashkash103.hermes.core.bridge.BridgeCredentials
import io.github.rashkash103.hermes.core.bridge.BridgeException
import io.github.rashkash103.hermes.core.signing.Unlock
import java.security.Signature
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** How an approval answer went. */
sealed interface ApprovalOutcome {
  data object Sent : ApprovalOutcome

  /** The user backed out of the biometric prompt: nothing was sent. */
  data object Cancelled : ApprovalOutcome

  /** Answered elsewhere, timed out, or the turn ended. */
  data object AlreadySettled : ApprovalOutcome

  data class Failed(val message: String) : ApprovalOutcome
}

/**
 * Answers approvals: biometrics unlock one use of the approval key, which signs the
 * answer for the bridge (POST /v1/requests/{id}/respond). Nothing answers an approval without it.
 */
class Approvals(
  private val credentials: suspend () -> BridgeCredentials?,
  /** A fresh approval-key signature, still locked. */
  private val newSignature: () -> Signature,
  private val unlock: suspend (title: String, subtitle: String, signature: Signature) -> Unlock,
  private val send: suspend (BridgeCredentials, promptId: String, body: JsonObject, sign: (ByteArray) -> ByteArray) -> Unit,
) {
  suspend fun answer(sessionId: String, approval: TranscriptItem.Approval, choice: String): ApprovalOutcome {
    val creds = credentials() ?: return ApprovalOutcome.Failed("This phone isn't paired")
    val signature = try {
      newSignature()
    } catch (e: InvalidKeyException) {
      // KeyPermanentlyInvalidatedException: biometrics were added or removed since pairing.
      return ApprovalOutcome.Failed(
        "Your biometrics changed, so this phone's approval key stopped working. Unpair and pair again to approve from it.",
      )
    } catch (e: Exception) {
      return ApprovalOutcome.Failed("The approval key isn't available: ${e.message}")
    }
    val signed = when (val u = unlock(title(choice), approval.command.take(SUBTITLE), signature)) {
      is Unlock.Unlocked -> u.signature
      Unlock.Cancelled -> return ApprovalOutcome.Cancelled
      is Unlock.Failed -> return ApprovalOutcome.Failed(u.message)
    }
    return try {
      send(creds, approval.promptId, body(sessionId, approval, choice)) { data ->
        signed.update(data)
        signed.sign()
      }
      ApprovalOutcome.Sent
    } catch (e: CancellationException) {
      throw e
    } catch (e: BridgeException) {
      if (e.status == 409 && e.error == "already_resolved") ApprovalOutcome.AlreadySettled else ApprovalOutcome.Failed(e.message)
    } catch (e: Exception) {
      ApprovalOutcome.Failed("Couldn't reach the bridge. Nothing was approved.")
    }
  }

  companion object {
    private const val SUBTITLE = 200

    fun title(choice: String) = when (choice) {
      "once" -> "Allow this command once?"
      "session" -> "Allow it for this thread?"
      "always" -> "Always allow this command?"
      else -> "Deny this command?"
    }

    internal fun body(sessionId: String, approval: TranscriptItem.Approval, choice: String) = buildJsonObject {
      put("session_id", sessionId)
      put("execution_generation", approval.generation)
      put("choice", choice)
      put("command", approval.command)
    }
  }
}
