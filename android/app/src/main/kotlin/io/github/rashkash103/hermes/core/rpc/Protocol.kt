package io.github.rashkash103.hermes.core.rpc

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull

/**
 * Hermes gateway wire types. The app speaks the gateway's JSON-RPC directly
 * (docs/spikes/protocol.md); payloads are kept as JSON so new fields pass through.
 */
val GatewayJson = Json {
  ignoreUnknownKeys = true
  explicitNulls = false
  encodeDefaults = false
}

/** A `method: "event"` notification. */
data class GatewayEvent(
  val type: String,
  val sessionId: String?,
  val payload: JsonObject,
  val seq: Long?,
  val replayEpoch: String?,
  val executionGeneration: Long?,
) {
  companion object {
    fun parse(params: JsonObject): GatewayEvent? {
      val type = params.string("type") ?: return null
      return GatewayEvent(
        type = type,
        sessionId = params.string("session_id"),
        payload = params["payload"] as? JsonObject ?: JsonObject(emptyMap()),
        seq = params.long("seq"),
        replayEpoch = params.string("replay_epoch"),
        executionGeneration = params.long("execution_generation"),
      )
    }
  }
}

/** A server-to-client JSON-RPC request, such as `sudo` or `secret`. */
data class ServerRequest(val id: String, val method: String, val params: JsonObject) {
  val sessionId: String? get() = params.string("session_id")
}

/** A JSON-RPC error returned by the gateway or the bridge. */
class RpcException(val code: Int, override val message: String, val data: JsonObject?) : Exception(message) {
  /** The structured refusal reason, e.g. `stale_generation` or `approval_requires_signature`. */
  val reason: String? get() = data?.string("reason")

  /** A sentence for the user. Unknown reasons fall back to the gateway's message. */
  fun describe(): String = when (reason) {
    "not_found" -> "That thread no longer exists."
    "session_busy" -> "Hermes is still working on the last message."
    "stale_generation", "unknown_execution" -> "That run already finished."
    "runtime_draining", "runtime_retired" -> "Hermes is restarting. Try again in a moment."
    "permission_denied" -> "Hermes refused that request."
    "approval_requires_signature" -> "Answer the approval on its card. It needs your biometrics."
    "commands_not_allowed" -> "Type a command on its own to run it."
    "command_not_allowed" -> "That command can't run from the phone."
    "unsupported_command" -> data?.string("detail") ?: "Hermes can't run that command in this thread."
    "method_not_allowed", "setting_not_allowed", "operation_not_allowed", "credentials_not_allowed" ->
      "Your bridge doesn't allow that."
    else -> if (code == UNKNOWN_METHOD) "This Hermes version doesn't support that yet." else message
  }

  companion object {
    const val UNKNOWN_METHOD = -32601
  }
}

fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull
  ?: (this[key] as? JsonPrimitive)?.doubleOrNull?.toLong()

fun JsonObject.double(key: String): Double? = (this[key] as? JsonPrimitive)?.doubleOrNull

fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull

fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject

fun JsonObject.array(key: String): List<JsonElement> =
  (this[key]?.takeIf { it !is JsonNull })?.let { runCatching { it.jsonArray.toList() }.getOrNull() } ?: emptyList()

fun JsonObject.objects(key: String): List<JsonObject> = array(key).mapNotNull { it as? JsonObject }

fun JsonObject.strings(key: String): List<String> =
  array(key).mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }

fun JsonElement.asObject(): JsonObject = jsonObject
