package io.github.rashkash103.hermes.core.bridge

import android.content.Context
import android.security.KeyChain
import java.net.Socket
import java.security.KeyStore
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509TrustManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * A client certificate for a bridge behind a reverse proxy that asks for one (mutual TLS). The
 * certificate and its key stay in Android's credential store; the app keeps only the alias the
 * user picked, and the system grants it the key. Every connection to the bridge offers it: the
 * REST calls and the WebSocket share one HTTP client.
 */
class ClientCertificate(private val context: Context) {
  private val prefs = context.getSharedPreferences("client_certificate", Context.MODE_PRIVATE)
  private val _alias = MutableStateFlow(prefs.getString(ALIAS, null))

  /** The alias in the credential store, or null when no certificate is offered. */
  val alias: StateFlow<String?> = _alias.asStateFlow()

  @Volatile private var loaded: Loaded? = null

  private class Loaded(val alias: String, val key: PrivateKey, val chain: Array<X509Certificate>)

  /** Uses [alias] from now on (null: none). Open connections must be dropped by the caller. */
  fun choose(alias: String?) {
    prefs.edit().apply { if (alias == null) remove(ALIAS) else putString(ALIAS, alias) }.apply()
    loaded = null
    _alias.value = alias
  }

  /** The key and chain, read from the credential store once (a blocking call: TLS threads only). */
  private fun load(): Loaded? {
    val alias = _alias.value ?: return null
    loaded?.takeIf { it.alias == alias }?.let { return it }
    val key = runCatching { KeyChain.getPrivateKey(context, alias) }.getOrNull() ?: return null
    val chain = runCatching { KeyChain.getCertificateChain(context, alias) }.getOrNull() ?: return null
    return Loaded(alias, key, chain).also { loaded = it }
  }

  /** Offers the chosen certificate whenever a server asks for one; nothing otherwise. */
  val keyManager: X509ExtendedKeyManager = object : X509ExtendedKeyManager() {
    override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?) = load()?.alias

    override fun chooseEngineClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, engine: SSLEngine?) = load()?.alias

    override fun getCertificateChain(alias: String?) = load()?.takeIf { it.alias == alias }?.chain

    override fun getPrivateKey(alias: String?) = load()?.takeIf { it.alias == alias }?.key

    override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?) = load()?.let { arrayOf(it.alias) }

    override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null

    override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?): String? = null
  }

  companion object {
    private const val ALIAS = "alias"

    /** The platform's trust: servers are checked as usual, only the client side changes. */
    fun systemTrust(): X509TrustManager = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
      .apply { init(null as KeyStore?) }
      .trustManagers.filterIsInstance<X509TrustManager>().first()

    fun socketFactory(keyManager: X509ExtendedKeyManager, trust: X509TrustManager): SSLSocketFactory =
      SSLContext.getInstance("TLS").apply { init(arrayOf(keyManager), arrayOf(trust), null) }.socketFactory
  }
}
