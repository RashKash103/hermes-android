package io.github.rashkash103.hermes.push

import io.github.rashkash103.hermes.core.rpc.GatewayJson
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/** One push from the bridge (contract/push-payload.schema.json): IDs only, never text. */
data class PushPayload(
  val kind: Kind,
  /** The notification's tag: a prompt and its clearing share it. */
  val id: String,
  val requestId: String? = null,
  val sessionId: String? = null,
) {
  enum class Kind(val wire: String) { Question("question"), Approval("approval"), Done("done"), Error("error"), Delivery("delivery"), Resolved("resolved") }

  companion object {
    private const val VERSION = 1

    /** FCM data messages carry the fields as strings. Null for anything this app doesn't know. */
    fun fromMap(data: Map<String, String>): PushPayload? =
      if (data["v"]?.toIntOrNull() != VERSION) null else of(data["kind"], data["id"], data["request_id"], data["session_id"])

    /** UnifiedPush carries the JSON body. */
    fun fromJson(bytes: ByteArray): PushPayload? {
      val o = runCatching { GatewayJson.parseToJsonElement(bytes.decodeToString()) as? JsonObject }.getOrNull() ?: return null
      fun s(k: String) = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
      if ((o["v"] as? JsonPrimitive)?.intOrNull != VERSION) return null
      return of(s("kind"), s("id"), s("request_id"), s("session_id"))
    }

    private fun of(kind: String?, id: String?, requestId: String?, sessionId: String?): PushPayload? {
      val k = Kind.entries.firstOrNull { it.wire == kind } ?: return null
      if (id.isNullOrEmpty() || id.length > 128) return null
      val request = requestId?.takeIf { it.isNotEmpty() && it.length <= 256 }
      val session = sessionId?.takeIf { it.isNotEmpty() && it.length <= 256 }
      return when (k) {
        Kind.Question, Kind.Approval, Kind.Resolved -> request?.let { PushPayload(k, id, it, session) }
        Kind.Done, Kind.Error, Kind.Delivery -> session?.let { PushPayload(k, id, request, it) }
      }
    }
  }
}
