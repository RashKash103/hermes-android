package io.github.rashkash103.hermes.ui.pairing

import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.rashkash103.hermes.core.bridge.BridgeApi
import io.github.rashkash103.hermes.core.bridge.BridgeCredentials
import io.github.rashkash103.hermes.core.bridge.BridgeException
import io.github.rashkash103.hermes.core.bridge.PairingInvite
import io.github.rashkash103.hermes.core.signing.BiometricRequiredException
import io.github.rashkash103.hermes.data.SettingsStore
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
)

@HiltViewModel
class PairingViewModel @Inject constructor(
  private val bridge: BridgeApi,
  private val settings: SettingsStore,
) : ViewModel() {
  private val _state = MutableStateFlow(PairingUiState())
  val state: StateFlow<PairingUiState> = _state.asStateFlow()

  /** Handles scanned or pasted text. Returns true if it was an invite. */
  fun offer(text: String): Boolean {
    val invite = PairingInvite.parse(text) ?: return false
    // The scanner reports the same code many times a second; keep the first.
    if (_state.value.invite != null || _state.value.busy) return true
    _state.update { it.copy(invite = invite, error = null) }
    return true
  }

  /** Builds an invite from typed fields. */
  fun offerManual(url: String, code: String) {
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

  fun pair() {
    val invite = _state.value.invite ?: return
    _state.update { it.copy(busy = true, error = null) }
    viewModelScope.launch {
      try {
        val deviceId = bridge.pair(invite, Build.MODEL ?: "Android")
        settings.savePairing(BridgeCredentials(invite.bridgeUrl, deviceId))
        _state.update { PairingUiState() }
      } catch (e: BridgeException) {
        _state.update { it.copy(busy = false, invite = null, error = describe(e)) }
      } catch (_: BiometricRequiredException) {
        _state.update {
          it.copy(
            busy = false,
            invite = null,
            error = "Set up a fingerprint or face unlock in Settings first. " +
              "Hermes asks for it before approving commands.",
          )
        }
      } catch (e: Exception) {
        _state.update { it.copy(busy = false, invite = null, error = "Couldn't reach the bridge: ${e.message ?: e.javaClass.simpleName}") }
      }
    }
  }

  private fun describe(e: BridgeException) = when (e.error) {
    "invalid_code" -> "That code is wrong, expired, or already used. Run `hermes-android-bridge pair` again."
    "rate_limited" -> "Too many attempts. Wait a minute and try again."
    else -> e.message
  }
}
