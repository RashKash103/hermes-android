package io.github.rashkash103.hermes.core.auth

import io.github.rashkash103.hermes.core.rpc.GatewayJson
import io.github.rashkash103.hermes.core.rpc.long
import io.github.rashkash103.hermes.core.rpc.string
import java.io.IOException
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import kotlin.io.encoding.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request

/** The redirect URI registered with the provider; MainActivity receives it. */
const val OIDC_REDIRECT_URI = "io.github.rashkash103.hermes:/oauth2redirect"

/** A sign-in in progress: the browser is showing [url]. */
data class PendingSignIn(
  val method: AuthMethod.Oidc,
  val url: String,
  val state: String,
  val codeVerifier: String,
  val tokenEndpoint: String,
  val redirectUri: String,
)

/** The provider said no, or answered something this app can't use. [error] is the OAuth error code. */
class SignInException(val error: String, message: String) : Exception(message)

/**
 * The OpenID Connect authorization-code flow with PKCE for a public client (RFC 8252), on OkHttp.
 * The bridge verifies the tokens; this side only obtains and refreshes them.
 */
class OidcClient(
  private val client: OkHttpClient,
  private val random: SecureRandom = SecureRandom(),
  private val now: () -> Long = System::currentTimeMillis,
) {
  data class Endpoints(val authorization: String, val token: String)

  /** Reads {issuer}/.well-known/openid-configuration. */
  suspend fun discover(method: AuthMethod.Oidc): Endpoints = withContext(Dispatchers.IO) {
    val request = Request.Builder().url(method.issuer + "/.well-known/openid-configuration").get().build()
    val doc = client.newCall(request).execute().use { response ->
      if (!response.isSuccessful) throw IOException("The sign-in provider answered HTTP ${response.code}")
      runCatching { GatewayJson.parseToJsonElement(response.body.string()).jsonObject }
        .getOrElse { throw SignInException("bad_discovery", "The sign-in provider's configuration is unreadable.") }
    }
    if (doc.string("issuer")?.trimEnd('/') != method.issuer) {
      throw SignInException("bad_discovery", "The sign-in provider names a different issuer.")
    }
    val auth = doc.string("authorization_endpoint")?.takeIf(AuthMethod::isSecureUrl)
    val token = doc.string("token_endpoint")?.takeIf(AuthMethod::isSecureUrl)
    if (auth == null || token == null) {
      throw SignInException("bad_discovery", "The sign-in provider's configuration is missing its endpoints.")
    }
    Endpoints(auth, token)
  }

  /** Builds the authorization URL to open in the browser. */
  fun begin(method: AuthMethod.Oidc, endpoints: Endpoints, redirectUri: String = OIDC_REDIRECT_URI): PendingSignIn {
    val verifier = randomToken(48)
    val state = randomToken(24)
    val challenge = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)
      .encode(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))
    val query = listOf(
      "response_type" to "code",
      "client_id" to method.clientId,
      "redirect_uri" to redirectUri,
      "scope" to method.scopes.joinToString(" "),
      "state" to state,
      "code_challenge" to challenge,
      "code_challenge_method" to "S256",
    ).joinToString("&") { (k, v) -> "$k=${encode(v)}" }
    val sep = if ('?' in endpoints.authorization) '&' else '?'
    return PendingSignIn(method, endpoints.authorization + sep + query, state, verifier, endpoints.token, redirectUri)
  }

  /** Finishes a sign-in from the redirect the browser delivered. */
  suspend fun complete(pending: PendingSignIn, redirect: String): Credential.Oidc {
    val query = parseQuery(redirect)
    query["error"]?.let { error ->
      throw SignInException(error, query["error_description"]?.takeIf { it.isNotBlank() } ?: describe(error))
    }
    if (query["state"] != pending.state) {
      throw SignInException("state_mismatch", "That sign-in didn't come from this app. Try again.")
    }
    val code = query["code"]?.takeIf { it.isNotEmpty() }
      ?: throw SignInException("no_code", "The sign-in provider didn't return a code.")
    val form = FormBody.Builder()
      .add("grant_type", "authorization_code")
      .add("code", code)
      .add("redirect_uri", pending.redirectUri)
      .add("client_id", pending.method.clientId)
      .add("code_verifier", pending.codeVerifier)
      .build()
    return tokenRequest(pending.tokenEndpoint, form, pending.method.bearer, previousRefresh = null)
  }

  /** Exchanges the refresh token for new tokens. Throws [SignInException] if the provider refuses it. */
  suspend fun refresh(method: AuthMethod.Oidc, credential: Credential.Oidc): Credential.Oidc {
    val refreshToken = credential.refreshToken
      ?: throw SignInException("invalid_grant", "This sign-in can't be renewed.")
    val form = FormBody.Builder()
      .add("grant_type", "refresh_token")
      .add("refresh_token", refreshToken)
      .add("client_id", method.clientId)
      .add("scope", method.scopes.joinToString(" "))
      .build()
    return tokenRequest(credential.tokenEndpoint, form, method.bearer, previousRefresh = refreshToken)
  }

  private suspend fun tokenRequest(endpoint: String, form: FormBody, bearer: String, previousRefresh: String?) =
    withContext(Dispatchers.IO) {
      val request = Request.Builder().url(endpoint).post(form).header("Accept", "application/json").build()
      client.newCall(request).execute().use { response ->
        val body = runCatching { GatewayJson.parseToJsonElement(response.body.string()).jsonObject }.getOrNull()
        if (!response.isSuccessful) {
          // 4xx with an OAuth error is a refusal; anything else is worth retrying later.
          val error = body?.string("error")
          if (response.code in 400..499 && error != null) {
            throw SignInException(error, body.string("error_description")?.takeIf { it.isNotBlank() } ?: describe(error))
          }
          throw IOException("The sign-in provider answered HTTP ${response.code}")
        }
        body ?: throw IOException("The sign-in provider's answer is unreadable")
        credentialFrom(body, endpoint, bearer, previousRefresh)
      }
    }

  private fun credentialFrom(body: JsonObject, endpoint: String, bearer: String, previousRefresh: String?): Credential.Oidc {
    val access = body.string("access_token") ?: throw SignInException("no_token", "The sign-in provider returned no token.")
    val id = body.string("id_token")
    if (bearer == "id_token" && id == null) {
      throw SignInException("no_token", "The sign-in provider returned no ID token. Is the openid scope allowed?")
    }
    val expiresAt = when (bearer) {
      "id_token" -> jwtExpiry(id!!)
      else -> body.long("expires_in")?.let { now() + it * 1000 }
    } ?: 0
    return Credential.Oidc(
      tokenEndpoint = endpoint,
      accessToken = access,
      idToken = id,
      // Providers that don't rotate refresh tokens leave it out of the refresh answer.
      refreshToken = body.string("refresh_token") ?: previousRefresh,
      expiresAt = expiresAt,
      bearer = bearer,
    )
  }

  private fun randomToken(bytes: Int): String =
    Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT).encode(ByteArray(bytes).also(random::nextBytes))

  companion object {
    /** The exp claim of a JWT in epoch milliseconds, without verifying it (the bridge does). */
    fun jwtExpiry(jwt: String): Long? = runCatching {
      val payload = jwt.split('.')[1]
      val json = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT_OPTIONAL).decode(payload).decodeToString()
      GatewayJson.parseToJsonElement(json).jsonObject.long("exp")?.times(1000)
    }.getOrNull()

    fun parseQuery(uri: String): Map<String, String> {
      val raw = runCatching { URI(uri).rawQuery }.getOrNull() ?: return emptyMap()
      return raw.split('&').filter { it.isNotEmpty() }.associate {
        val (k, v) = it.split('=', limit = 2).let { p -> p[0] to p.getOrElse(1) { "" } }
        decode(k) to decode(v)
      }
    }

    private fun encode(s: String) = URLEncoder.encode(s, Charsets.UTF_8).replace("+", "%20")

    private fun decode(s: String) = URLDecoder.decode(s, Charsets.UTF_8)

    fun describe(error: String) = when (error) {
      "access_denied" -> "Sign-in was cancelled or not allowed."
      "invalid_grant" -> "Your sign-in has expired."
      "invalid_client", "unauthorized_client" -> "The sign-in provider doesn't recognise this app. Check the client ID."
      "invalid_scope" -> "The sign-in provider refused the requested scopes."
      else -> "The sign-in provider refused: $error"
    }
  }
}
