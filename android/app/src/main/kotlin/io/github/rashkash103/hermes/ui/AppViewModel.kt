package io.github.rashkash103.hermes.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.rashkash103.hermes.core.auth.SignInManager
import io.github.rashkash103.hermes.core.bridge.BridgeCredentials
import io.github.rashkash103.hermes.core.rpc.ConnectionState
import io.github.rashkash103.hermes.core.rpc.GatewayConnection
import io.github.rashkash103.hermes.core.signing.RequestSigner
import io.github.rashkash103.hermes.core.bridge.BridgeApi
import io.github.rashkash103.hermes.push.PushRegistrar
import io.github.rashkash103.hermes.data.SettingsStore
import io.github.rashkash103.hermes.data.SettingsSync
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

sealed interface AppState {
  data object Loading : AppState
  data object Unpaired : AppState
  data class Paired(val credentials: BridgeCredentials) : AppState

  /** Paired, but the sign-in in front of the bridge has to be renewed by the user. */
  data class SignInRequired(val credentials: BridgeCredentials) : AppState
}

/** Pairing state and the connection's lifetime, which follows the app being in the foreground. */
@HiltViewModel
class AppViewModel @Inject constructor(
  private val settings: SettingsStore,
  private val connection: GatewayConnection,
  private val signer: RequestSigner,
  private val signIn: SignInManager,
  private val sync: SettingsSync,
  private val bridge: BridgeApi,
  private val push: PushRegistrar,
  private val pins: io.github.rashkash103.hermes.data.PinRepository? = null,
  private val threads: io.github.rashkash103.hermes.data.ThreadRepository? = null,
  private val chatImages: io.github.rashkash103.hermes.data.ChatImages? = null,
) : ViewModel() {
  val state: StateFlow<AppState> = combine(settings.credentials, signIn.needsSignIn) { creds, needsSignIn ->
    when {
      creds == null -> AppState.Unpaired
      needsSignIn -> AppState.SignInRequired(creds)
      else -> AppState.Paired(creds)
    }
  }.stateIn(viewModelScope, SharingStarted.Eagerly, AppState.Loading)

  val connectionState: StateFlow<ConnectionState> get() = connection.state

  private var visible = false

  init {
    viewModelScope.launch {
      state.collect {
        when (it) {
          is AppState.Paired -> if (visible) {
            connection.start()
            push.register()
            sync.sync()
          }
          is AppState.SignInRequired -> connection.stop()
          else -> Unit
        }
      }
    }
  }

  fun onVisible() {
    visible = true
    if (state.value is AppState.Paired) {
      connection.start()
      // A new token or endpoint since last time reaches the bridge.
      push.register()
      // Settings changed on another phone, and any made here offline.
      viewModelScope.launch { sync.sync() }
    }
  }

  fun onHidden() {
    visible = false
    connection.stop()
  }

  /** Forgets the bridge and deletes the device keys. */
  fun unpair() {
    connection.stop()
    push.unregister()
    viewModelScope.launch {
      // Tell the bridge, so the phone leaves the user's device list. Best effort: offline it
      // stays listed, and can be removed from another phone.
      settings.currentCredentials()?.let { creds ->
        // A timeout gives null rather than cancelling the unpair.
        withTimeoutOrNull(5_000) { runCatching { bridge.revoke(creds, creds.deviceId) } }
      }
      signIn.forget()
      settings.clear()
      pins?.forget()
      threads?.forget()
      chatImages?.clear()
      try {
        signer.deleteKeys()
      } catch (_: Exception) {
        // Keys that are already gone are fine.
      }
    }
  }
}
