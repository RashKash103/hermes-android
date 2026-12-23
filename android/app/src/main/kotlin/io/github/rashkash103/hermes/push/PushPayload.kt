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
  /** A progress tracker's ref, for [Kind.Progress]. */
  val ref: String? = null,
  /** For [Kind.Status]: whether Hermes is back (up) or going down. */
  val up: Boolean? = null,
) {
  enum class Kind(val wire: String) {
    Question("question"), Approval("approval"), Done("done"), Error("error"), Delivery("delivery"), Resolved("resolved"), Progress("progress"), Phone("phone"),
    Status("status"),
  }

  companion object {
    private const val VERSION = 1

    /** FCM data messages carry the fields as strings. Null for anything this app doesn't know. */
    fun fromMap(data: Map<String, String>): PushPayload? =
      if (data["v"]?.toIntOrNull() != VERSION) null else of(data["kind"], data["id"], data["request_id"], data["session_id"], data["ref"], data["state"])

    /** UnifiedPush carries the JSON body. */
    fun fromJson(bytes: ByteArray): PushPayload? {
      val o = runCatching { GatewayJson.parseToJsonElement(bytes.decodeToString()) as? JsonObject }.getOrNull() ?: return null
      fun s(k: String) = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
      if ((o["v"] as? JsonPrimitive)?.intOrNull != VERSION) return null
      return of(s("kind"), s("id"), s("request_id"), s("session_id"), s("ref"), s("state"))
    }

    private val REF = Regex("^[0-9a-f]{16}$")

    private fun of(kind: String?, id: String?, requestId: String?, sessionId: String?, ref: String?, state: String? = null): PushPayload? {
      val k = Kind.entries.firstOrNull { it.wire == kind } ?: return null
      if (id.isNullOrEmpty() || id.length > 128) return null
      val request = requestId?.takeIf { it.isNotEmpty() && it.length <= 256 }
      val session = sessionId?.takeIf { it.isNotEmpty() && it.length <= 256 }
      return when (k) {
        Kind.Question, Kind.Approval, Kind.Resolved -> request?.let { PushPayload(k, id, it, session) }
        Kind.Done, Kind.Error, Kind.Delivery -> session?.let { PushPayload(k, id, request, it) }
        Kind.Progress -> ref?.takeIf { REF.matches(it) }?.let { PushPayload(k, id, sessionId = session, ref = it) }
        Kind.Phone -> request?.takeIf { REF.matches(it) }?.let { PushPayload(k, id, it) }
        Kind.Status -> when (state) {
          "up" -> PushPayload(k, id, up = true)
          "down" -> PushPayload(k, id, up = false)
          else -> null
        }
      }
    }
  }
}
