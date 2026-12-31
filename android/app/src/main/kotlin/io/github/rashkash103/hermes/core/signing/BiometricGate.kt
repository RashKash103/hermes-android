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
  private var confirming: CompletableDeferred<Boolean>? = null

  fun attach(activity: ComponentActivity) {
    owner = activity
    launcher = activity.registerForAuthenticationResult { result ->
      confirming?.let {
        confirming = null
        it.complete(result is AuthenticationResult.Success)
        return@registerForAuthenticationResult
      }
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
    confirming?.complete(false)
    confirming = null
  }

  /** Shows the prompt for [signature], an approval-key signature ready to sign once. */
  suspend fun unlock(title: String, subtitle: String, signature: Signature): Unlock {
    val launch = launcher ?: return Unlock.Failed("Open Hermes to approve")
    pending?.complete(Unlock.Cancelled)
    confirming?.complete(false)
    confirming = null
    val done = CompletableDeferred<Unlock>().also { pending = it }
    launch.launch(
      AuthenticationRequest.biometricRequest(title, AuthenticationRequest.Biometric.Fallback.CustomOption("Cancel")) {
        setMinStrength(AuthenticationRequest.Biometric.Strength.Class3(BiometricPrompt.CryptoObject(signature)))
        setSubtitle(brief(subtitle))
      },
    )
    return done.await()
  }

  /** Asks for strong biometrics to confirm something that signs nothing: true once they pass. */
  suspend fun confirm(title: String, subtitle: String): Boolean {
    val launch = launcher ?: return false
    pending?.complete(Unlock.Cancelled)
    pending = null
    confirming?.complete(false)
    val done = CompletableDeferred<Boolean>().also { confirming = it }
    launch.launch(
      AuthenticationRequest.biometricRequest(title, AuthenticationRequest.Biometric.Fallback.CustomOption("Cancel")) {
        setMinStrength(AuthenticationRequest.Biometric.Strength.Class3())
        setSubtitle(brief(subtitle))
      },
    )
    return done.await()
  }
}

/**
 * A biometric prompt's subtitle: one short line. The card in the app shows the whole of what is
 * approved; the prompt only says which one, so a long command or text is cut at a word with "…".
 */
fun brief(text: String, max: Int = BRIEF): String {
  val line = text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty().replace(Regex("\\s+"), " ")
  if (line.length <= max) return line
  val cut = line.take(max - 1)
  val space = cut.lastIndexOf(' ')
  return (if (space >= max / 2) cut.take(space) else cut).trimEnd(' ', ',', ';', ':', '.') + "…"
}

private const val BRIEF = 60
