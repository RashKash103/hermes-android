package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.bridge.BridgeCredentials
import io.github.rashkash103.hermes.core.signing.Unlock
import java.security.InvalidKeyException
import java.security.Signature

/** What signing a request with the approval key came to. */
sealed interface Signed<out T> {
  data class Done<T>(val value: T) : Signed<T>
  data object Cancelled : Signed<Nothing>
  data class Failed(val message: String) : Signed<Nothing>
}

/**
 * One use of the approval key, behind biometrics, for a bridge request that gives a phone more
 * power: inviting another phone (it gets an approval key of its own) or removing one. [use]
 * unlocks the key and hands [block] a signer for exactly one request; errors from the request
 * itself propagate.
 */
class ApprovalKey(
  private val credentials: suspend () -> BridgeCredentials?,
  private val newSignature: () -> Signature,
  private val unlock: suspend (title: String, subtitle: String, signature: Signature) -> Unlock,
) {
  suspend fun <T> use(
    title: String,
    subtitle: String,
    block: suspend (BridgeCredentials, sign: (ByteArray) -> ByteArray) -> T,
  ): Signed<T> {
    val creds = credentials() ?: return Signed.Failed("This phone isn't paired")
    val signature = try {
      newSignature()
    } catch (_: InvalidKeyException) {
      return Signed.Failed("Your biometrics changed, so this phone's approval key stopped working. Unpair and pair again.")
    } catch (e: Exception) {
      return Signed.Failed("The approval key isn't available: ${e.message}")
    }
    val signed = when (val u = unlock(title, subtitle, signature)) {
      is Unlock.Unlocked -> u.signature
      Unlock.Cancelled -> return Signed.Cancelled
      is Unlock.Failed -> return Signed.Failed(u.message)
    }
    return Signed.Done(
      block(creds) { data ->
        signed.update(data)
        signed.sign()
      },
    )
  }
}
