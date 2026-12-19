package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.bridge.BridgeCredentials
import io.github.rashkash103.hermes.core.bridge.BridgeException
import io.github.rashkash103.hermes.core.signing.Unlock
import java.security.InvalidKeyException
import java.security.Signature
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Answers sudo and secret requests. Like an approval, a value needs biometrics: they unlock one
 * use of the approval key, which signs the request carrying it. Skipping needs neither.
 */
class ValueAnswers(
  private val credentials: suspend () -> BridgeCredentials?,
  private val newSignature: () -> Signature,
  private val unlock: suspend (title: String, subtitle: String, signature: Signature) -> Unlock,
  private val send: suspend (BridgeCredentials, requestId: String, body: JsonObject, sign: (ByteArray) -> ByteArray) -> Unit,
  private val skip: suspend (BridgeCredentials, requestId: String, sessionId: String) -> Unit,
) {
  suspend fun send(sessionId: String, item: TranscriptItem.ValueRequest, value: String): ApprovalOutcome {
    if (value.isEmpty()) return ApprovalOutcome.Failed("Type it first")
    val creds = credentials() ?: return ApprovalOutcome.Failed("This phone isn't paired")
    val signature = try {
      newSignature()
    } catch (_: InvalidKeyException) {
      return ApprovalOutcome.Failed(
        "Your biometrics changed, so this phone's approval key stopped working. Unpair and pair again to answer from it.",
      )
    } catch (e: Exception) {
      return ApprovalOutcome.Failed("The approval key isn't available: ${e.message}")
    }
    val signed = when (val u = unlock(title(item), subtitle(item), signature)) {
      is Unlock.Unlocked -> u.signature
      Unlock.Cancelled -> return ApprovalOutcome.Cancelled
      is Unlock.Failed -> return ApprovalOutcome.Failed(u.message)
    }
    val body = buildJsonObject {
      put("session_id", sessionId)
      put("value", value)
    }
    return outcome {
      send(creds, item.requestId, body) { data ->
        signed.update(data)
        signed.sign()
      }
    }
  }

  suspend fun skip(sessionId: String, item: TranscriptItem.ValueRequest): ApprovalOutcome {
    val creds = credentials() ?: return ApprovalOutcome.Failed("This phone isn't paired")
    return outcome { skip(creds, item.requestId, sessionId) }
  }

  private suspend fun outcome(block: suspend () -> Unit): ApprovalOutcome = try {
    block()
    ApprovalOutcome.Sent
  } catch (e: CancellationException) {
    throw e
  } catch (e: BridgeException) {
    if (e.status == 409 && e.error == "already_resolved") ApprovalOutcome.AlreadySettled else ApprovalOutcome.Failed(e.message)
  } catch (_: Exception) {
    ApprovalOutcome.Failed("Couldn't reach the bridge. Nothing was sent.")
  }

  companion object {
    private const val SUBTITLE = 200

    fun title(item: TranscriptItem.ValueRequest) = when (item.kind) {
      TranscriptItem.ValueRequest.Kind.Sudo -> "Send your sudo password?"
      TranscriptItem.ValueRequest.Kind.Secret -> "Send ${item.envVar.ifBlank { "this secret" }}?"
    }

    private fun subtitle(item: TranscriptItem.ValueRequest) = when (item.kind) {
      TranscriptItem.ValueRequest.Kind.Sudo -> item.command.take(SUBTITLE)
      TranscriptItem.ValueRequest.Kind.Secret -> "Hermes saves it to its .env; the model never sees it."
    }
  }
}
