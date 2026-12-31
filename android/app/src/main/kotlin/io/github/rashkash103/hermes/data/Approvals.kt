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
  suspend fun answer(sessionId: String, approval: TranscriptItem.Approval, choice: String, include: List<Int>? = null): ApprovalOutcome {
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
    val signed = when (val u = unlock(title(choice, approval), subtitle(approval, include), signature)) {
      is Unlock.Unlocked -> u.signature
      Unlock.Cancelled -> return ApprovalOutcome.Cancelled
      is Unlock.Failed -> return ApprovalOutcome.Failed(u.message)
    }
    return try {
      send(creds, approval.promptId, body(sessionId, approval, choice, include)) { data ->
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

    fun title(choice: String, approval: TranscriptItem.Approval? = null) = when {
      approval?.approvalKind == "schedule_edit" -> if (choice == "deny") "Keep this job as it is?" else "Change this job?"
      approval?.schedule == true -> when (choice) {
        "deny" -> if (approval.jobs.size > 1) "Don't schedule these jobs?" else "Don't schedule this job?"
        "session" -> "Allow new jobs in this thread?"
        "always" -> "Always allow new jobs?"
        else -> if (approval.jobs.size > 1) "Schedule these jobs?" else "Schedule this job?"
      }
      else -> when (choice) {
        "once" -> "Allow this command once?"
        "session" -> "Allow it for this thread?"
        "always" -> "Always allow this command?"
        else -> "Deny this command?"
      }
    }

    /** What the biometric prompt shows under its title: the command, or for a job card the jobs kept. */
    internal fun subtitle(approval: TranscriptItem.Approval, include: List<Int>?): String {
      if (!approval.schedule) return approval.command.take(SUBTITLE)
      if (approval.approvalKind == "schedule_edit") {
        RoutineEdit.parse(approval.description)?.let { e -> return "\"${e.name}\": " + e.changes.joinToString(", ") { it.label } }
      }
      val kept = approval.jobs.filter { include == null || it.index in include }.map { it.name }.filter { it.isNotBlank() }
      return (kept.joinToString(", ").ifBlank { approval.description.ifBlank { approval.command } }).take(SUBTITLE)
    }

    internal fun body(sessionId: String, approval: TranscriptItem.Approval, choice: String, include: List<Int>? = null) = buildJsonObject {
      put("session_id", sessionId)
      put("execution_generation", approval.generation)
      put("choice", choice)
      put("command", approval.command)
      // A batched job card's kept jobs. Only on an allow, and only for a card that lists jobs: Hermes
      // refuses a selection on anything else (approval/gate.py), and a deny keeps none anyway.
      if (include != null && choice != "deny" && approval.jobs.isNotEmpty()) {
        put("include", kotlinx.serialization.json.JsonArray(include.sorted().map { kotlinx.serialization.json.JsonPrimitive(it) }))
      }
    }
  }
}
