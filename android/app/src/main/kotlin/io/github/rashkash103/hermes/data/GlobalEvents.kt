package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.GatewayEvent
import io.github.rashkash103.hermes.core.rpc.bool
import io.github.rashkash103.hermes.core.rpc.obj
import io.github.rashkash103.hermes.core.rpc.string
import kotlinx.coroutines.CoroutineScope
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

  companion object {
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

class GlobalEvents(private val gateway: Gateway, scope: CoroutineScope) {
  private val _state = MutableStateFlow(GlobalState())
  val state: StateFlow<GlobalState> = _state.asStateFlow()

  init {
    scope.launch { gateway.events.collect { e -> if (e.sessionId.isNullOrEmpty()) _state.update { reduce(it, e) } } }
  }

  fun dismissChallenge() = _state.update { it.copy(challengeUrl = null, challengeMessage = null) }

  fun dismissSetupError() = _state.update { it.copy(setupError = null) }

  companion object {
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
