package io.github.rashkash103.hermes.core.auth

import io.github.rashkash103.hermes.data.SettingsStore
import java.io.IOException
import kotlin.io.encoding.Base64
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json

/** Supplies the Authorization header for bridge requests. */
interface AuthorizationSource {
  /** The header value, or null when the bridge asks for no sign-in. Throws [SignInRequiredException]. */
  suspend fun header(): String?

  /** The bridge or its proxy refused the header. Returns true if a new one is worth trying. */
  suspend fun rejected(): Boolean

  /** A renewed header was refused too: only the user can fix it. */
  fun refused()
}

/** The user must sign in again before the bridge can be reached. */
class SignInRequiredException : IOException("Sign in again to reach your bridge")

/**
 * Holds the bridge's sign-in method and the user's credential, and keeps an OIDC token fresh.
 * The credential is stored sealed by a Keystore key, never in plain text.
 */
class SignInManager(
  private val settings: SettingsStore,
  private val box: SecretBox,
  private val oidc: OidcClient,
  private val now: () -> Long = System::currentTimeMillis,
) : AuthorizationSource {
  private val mutex = Mutex()
  private var loaded = false
  private var method: AuthMethod = AuthMethod.None
  private var credential: Credential? = null

  private val _needsSignIn = MutableStateFlow(false)

  /** True when the stored sign-in was refused and the user has to sign in again. */
  val needsSignIn: StateFlow<Boolean> = _needsSignIn.asStateFlow()

  private val _redirects = MutableSharedFlow<String>(extraBufferCapacity = 1)

  /** OIDC redirects MainActivity received, for the screen that started the sign-in. */
  val redirects: SharedFlow<String> = _redirects.asSharedFlow()

  fun deliverRedirect(uri: String) {
    _redirects.tryEmit(uri)
  }

  suspend fun method(): AuthMethod = mutex.withLock { load(); method }

  /** Saves a method and the credential obtained for it, and clears [needsSignIn]. */
  suspend fun save(method: AuthMethod, credential: Credential?) = mutex.withLock {
    val sealed = credential?.let {
      Base64.encode(box.seal(STORAGE_JSON.encodeToString(Credential.serializer(), it).toByteArray()))
    }
    settings.saveSignIn(method.toJson().toString(), sealed)
    this.method = method
    this.credential = credential
    loaded = true
    _needsSignIn.value = false
  }

  /** Forgets the credential (the pairing is cleared separately) and its key. */
  suspend fun forget() = mutex.withLock {
    method = AuthMethod.None
    credential = null
    loaded = true
    _needsSignIn.value = false
    runCatching { box.destroy() }
  }

  override suspend fun header(): String? = mutex.withLock {
    load()
    if (method == AuthMethod.None) return@withLock null
    var cred = credential ?: return@withLock required()
    if (cred is Credential.Oidc && cred.expiresAt != 0L && cred.expiresAt - now() < REFRESH_MARGIN_MS) {
      cred = refreshLocked(cred) ?: return@withLock required()
    }
    cred.header()
  }

  override fun refused() {
    _needsSignIn.value = true
  }

  override suspend fun rejected(): Boolean = mutex.withLock {
    load()
    val cred = credential
    if (cred is Credential.Oidc && refreshLocked(cred) != null) return@withLock true
    _needsSignIn.value = true
    false
  }

  /** Refreshes; null if the provider refused, so a new sign-in is needed. Network errors propagate. */
  private suspend fun refreshLocked(cred: Credential.Oidc): Credential.Oidc? {
    val m = method as? AuthMethod.Oidc ?: return null
    return try {
      val fresh = oidc.refresh(m, cred)
      credential = fresh
      settings.saveSignIn(m.toJson().toString(), Base64.encode(box.seal(STORAGE_JSON.encodeToString(Credential.serializer(), fresh).toByteArray())))
      fresh
    } catch (_: SignInException) {
      null
    }
  }

  private fun required(): Nothing {
    _needsSignIn.value = true
    throw SignInRequiredException()
  }

  private suspend fun load() {
    if (loaded) return
    method = settings.authMethodJson()?.let(AuthMethod::fromJson) ?: AuthMethod.None
    credential = settings.sealedCredential()?.let { sealed ->
      runCatching {
        STORAGE_JSON.decodeFromString(Credential.serializer(), box.open(Base64.decode(sealed)).decodeToString())
      }.getOrNull()
    }
    loaded = true
    if (method != AuthMethod.None && credential == null) _needsSignIn.value = true
  }

  private companion object {
    /** Refresh this long before the token expires. */
    const val REFRESH_MARGIN_MS = 60_000L
    val STORAGE_JSON = Json { ignoreUnknownKeys = true }
  }
}
