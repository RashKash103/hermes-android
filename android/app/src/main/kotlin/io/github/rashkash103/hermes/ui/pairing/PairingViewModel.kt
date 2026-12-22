package io.github.rashkash103.hermes.ui.pairing

import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.rashkash103.hermes.core.auth.AuthMethod
import io.github.rashkash103.hermes.core.auth.SignInManager
import io.github.rashkash103.hermes.core.auth.SignInRequiredException
import io.github.rashkash103.hermes.core.bridge.BridgeApi
import io.github.rashkash103.hermes.core.bridge.BridgeCredentials
import io.github.rashkash103.hermes.core.bridge.BridgeException
import io.github.rashkash103.hermes.core.bridge.PairingInvite
import io.github.rashkash103.hermes.core.signing.BiometricRequiredException
import io.github.rashkash103.hermes.data.SettingsStore
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class PairingUiState(
  val busy: Boolean = false,
  val error: String? = null,
  /** An invite from a scan or a link, waiting for the user to confirm. */
  val invite: PairingInvite? = null,
  /** The bridge wants this sign-in before pairing. */
  val signIn: AuthMethod? = null,
  /** A proxy hides the bridge's sign-in method, so the user has to say what it is. */
  val chooseMethod: Boolean = false,
  /**
   * The code page rather than the camera, and what's typed there: kept here, so the sign-in screen
   * or an error brings the page back as it was.
   */
  val typing: Boolean = false,
  val url: String = "https://",
  val code: String = "",
) {
  val host: String
    get() = invite?.let { runCatching { java.net.URI(it.bridgeUrl).authority }.getOrNull() ?: it.bridgeUrl } ?: ""
}

