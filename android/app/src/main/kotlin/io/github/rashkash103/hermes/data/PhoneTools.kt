package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.ServerRequest
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Where the phone is, as [PhoneLocation] reads it. */
data class Fix(val latitude: Double, val longitude: Double, val accuracyM: Int?, val ageS: Long, val address: String?)

/** A location, or why there's none, in words Hermes can pass on. */
sealed interface Located {
  data class Found(val fix: Fix) : Located
  data class Failed(val why: String) : Located
}

/** Hermes asking for something only the phone has; Allow has passed biometrics. */
data class ToolAsk(val requestId: String, val sessionId: String?, val ability: Ability, val payload: JsonObject) {
  val why: String get() = (payload["why"] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty().take(200)
}

/**
 * The phone's own abilities as Hermes tools (docs/device.md, "Phone tools"). The hermes-android
 * plugin's tool asks its "desktop half" with ctx.request_client, and Hermes sends the thread's viewers
 * plugin.request {plugin, name, payload}; this answers those for the abilities it knows, after the
 * user's Allow (with biometrics), or at once for one set to Don't ask. The answer goes only to that
 * tool, as data for the model. Anything else, another plugin's included, is declined, which passes
 * it on to the thread's next viewer. A routine's ask, with no app showing its thread, comes by push
 * instead (push/PhoneAskWork.kt).
 */
class PhoneTools(
  private val gateway: Gateway,
  private val scope: CoroutineScope,
  private val mode: suspend (Ability.Setting) -> DeviceMode,
  private val run: suspend (Ability, JsonObject) -> JsonObject,
) {
  private val _asks = MutableStateFlow<List<ToolAsk>>(emptyList())

  /** Asks waiting on the user, oldest first. */
  val asks: StateFlow<List<ToolAsk>> = _asks.asStateFlow()
  private val waiting = ConcurrentHashMap<String, ServerRequest>()
  private val _running = MutableStateFlow(0)

  /**
   * How many abilities are running now, their answers not yet sent: the app keeps its socket a
   * while after it's hidden for them, since Hermes drops a request whose viewer leaves.
   */
  val running: StateFlow<Int> = _running.asStateFlow()

  private suspend fun answer(r: ServerRequest, ability: Ability, payload: JsonObject) {
    _running.update { it + 1 }
    try {
      gateway.respond(r, run(ability, payload))
    } finally {
      _running.update { it - 1 }
    }
  }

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
    val ability = Ability.of(r.params.str("name"))
    if (ability == null) {
      gateway.decline(r)
      return
    }
    val payload = r.params["payload"] as? JsonObject ?: JsonObject(emptyMap())
    when (mode(ability.setting)) {
      DeviceMode.Off -> gateway.respond(r, ToolAnswer.failed(offText(ability)))
      DeviceMode.Always -> if (ability == Ability.Photo) queue(r, ability, payload) else answer(r, ability, payload)
      DeviceMode.Ask -> if (ability.asks) queue(r, ability, payload) else answer(r, ability, payload)
    }
  }

  private fun queue(r: ServerRequest, ability: Ability, payload: JsonObject) {
    waiting[r.id] = r
    _asks.update { it + ToolAsk(r.id, r.sessionId, ability, payload) }
  }

  /** The user's answer to [ask]: Allow (after biometrics) runs it; no refuses it. */
  fun decide(ask: ToolAsk, allow: Boolean) {
    val r = take(ask) ?: return
    if (!allow) {
      gateway.respond(r, ToolAnswer.failed(refusedText(ask.ability)))
      return
    }
    _running.update { it + 1 }
    scope.launch {
      try {
        gateway.respond(r, run(ask.ability, ask.payload))
      } finally {
        _running.update { it - 1 }
      }
    }
  }

  /** Answers [ask] with what the user gave in the app, such as a photo they picked. */
  fun answer(ask: ToolAsk, answer: JsonObject) {
    take(ask)?.let { gateway.respond(it, answer) }
  }

  /** The user said yes, but Android's permission is off. */
  fun noPermission(ask: ToolAsk) {
    take(ask)?.let { gateway.respond(it, ToolAnswer.failed("The user didn't give the Hermes app Android's permission for that.")) }
  }

  private fun take(ask: ToolAsk): ServerRequest? {
    _asks.update { list -> list.filterNot { it.requestId == ask.requestId } }
    return waiting.remove(ask.requestId)
  }

  companion object {
    /** A plugin.request from this app's own plugin, which the app answers or declines itself. */
    fun isOurs(r: ServerRequest) = r.method == "plugin.request" && r.params.str("plugin") == "hermes-android"

    fun offText(a: Ability) = "The user turned ${what(a)} off in the Hermes app's settings."

    fun refusedText(a: Ability) = when (a) {
      Ability.Location -> "The user didn't share their location."
      Ability.Photo -> "The user didn't pick a photo."
      else -> "The user didn't allow it."
    }

    private fun what(a: Ability) = when (a.setting) {
      Ability.Setting.Location -> "location sharing"
      Ability.Setting.Alarm -> "alarms from Hermes"
      Ability.Setting.Calendar -> "calendar access"
      Ability.Setting.Photo -> "photos for Hermes"
      Ability.Setting.Tasker -> "Tasker tasks"
    }

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
  }
}
