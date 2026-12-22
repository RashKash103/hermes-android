package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.ServerRequest
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** Where the phone is, as [PhoneTools] gives it to Hermes. */
data class Fix(val latitude: Double, val longitude: Double, val accuracyM: Int?, val ageS: Long, val address: String?)

/** A location, or why there's none, in words Hermes can pass on. */
sealed interface Located {
  data class Found(val fix: Fix) : Located
  data class Failed(val why: String) : Located
}

/** Hermes asking for something only the phone has; Share has passed biometrics. */
data class ToolAsk(val requestId: String, val sessionId: String?, val tool: String, val why: String)

/**
 * The phone's own abilities as Hermes tools (docs/device.md, "Phone tools"). The hermes-android
 * plugin's tool asks its "desktop half" with ctx.request_client, and Hermes sends the thread's viewers
 * plugin.request {plugin, name, payload}; this answers those for the plugin's own names, after the
 * user's Share (with biometrics), or at once in Always mode. The answer goes only to that tool, as
 * data for the model. Anything else, another plugin's included, is declined, which passes it on to
 * the thread's next viewer.
 */
class PhoneTools(
  private val gateway: Gateway,
  private val scope: CoroutineScope,
  private val locationMode: Flow<DeviceMode>,
  private val locate: suspend () -> Located,
) {
  private val _asks = MutableStateFlow<List<ToolAsk>>(emptyList())

  /** Asks waiting on the user, oldest first. */
  val asks: StateFlow<List<ToolAsk>> = _asks.asStateFlow()
  private val waiting = ConcurrentHashMap<String, ServerRequest>()

  init {
    scope.launch { gateway.serverRequests.collect { if (isOurs(it)) handle(it) } }
    // A new socket: answers on the old one go nowhere, and Hermes doesn't ask again.
    scope.launch {
      gateway.connectedCount.collect {
        waiting.clear()
        _asks.value = emptyList()
      }
    }
  }

  private suspend fun handle(r: ServerRequest) {
    val name = r.params.str("name")
    if (name != LOCATION) {
      gateway.decline(r)
      return
    }
    when (locationMode.first()) {
      DeviceMode.Off -> gateway.respond(r, failed("The user turned location sharing off in the Hermes app."))
      DeviceMode.Always -> gateway.respond(r, answer(locate()))
      DeviceMode.Ask -> {
        waiting[r.id] = r
        val why = (r.params["payload"] as? JsonObject)?.str("why").orEmpty().take(200)
        _asks.update { it + ToolAsk(r.id, r.sessionId, LOCATION, why) }
      }
    }
  }

  /** The user's answer to [ask]: Share (after biometrics) or not. */
  fun decide(ask: ToolAsk, share: Boolean) {
    _asks.update { list -> list.filterNot { it.requestId == ask.requestId } }
    val r = waiting.remove(ask.requestId) ?: return
    if (!share) {
      gateway.respond(r, failed("The user didn't share their location."))
      return
    }
    scope.launch { gateway.respond(r, answer(locate())) }
  }

  /** The user said yes, but Android's location permission is off. */
  fun noPermission(ask: ToolAsk) {
    _asks.update { list -> list.filterNot { it.requestId == ask.requestId } }
    waiting.remove(ask.requestId)?.let { gateway.respond(it, failed(NO_PERMISSION)) }
  }

  private fun answer(l: Located): JsonObject = when (l) {
    is Located.Failed -> failed(l.why)
    is Located.Found -> buildJsonObject {
      put("ok", true)
      putJsonObject("value") {
        put("latitude", l.fix.latitude)
        put("longitude", l.fix.longitude)
        l.fix.accuracyM?.let { put("accuracy_m", it) }
        put("age_s", l.fix.ageS)
        l.fix.address?.takeIf { it.isNotBlank() }?.let { put("address", it.take(300)) }
      }
    }
  }

  private fun failed(why: String) = buildJsonObject {
    put("ok", false)
    put("error", why.take(500))
  }

  companion object {
    const val LOCATION = "location"
    const val NO_PERMISSION = "The Hermes app doesn't have Android's location permission. The user can allow it in the phone's settings."

    /** A plugin.request from this app's own plugin, which the app answers or declines itself. */
    fun isOurs(r: ServerRequest) = r.method == "plugin.request" && r.params.str("plugin") == "hermes-android"

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
  }
}