@HiltViewModel
class PairingViewModel @Inject constructor(
  private val bridge: BridgeApi,
  private val settings: SettingsStore,
  private val signIn: SignInManager,
) : ViewModel() {
  private val _state = MutableStateFlow(PairingUiState())
  val state: StateFlow<PairingUiState> = _state.asStateFlow()

  /** Handles scanned or pasted text. Returns true if it was an invite. */
  fun offer(text: String): Boolean {
    val invite = PairingInvite.parse(text) ?: return false
    // The scanner reports the same code many times a second; keep the first.
    if (_state.value.invite != null || _state.value.busy) return true
    _state.update { it.copy(invite = invite, error = null, typing = false) }
    return true
  }

  /** The camera or the code page; changing it puts away the last error. */
  fun setTyping(typing: Boolean) = _state.update { if (it.typing == typing) it else it.copy(typing = typing, error = null) }

  /** What's typed on the code page; a change puts away the last error, which was about what was there. */
  fun edit(url: String, code: String) = _state.update {
    if (it.url == url && it.code == code) it else it.copy(url = url, code = code, typing = true, error = null)
  }

  /** Builds an invite from typed fields. */
  fun offerManual(url: String, code: String) {
    _state.update { it.copy(url = url, code = code, typing = true) }
    val trimmed = url.trim().trimEnd('/')
    if (!PairingInvite.isBridgeUrl(trimmed)) {
      _state.update { it.copy(error = "Enter the bridge's https:// address.") }
      return
    }
    if (code.isBlank()) {
      _state.update { it.copy(error = "Enter the pairing code from `hermes-android-bridge pair`.") }
      return
    }
    _state.update { it.copy(invite = PairingInvite(trimmed, code.trim().uppercase()), error = null) }
  }

  fun dismissInvite() = _state.update { it.copy(invite = null) }

  /** Goes back from a sign-in step to where the code came from, the page as it was. */
  fun cancelSignIn() = _state.update { PairingUiState(typing = it.typing, url = it.url, code = it.code) }

  /** The user said how the proxy signs them in. */
  fun chooseMethod(method: AuthMethod) = _state.update { it.copy(chooseMethod = false, signIn = method) }

  /** The user confirmed the invite: find out the sign-in, then pair or ask for it. */
  fun pair() {
    val invite = _state.value.invite ?: return
    _state.update { it.copy(busy = true, error = null) }
    viewModelScope.launch {
      // An expired or used code is said now, not after the sign-in it would waste.
      if (bridge.codeLive(invite) == false) {
        fail(EXPIRED, badCode = true)
        return@launch
      }
      val method = invite.auth ?: try {
        bridge.authMethod(invite.bridgeUrl)
      } catch (e: IOException) {
        _state.update { it.copy(busy = false, invite = null, error = unreachable(e)) }
        return@launch
      }
      when (method) {
        null -> _state.update { it.copy(busy = false, chooseMethod = true) }
        AuthMethod.None -> {
          signIn.save(AuthMethod.None, null)
          pairNow(invite)
        }
        else -> _state.update { it.copy(busy = false, signIn = method) }
      }
    }
  }

  /** Pairs once the sign-in is saved. Returns an error for the sign-in screen, or null. */
  suspend fun pairSignedIn(): String? {
    val invite = _state.value.invite ?: return "Start again from the pairing code."
    return pairNow(invite)
  }

  private suspend fun pairNow(invite: PairingInvite): String? {
    _state.update { it.copy(busy = true, error = null) }
    try {
      val deviceId = bridge.pair(invite, Build.MODEL ?: "Android")
      settings.savePairing(BridgeCredentials(invite.bridgeUrl, deviceId))
      _state.update { PairingUiState() }
      return null
    } catch (_: SignInRequiredException) {
      _state.update { it.copy(busy = false) }
      return "The bridge didn't accept that sign-in. Check it and try again."
    } catch (e: BridgeException) {
      return fail(describe(e), badCode = e.error == "invalid_code")
    } catch (_: BiometricRequiredException) {
      return fail(
        "Set up biometric unlock in Settings first. Hermes asks for your biometrics before approving commands.",
      )
    } catch (e: Exception) {
      return fail(unreachable(e))
    }
  }

  /**
   * Ends the attempt with [message] shown, on the page the code came from: the code page keeps its
   * address, and its code unless that was what failed ([badCode]), so a new one can go straight in.
   */
  private fun fail(message: String, badCode: Boolean = false): String {
    _state.update { PairingUiState(error = message, typing = it.typing, url = it.url, code = if (badCode) "" else it.code) }
    return message
  }

  private fun describe(e: BridgeException) = when (e.error) {
    "invalid_code" -> "That code is wrong, expired, or already used. Run `hermes-android-bridge pair` again."
    "rate_limited" -> "Too many attempts. Wait a minute and try again."
    else -> e.message
  }
}

/** Why the bridge couldn't be reached, in words: TLS failures get a hint, not BoringSSL's text. */
internal fun unreachable(e: Throwable): String {
  val text = generateSequence(e) { it.cause }.joinToString(" ") { it.message.orEmpty() }
  return when {
    "CERTIFICATE_REQUIRED" in text || "BAD_CERTIFICATE" in text || "CERTIFICATE_UNKNOWN" in text ->
      "The bridge asked for a client certificate this phone didn't give, or didn't accept the one it gave. Choose one under Client certificate."
    e is javax.net.ssl.SSLHandshakeException && "Trust anchor" in text ->
      "Couldn't reach the bridge: its server certificate isn't trusted on this phone."
    e is javax.net.ssl.SSLException ->
      "Couldn't reach the bridge over TLS. If it's behind a proxy that asks for a client certificate, choose one under Client certificate."
    else -> "Couldn't reach the bridge: ${e.message ?: e.javaClass.simpleName}"
  }
}

/** What the bridge's code check answered for a code that can't pair. */
internal const val EXPIRED =
  "That pairing code has expired or was already used. Make a new one with `hermes-android-bridge pair`, " +
    "or in Settings › Devices › Add a phone on a paired phone."
