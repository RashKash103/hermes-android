package io.github.rashkash103.hermes.push

import android.util.Log
import io.github.rashkash103.hermes.core.bridge.BridgeCredentials
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Gives the bridge this phone's push target. A failure is logged; the next start tries again. */
class PushTargets(
  private val credentials: suspend () -> BridgeCredentials?,
  private val setPush: suspend (BridgeCredentials, JsonObject) -> Unit,
  /** Told whether pushes will now reach this phone. */
  private val ready: (Boolean) -> Unit = {},
  private val warn: (String) -> Unit = { Log.w(TAG, it) },
) {
  /** [p256dh] and [auth] are the registration's WebPush keys: with them the bridge encrypts. */
  suspend fun unifiedPush(endpoint: String, p256dh: String?, auth: String?) = set(
    buildJsonObject {
      put("transport", "unifiedpush")
      put("endpoint", endpoint)
      if (p256dh != null && auth != null) {
        put("p256dh", p256dh)
        put("auth", auth)
      }
    },
  )

  suspend fun fcm(token: String) = set(buildJsonObject { put("transport", "fcm"); put("token", token) })

  suspend fun none() = set(buildJsonObject { put("transport", "none") })

  private suspend fun set(body: JsonObject): Boolean {
    val creds = credentials() ?: return false
    return runCatching { setPush(creds, body) }
      .onSuccess { ready((body["transport"] as? JsonPrimitive)?.content != "none") }
      .onFailure { warn("push target not saved: ${it.message}") }
      .isSuccess
  }

  private companion object {
    const val TAG = "HermesPush"
  }
}
