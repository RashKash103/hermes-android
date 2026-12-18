package io.github.rashkash103.hermes.core.auth

import kotlin.io.encoding.Base64
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** What the app holds to sign in. Stored only encrypted (see [SecretBox]). */
@Serializable
sealed interface Credential {
  /** The Authorization header value. */
  fun header(): String

  @Serializable
  @SerialName("oidc")
  data class Oidc(
    @SerialName("token_endpoint") val tokenEndpoint: String,
    @SerialName("access_token") val accessToken: String,
    @SerialName("id_token") val idToken: String? = null,
    @SerialName("refresh_token") val refreshToken: String? = null,
    /** When the bearer token expires, in epoch milliseconds; 0 if unknown. */
    @SerialName("expires_at") val expiresAt: Long = 0,
    val bearer: String = "id_token",
  ) : Credential {
    val bearerToken: String get() = if (bearer == "access_token") accessToken else idToken ?: accessToken

    override fun header() = "Bearer $bearerToken"

    override fun toString() = "Oidc(expiresAt=$expiresAt, refreshable=${refreshToken != null})"
  }

  @Serializable
  @SerialName("token")
  data class Token(val token: String) : Credential {
    override fun header() = "Bearer $token"

    override fun toString() = "Token(…)"
  }

  @Serializable
  @SerialName("basic")
  data class Basic(val user: String, val password: String) : Credential {
    override fun header() = "Basic " + Base64.encode("$user:$password".toByteArray(Charsets.UTF_8))

    override fun toString() = "Basic($user, …)"
  }
}
