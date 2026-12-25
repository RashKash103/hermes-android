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

/**
 * One of Hermes' OAuth sign-ins to a model provider (provider.auth.changed): [stale] when it stopped
 * working. [command] is what to run where Hermes runs to sign in again.
 */
data class ProviderAuth(val provider: String, val label: String, val stale: Boolean, val reason: String?, val command: String) {
  /** Why it stopped, in words (hermes_cli/provider_auth_health.py StaleReason). */
  val why: String? get() = when (reason) {
    "refresh_rejected" -> "its renewal was refused"
    "expired_no_refresh" -> "it expired and can't renew itself"
    "api_rejected_401" -> "the provider turned it down"
    "missing_tokens" -> "its tokens are missing"
    "probe_unreachable" -> "the provider couldn't be reached to check it"
    else -> null
  }

  companion object {
    fun from(p: JsonObject): ProviderAuth? {
      val provider = p.string("provider")?.takeIf { it.isNotBlank() } ?: return null
      return ProviderAuth(
        provider,
        p.string("provider_label")?.takeIf { it.isNotBlank() } ?: provider,
        p.string("status") == "stale",
        p.string("reason"),
        p.string("cli_command").orEmpty(),
      )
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
  /** Hermes' provider sign-ins by provider, as it last said (provider.auth.status / .changed). */
  val providerAuth: Map<String, ProviderAuth> = emptyMap(),
  /** Stale sign-ins the user put away; one shows again if it recovers and goes stale anew. */
  val dismissedAuth: Set<String> = emptySet(),
) {
  /** Sign-ins that stopped working and aren't put away. */
  val staleAuth: List<ProviderAuth> get() = providerAuth.values.filter { it.stale && it.provider !in dismissedAuth }.sortedBy { it.label }
}

class GlobalEvents(private val gateway: Gateway, private val scope: CoroutineScope, private val settings: SettingsStore? = null) {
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
        // Each connection: what Hermes knows of its sign-ins now; changes come as events.
        if (e.type == "gateway.ready") scope.launch { loadProviderAuth() }
        _state.value.skin?.takeIf { it != before }?.let { settings?.cacheSkin(it) }
      }
    }
  }

  fun dismissChallenge() = _state.update { it.copy(challengeUrl = null, challengeMessage = null) }

  fun dismissSetupError() = _state.update { it.copy(setupError = null) }

  fun dismissAuth(provider: String) = _state.update { it.copy(dismissedAuth = it.dismissedAuth + provider) }

  private suspend fun loadProviderAuth() {
    val r = try {
      gateway.call("provider.auth.status") as? JsonObject
    } catch (e: kotlinx.coroutines.CancellationException) {
      throw e
    } catch (_: Exception) {
      null // an older Hermes or bridge: no banner
    } ?: return
    val all = runCatching { r["providers"] as kotlinx.serialization.json.JsonArray }.getOrNull().orEmpty()
      .mapNotNull { (it as? JsonObject)?.let(ProviderAuth::from) }
    _state.update { s -> s.copy(providerAuth = all.associateBy { it.provider }) }
  }

  /**
   * Asks Hermes to check [provider]'s sign-in again, after it was renewed where Hermes runs. Returns
   * whether it works now; the answer also comes as provider.auth.changed.
   */
  suspend fun recheckAuth(provider: String): Boolean {
    val health = try {
      (gateway.call("provider.auth.refresh", buildJsonObject { put("provider", provider) }) as? JsonObject)?.obj("health")
    } catch (e: kotlinx.coroutines.CancellationException) {
      throw e
    } catch (_: Exception) {
      null
    }?.let(ProviderAuth::from) ?: return false
    _state.update { s -> s.copy(providerAuth = s.providerAuth + (health.provider to health), dismissedAuth = s.dismissedAuth - health.provider) }
    return !health.stale
  }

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
        "provider.auth.changed" -> ProviderAuth.from(p)?.let { a ->
          // A sign-in that recovers may be put away again if it goes stale later.
          s.copy(providerAuth = s.providerAuth + (a.provider to a), dismissedAuth = if (a.stale) s.dismissedAuth else s.dismissedAuth - a.provider)
        } ?: s
        else -> s
      }
    }
  }
}
