package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.bridge.BridgeCredentials
import io.github.rashkash103.hermes.core.bridge.BridgeException
import io.github.rashkash103.hermes.core.rpc.long
import io.github.rashkash103.hermes.core.signing.Unlock
import java.security.InvalidKeyException
import java.security.Signature
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A snapshot Hermes took of the workspace before the agent changed files (rollback.list). */
data class Checkpoint(val hash: String, val timestamp: String, val message: String)

/** What changed since a checkpoint (rollback.diff): a stat line and the start of the diff. */
data class CheckpointDiff(val stat: String, val diff: String)

/** The checkpoints sheet: null in the screen's state while it's closed. */
data class CheckpointsState(
  val loading: Boolean = true,
  /** False when checkpoints are off in Hermes' config. */
  val enabled: Boolean = true,
  val list: List<Checkpoint> = emptyList(),
  val diffs: Map<String, CheckpointDiff> = emptyMap(),
  val restoring: String? = null,
  val error: String? = null,
)

sealed interface RestoreOutcome {
  /** Files went back; [turnsUndone] of the thread's turns were undone with them. */
  data class Restored(val turnsUndone: Int) : RestoreOutcome
  data object Cancelled : RestoreOutcome
  data class Failed(val message: String) : RestoreOutcome
}

/**
 * Restores a checkpoint. It rewrites files and can rewind the thread, so like an approval it
 * needs biometrics: they unlock one use of the approval key, which signs the bridge request
 * (POST /v1/sessions/{id}/rollback). The socket can't restore.
 */
class CheckpointRestorer(
  private val credentials: suspend () -> BridgeCredentials?,
  private val newSignature: () -> Signature,
  private val unlock: suspend (title: String, subtitle: String, signature: Signature) -> Unlock,
  private val send: suspend (BridgeCredentials, sessionId: String, body: JsonObject, sign: (ByteArray) -> ByteArray) -> JsonObject,
) {
  suspend fun restore(sessionId: String, checkpoint: Checkpoint, filePath: String? = null): RestoreOutcome {
    val creds = credentials() ?: return RestoreOutcome.Failed("This phone isn't paired")
    val signature = try {
      newSignature()
    } catch (_: InvalidKeyException) {
      return RestoreOutcome.Failed(
        "Your biometrics changed, so this phone's approval key stopped working. Unpair and pair again to restore from it.",
      )
    } catch (e: Exception) {
      return RestoreOutcome.Failed("The approval key isn't available: ${e.message}")
    }
    val subtitle = checkpoint.message.ifBlank { checkpoint.hash }.take(SUBTITLE) +
      if (filePath == null) "\nFiles go back to how they were then; Hermes may undo the last turn." else "\nOnly $filePath goes back."
    val signed = when (val u = unlock("Restore this checkpoint?", subtitle, signature)) {
      is Unlock.Unlocked -> u.signature
      Unlock.Cancelled -> return RestoreOutcome.Cancelled
      is Unlock.Failed -> return RestoreOutcome.Failed(u.message)
    }
    val body = buildJsonObject {
      put("hash", checkpoint.hash)
      filePath?.let { put("file_path", it) }
    }
    return try {
      val result = send(creds, sessionId, body) { data ->
        signed.update(data)
        signed.sign()
      }
      RestoreOutcome.Restored((result.long("history_removed") ?: 0L).toInt())
    } catch (e: CancellationException) {
      throw e
    } catch (e: BridgeException) {
      RestoreOutcome.Failed(e.message.ifBlank { "Hermes didn't restore it." })
    } catch (_: Exception) {
      RestoreOutcome.Failed("Couldn't reach the bridge. Nothing was restored.")
    }
  }

  private companion object {
    const val SUBTITLE = 160
  }
}
