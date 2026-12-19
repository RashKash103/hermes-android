package io.github.rashkash103.hermes.core.signing

import androidx.activity.ComponentActivity
import androidx.biometric.AuthenticationRequest
import androidx.biometric.AuthenticationResult
import androidx.biometric.AuthenticationResultLauncher
import androidx.biometric.BiometricPrompt
import androidx.biometric.registerForAuthenticationResult
import java.security.Signature
import kotlinx.coroutines.CompletableDeferred

/** Why a biometric check gave no signature. */
sealed interface Unlock {
  data class Unlocked(val signature: Signature) : Unlock

  /** The user cancelled, or the prompt went away (the activity was recreated). */
  data object Cancelled : Unlock

  data class Failed(val message: String) : Unlock
}

/**
 * Asks for biometrics to unlock one use of the approval key. The activity attaches
 * itself on every creation (the launcher must be registered before it starts), so a fold or
 * rotation keeps it working; a prompt that was showing then counts as cancelled.
 */
class BiometricGate {
  private var launcher: AuthenticationResultLauncher? = null
  private var owner: ComponentActivity? = null
  private var pending: CompletableDeferred<Unlock>? = null

  fun attach(activity: ComponentActivity) {
    owner = activity
    launcher = activity.registerForAuthenticationResult { result ->
      val done = pending ?: return@registerForAuthenticationResult
      pending = null
      done.complete(
        when (result) {
          is AuthenticationResult.Success -> result.crypto?.signature?.let(Unlock::Unlocked) ?: Unlock.Failed("No signature")
          is AuthenticationResult.Error -> when (result.errorCode) {
            BiometricPrompt.ERROR_USER_CANCELED, BiometricPrompt.ERROR_NEGATIVE_BUTTON, BiometricPrompt.ERROR_CANCELED -> Unlock.Cancelled
            else -> Unlock.Failed(result.errString.toString())
          }
          else -> Unlock.Cancelled
        },
      )
    }
  }

  fun detach(activity: ComponentActivity) {
    if (owner !== activity) return
    owner = null
    launcher = null
    pending?.complete(Unlock.Cancelled)
    pending = null
  }

  /** Shows the prompt for [signature], an approval-key signature ready to sign once. */
  suspend fun unlock(title: String, subtitle: String, signature: Signature): Unlock {
    val launch = launcher ?: return Unlock.Failed("Open Hermes to approve")
    pending?.complete(Unlock.Cancelled)
    val done = CompletableDeferred<Unlock>().also { pending = it }
    launch.launch(
      AuthenticationRequest.biometricRequest(title, AuthenticationRequest.Biometric.Fallback.CustomOption("Cancel")) {
        setMinStrength(AuthenticationRequest.Biometric.Strength.Class3(BiometricPrompt.CryptoObject(signature)))
        setSubtitle(subtitle)
      },
    )
    return done.await()
  }
}
