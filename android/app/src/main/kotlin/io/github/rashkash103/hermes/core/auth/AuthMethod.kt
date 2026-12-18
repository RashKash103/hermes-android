package io.github.rashkash103.hermes.core.auth

import io.github.rashkash103.hermes.core.rpc.GatewayJson
import io.github.rashkash103.hermes.core.rpc.array
import io.github.rashkash103.hermes.core.rpc.string
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * The sign-in a bridge asks for besides the device signature (contract/bridge-api.yaml,
 * "Sign-in"). The same methods as the Hermes web app: an OpenID Connect provider, a shared
 * token, or a username and password.
 */
sealed interface AuthMethod {
  /** No sign-in: the bridge is reachable only over a VPN. */
  data object None : AuthMethod

  data class Oidc(
    val issuer: String,
    val clientId: String,
    val scopes: List<String> = DEFAULT_SCOPES,
    /** Which token goes in the Authorization header: "id_token" or "access_token". */
    val bearer: String = "id_token",
  ) : AuthMethod {
    /** The issuer's host, to name it in the UI. */
    val host: String get() = runCatching { java.net.URI(issuer).host }.getOrNull() ?: issuer
  }

  data object Token : AuthMethod

  data object Basic : AuthMethod

  fun toJson(): JsonObject = buildJsonObject {
    when (this@AuthMethod) {
      None -> put("type", "none")
      Token -> put("type", "token")
      Basic -> put("type", "basic")
      is Oidc -> {
        put("type", "oidc")
        put("issuer", issuer)
        put("client_id", clientId)
        putJsonArray("scopes") { scopes.forEach { add(JsonPrimitive(it)) } }
        put("bearer", bearer)
      }
    }
  }

  companion object {
    val DEFAULT_SCOPES = listOf("openid", "profile", "offline_access")

    /** From GET /v1/auth or stored settings. Null if it is not a method this app knows. */
    fun fromJson(json: JsonObject): AuthMethod? = when (json.string("type")) {
      "none" -> None
      "token" -> Token
      "basic" -> Basic
      "oidc" -> oidc(
        json.string("issuer"),
        json.string("client_id"),
        json.array("scopes")?.mapNotNull { (it as? JsonPrimitive)?.content },
        json.string("bearer"),
      )
      else -> null
    }

    fun fromJson(text: String): AuthMethod? =
      runCatching { fromJson(GatewayJson.parseToJsonElement(text).jsonObject) }.getOrNull()

    /** From a pairing code's query. Null means the code names no sign-in (older bridges too). */
    fun fromInvite(query: Map<String, String>): AuthMethod? = when (query["auth"]) {
      null, "", "none" -> null
      "token" -> Token
      "basic" -> Basic
      "oidc" -> oidc(query["issuer"], query["client_id"], query["scopes"]?.split(' '), query["bearer"])
      else -> null
    }

    /** Builds an OIDC method, or null if the issuer is not https or the client ID is missing. */
    fun oidc(issuer: String?, clientId: String?, scopes: List<String>?, bearer: String?): Oidc? {
      val iss = issuer?.trim()?.trimEnd('/')?.takeIf(::isSecureUrl) ?: return null
      val client = clientId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
      val sc = scopes?.map { it.trim() }?.filter { it.isNotEmpty() }?.takeIf { it.isNotEmpty() } ?: DEFAULT_SCOPES
      val kind = when (bearer) {
        null, "", "id_token" -> "id_token"
        "access_token" -> "access_token"
        else -> return null
      }
      return Oidc(iss, client, if ("openid" in sc) sc else listOf("openid") + sc, kind)
    }

    /** https, or http only to the emulator's host loopback and localhost during development. */
    fun isSecureUrl(url: String): Boolean {
      val parsed = runCatching { java.net.URI(url) }.getOrNull() ?: return false
      return when (parsed.scheme) {
        "https" -> !parsed.host.isNullOrEmpty()
        "http" -> parsed.host in setOf("10.0.2.2", "localhost", "127.0.0.1")
        else -> false
      }
    }
  }
}
