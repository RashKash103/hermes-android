package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.GatewayEvent
import io.github.rashkash103.hermes.core.rpc.bool
import io.github.rashkash103.hermes.core.rpc.obj
import io.github.rashkash103.hermes.core.rpc.string
import io.github.rashkash103.hermes.core.rpc.GatewayJson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject

/** Hermes' skin (tui_gateway/contracts SkinPayload): the colours the optional Hermes theme is built from. */
data class HermesSkin(val name: String, val colors: Map<String, String>, val lightColors: Map<String, String>, val darkColors: Map<String, String>) {
  /** The accent the Material scheme is seeded from, as #RRGGBB, if the skin names one. */
  fun accent(dark: Boolean): String? {
    val sets = if (dark) listOf(darkColors, colors) else listOf(lightColors, colors)
    return sets.firstNotNullOfOrNull { set -> ACCENT_KEYS.firstNotNullOfOrNull { set[it] } }?.takeIf { HEX.matches(it) }
  }

  /** Name and the two accents, which is all the theme needs; kept in settings between launches. */
  fun encode(): String = GatewayJson.encodeToString(
    JsonObject.serializer(),
    buildJsonObject {
      put("name", name)
      accent(false)?.let { put("light", it) }
      accent(true)?.let { put("dark", it) }
    },
  )

  companion object {
    fun decode(s: String): HermesSkin? = runCatching {
      val o = GatewayJson.parseToJsonElement(s).jsonObject
      val light = listOfNotNull(o.string("light")?.let { "primary" to it }).toMap()
      val dark = listOfNotNull(o.string("dark")?.let { "primary" to it }).toMap()
      HermesSkin(o.string("name") ?: return null, emptyMap(), light, dark)
    }.getOrNull()

    private val ACCENT_KEYS = listOf("primary", "accent", "brand", "banner_title", "ui_accent")
    private val HEX = Regex("#[0-9a-fA-F]{6}")

    fun from(p: JsonObject): HermesSkin? {
      val name = p.string("name") ?: return null
      return HermesSkin(name, Payloads.attrs(p.obj("colors")), Payloads.attrs(p.obj("light_colors")), Payloads.attrs(p.obj("dark_colors")))
    }
  }
}

/** Hermes' own screen for computer use (display.status / display.lease). */
data class HermesDisplay(val running: Boolean, val heldByHuman: Boolean)

/** App-wide state from Hermes' broadcasts (events with no session). See [EventCatalog]. */
data class GlobalState(
  val skin: HermesSkin? = null,
  /** Hermes' last thinking phrase per running session this phone hears from, for the thread list. */
  val thinking: Map<String, String> = emptyMap(),
  val setupError: String? = null,
  /** A browser check Nous Portal wants before the free tier works: the URL to open. */
  val challengeUrl: String? = null,
  val challengeMessage: String? = null,
  val display: HermesDisplay? = null,
  /** Bumped when Hermes says a list changed, so screens showing it reload. */
  val skillsVersion: Int = 0,
  val cronVersion: Int = 0,
  val platformsVersion: Int = 0,
  val pairingVersion: Int = 0,
  /** plugin.<id>.<event> broadcasts, newest payload per key. */
  val pluginBroadcasts: Map<String, JsonObject> = emptyMap(),
)

class GlobalEvents(private val gateway: Gateway, scope: CoroutineScope, private val settings: SettingsStore? = null) {
  private val _state = MutableStateFlow(GlobalState())
  val state: StateFlow<GlobalState> = _state.asStateFlow()

  init {
    scope.launch {
      settings?.cachedSkin?.first()?.let { cached -> _state.update { if (it.skin == null) it.copy(skin = cached) else it } }
    }
    scope.launch {
      gateway.events.collect { e ->
        val sid = e.sessionId
        if (!sid.isNullOrEmpty()) {
          if (e.type in THINKING_SIGNALS) _state.update { thinking(it, sid, e) }
          return@collect
        }
        val before = _state.value.skin
        _state.update { reduce(it, e) }
        _state.value.skin?.takeIf { it != before }?.let { settings?.cacheSkin(it) }
      }
    }
  }

  fun dismissChallenge() = _state.update { it.copy(challengeUrl = null, challengeMessage = null) }

  fun dismissSetupError() = _state.update { it.copy(setupError = null) }

  companion object {
    /** The phrase comes with thinking.delta and goes when the turn does. */
    val THINKING_SIGNALS = setOf("thinking.delta", "message.start", "message.complete")

    fun thinking(s: GlobalState, sessionId: String, e: GatewayEvent): GlobalState {
      val text = e.payload.string("text")?.takeIf { e.type == "thinking.delta" && it.isNotBlank() }
      return s.copy(thinking = if (text != null) s.thinking + (sessionId to text) else s.thinking - sessionId)
    }

    fun reduce(s: GlobalState, e: GatewayEvent): GlobalState {
      val p = e.payload
      if (e.type.startsWith("plugin.") && e.type.count { it == '.' } >= 2 && e.type != "plugin.card") {
        return s.copy(pluginBroadcasts = s.pluginBroadcasts + (e.type.removePrefix("plugin.") to p))
      }
      return when (e.type) {
        "gateway.ready" -> p.obj("skin")?.let(HermesSkin::from)?.let { s.copy(skin = it) } ?: s
        "skin.changed" -> s.copy(skin = HermesSkin.from(p) ?: s.skin)
        "setup.ready" -> s.copy(setupError = p.string("error")?.takeIf { it.isNotBlank() })
        "free_tier.challenge" -> {
          val url = p.string("url")?.takeIf { it.startsWith("https://") } ?: return s
          s.copy(challengeUrl = url, challengeMessage = p.string("message"))
        }
        "display.status" -> s.copy(display = HermesDisplay(p.bool("running") == true, s.display?.heldByHuman == true))
        "display.lease" -> s.copy(display = (s.display ?: HermesDisplay(true, false)).copy(heldByHuman = p.obj("lease")?.string("holder") == "human"))
        "skills.changed" -> s.copy(skillsVersion = s.skillsVersion + 1)
        "cron.changed" -> s.copy(cronVersion = s.cronVersion + 1)
        "platforms.changed" -> s.copy(platformsVersion = s.platformsVersion + 1)
        "pairing.changed" -> s.copy(pairingVersion = s.pairingVersion + 1)
        else -> s
      }
    }
  }
}
