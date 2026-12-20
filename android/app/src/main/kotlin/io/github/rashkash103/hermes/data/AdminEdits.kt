package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.bridge.BridgeCredentials
import io.github.rashkash103.hermes.core.bridge.BridgeException
import io.github.rashkash103.hermes.core.signing.Unlock
import java.security.InvalidKeyException
import java.security.Signature
import kotlinx.coroutines.CancellationException

/** The bridge's signed admin edits. BridgeApi is one; each [sign] is the approval key, used once. */
interface AdminRemote {
  suspend fun saveSoul(creds: BridgeCredentials, text: String, base: String, sign: (ByteArray) -> ByteArray)

  /** Rewrites a learned memory entry, or forgets it when [content] is null. */
  suspend fun changeMemory(creds: BridgeCredentials, id: String, content: String?, sign: (ByteArray) -> ByteArray)

  suspend fun pauseCurator(creds: BridgeCredentials, paused: Boolean, sign: (ByteArray) -> ByteArray)
}

/** How an edit went. */
sealed interface EditOutcome {
  data object Done : EditOutcome

  /** The user backed out of the biometric prompt: nothing was sent. */
  data object Cancelled : EditOutcome

  /** It changed elsewhere since it was read: reload and try again. */
  data class Stale(val message: String) : EditOutcome

  data class Failed(val message: String) : EditOutcome
}

/**
 * Edits to what Hermes is and knows: its soul, a learned memory entry, the skill curator. Each
 * goes to the bridge signed with the approval key, which biometrics unlock for one use, like
 * remembering what Hermes asked to; the bridge audits it. Skills aren't edited here: they come
 * from config that a deploy would put back.
 */
class AdminEdits(
  private val remote: AdminRemote,
  private val credentials: suspend () -> BridgeCredentials?,
  private val newSignature: () -> Signature,
  private val unlock: suspend (title: String, subtitle: String, signature: Signature) -> Unlock,
) {
  suspend fun saveSoul(text: String, base: String): EditOutcome =
    signed("Change Hermes' soul?", "It applies to new threads.") { creds, sign -> remote.saveSoul(creds, text, base, sign) }

  suspend fun editMemory(id: String, content: String): EditOutcome =
    signed("Change what Hermes remembers?", content.take(SUBTITLE)) { creds, sign -> remote.changeMemory(creds, id, content, sign) }

  suspend fun forgetMemory(id: String, content: String): EditOutcome =
    signed("Make Hermes forget this?", content.take(SUBTITLE)) { creds, sign -> remote.changeMemory(creds, id, null, sign) }

  suspend fun pauseCurator(paused: Boolean): EditOutcome =
    if (paused) {
      signed("Pause the skill curator?", "Hermes stops tidying the skills it learned until you resume it.") { c, s -> remote.pauseCurator(c, true, s) }
    } else {
      signed("Resume the skill curator?", "Hermes goes back to tidying the skills it learned.") { c, s -> remote.pauseCurator(c, false, s) }
    }

  private suspend fun signed(
    title: String,
    subtitle: String,
    send: suspend (BridgeCredentials, (ByteArray) -> ByteArray) -> Unit,
  ): EditOutcome {
    val creds = credentials() ?: return EditOutcome.Failed("This phone isn't paired")
    val signature = try {
      newSignature()
    } catch (e: InvalidKeyException) {
      return EditOutcome.Failed(
        "Your biometrics changed, so this phone's approval key stopped working. Unpair and pair again to approve from it.",
      )
    } catch (e: Exception) {
      return EditOutcome.Failed("The approval key isn't available: ${e.message}")
    }
    val unlocked = when (val u = unlock(title, subtitle, signature)) {
      is Unlock.Unlocked -> u.signature
      Unlock.Cancelled -> return EditOutcome.Cancelled
      is Unlock.Failed -> return EditOutcome.Failed(u.message)
    }
    return try {
      send(creds) { data ->
        unlocked.update(data)
        unlocked.sign()
      }
      EditOutcome.Done
    } catch (e: CancellationException) {
      throw e
    } catch (e: BridgeException) {
      when {
        e.status == 409 && e.error == "stale" -> EditOutcome.Stale(e.message.ifBlank { "It changed since you opened it." })
        e.status == 409 -> EditOutcome.Failed(e.message.ifBlank { "Hermes didn't apply it." })
        else -> EditOutcome.Failed(e.message)
      }
    } catch (e: Exception) {
      EditOutcome.Failed("Couldn't reach the bridge. Nothing changed.")
    }
  }

  private companion object {
    const val SUBTITLE = 200
  }
}
