package io.github.rashkash103.hermes.ui.signin

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.rashkash103.hermes.core.auth.AuthMethod
import io.github.rashkash103.hermes.core.auth.Credential
import io.github.rashkash103.hermes.core.auth.OidcClient
import io.github.rashkash103.hermes.core.auth.PendingSignIn
import io.github.rashkash103.hermes.core.auth.SignInException
import io.github.rashkash103.hermes.core.auth.SignInManager
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SignInUiState(
  val method: AuthMethod? = null,
  val busy: Boolean = false,
  val error: String? = null,
  /** A sign-in page to open in the browser, once. */
  val browserUrl: String? = null,
  /** Set when the credential is saved. */
  val signedIn: Boolean = false,
)

/** Obtains a credential for a bridge's sign-in method and saves it with [SignInManager]. */
@HiltViewModel
class SignInViewModel @Inject constructor(
  private val signIn: SignInManager,
  private val oidc: OidcClient,
) : ViewModel() {
  private val _state = MutableStateFlow(SignInUiState())
  val state: StateFlow<SignInUiState> = _state.asStateFlow()

  private var pending: PendingSignIn? = null

  init {
    viewModelScope.launch { signIn.redirects.collect(::onRedirect) }
  }

  /** Sets the method to sign in with; keeps progress if it is the same one. */
  fun start(method: AuthMethod) {
    if (_state.value.method != method) _state.value = SignInUiState(method = method)
  }

  /** Loads the stored method, for signing in again. */
  fun startWithStored() {
    viewModelScope.launch { start(signIn.method()) }
  }

  fun submitToken(token: String) {
    val t = token.trim()
    if (t.isEmpty()) return _state.update { it.copy(error = "Enter the token.") }
    save(Credential.Token(t))
  }

  fun submitPassword(user: String, password: String) {
    if (user.isBlank() || password.isEmpty()) return _state.update { it.copy(error = "Enter your username and password.") }
    save(Credential.Basic(user.trim(), password))
  }

  /** Discovers the provider and asks the UI to open its sign-in page. */
  fun openBrowser() {
    val method = _state.value.method as? AuthMethod.Oidc ?: return
    _state.update { it.copy(busy = true, error = null) }
    viewModelScope.launch {
      try {
        val p = oidc.begin(method, oidc.discover(method))
        pending = p
        _state.update { it.copy(browserUrl = p.url) }
      } catch (e: SignInException) {
        _state.update { it.copy(busy = false, error = e.message) }
      } catch (e: IOException) {
        _state.update { it.copy(busy = false, error = "Couldn't reach ${method.host}: ${e.message ?: "network error"}") }
      }
    }
  }

  /** The UI opened (or failed to open) [SignInUiState.browserUrl]. */
  fun browserOpened(failed: Boolean = false) {
    _state.update {
      it.copy(
        browserUrl = null,
        busy = !failed && it.busy,
        error = if (failed) "No browser is installed to sign in with." else it.error,
      )
    }
  }

  /** The user came back without finishing in the browser. */
  fun browserDismissed() {
    if (_state.value.busy && _state.value.browserUrl == null && pending != null) {
      _state.update { it.copy(busy = false) }
    }
  }

  private suspend fun onRedirect(uri: String) {
    val p = pending ?: return
    pending = null
    _state.update { it.copy(busy = true, error = null) }
    try {
      val credential = oidc.complete(p, uri)
      signIn.save(p.method, credential)
      _state.update { it.copy(busy = false, signedIn = true) }
    } catch (e: SignInException) {
      _state.update { it.copy(busy = false, error = e.message) }
    } catch (e: IOException) {
      _state.update { it.copy(busy = false, error = "Couldn't finish signing in: ${e.message ?: "network error"}") }
    }
  }

  private fun save(credential: Credential) {
    val method = _state.value.method ?: return
    viewModelScope.launch {
      signIn.save(method, credential)
      _state.update { it.copy(busy = false, error = null, signedIn = true) }
    }
  }

  /** Clears [SignInUiState.signedIn] once the caller acted on it, with [error] if that failed. */
  fun consumed(error: String? = null) = _state.update { it.copy(signedIn = false, busy = false, error = error) }
}
