package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.bool
import io.github.rashkash103.hermes.core.rpc.long
import io.github.rashkash103.hermes.core.rpc.string
import io.github.rashkash103.hermes.core.rpc.strings
import kotlinx.serialization.json.JsonObject

/**
 * A custom model endpoint Hermes has (plugin.hermes-android.endpoints): an OpenAI-, Anthropic- or
 * Responses-compatible server beyond Hermes' own providers. Never its key: whether one is set, and
 * its [KeyFingerprint]. Only the phone's own ([editable], providers.app-<name>) can be changed here.
 */
data class ModelEndpoint(
  val id: String,
  val name: String,
  val label: String,
  val baseUrl: String,
  /** chat_completions, anthropic_messages or codex_responses; empty: Hermes works it out. */
  val apiMode: String,
  val models: List<String>,
  /** 0: Hermes finds it. */
  val contextLength: Int,
  val keySet: Boolean,
  val fingerprint: String?,
  val editable: Boolean,
  /** The price the user typed, dollars per million tokens (input to output), for models the endpoint doesn't price. */
  val price: Pair<String, String>? = null,
) {
  companion object {
    fun parse(o: JsonObject): ModelEndpoint? {
      val id = o.string("id")?.takeIf { it.isNotBlank() } ?: return null
      val url = o.string("base_url")?.takeIf { it.isNotBlank() } ?: return null
      val key = o["key"] as? JsonObject
      return ModelEndpoint(
        id = id,
        name = o.string("name") ?: id,
        label = o.string("label")?.takeIf { it.isNotBlank() } ?: id,
        baseUrl = url,
        apiMode = o.string("api_mode").orEmpty(),
        models = o.strings("models"),
        contextLength = o.long("context_length")?.toInt() ?: 0,
        keySet = key?.bool("set") == true,
        fingerprint = key?.string("fingerprint")?.takeIf { KeyFingerprint.valid(it) },
        editable = o.bool("editable") == true,
        price = (o["price"] as? JsonObject)?.let { p ->
          val i = p.string("input")?.takeIf { EndpointDraft.PRICE.matches(it) }
          val out = p.string("output")?.takeIf { EndpointDraft.PRICE.matches(it) }
          if (i != null && out != null) i to out else null
        },
      )
    }
  }
}

/** The ways an endpoint can speak, as Hermes names them; "" lets Hermes work it out from the address. */
object EndpointApis {
  val all = listOf(
    "" to "Work it out",
    "chat_completions" to "OpenAI Chat Completions",
    "anthropic_messages" to "Anthropic Messages",
    "codex_responses" to "OpenAI Responses",
  )

  fun label(mode: String) = all.firstOrNull { it.first == mode }?.second ?: mode
}

/** What the endpoint form holds, before it becomes a request. */
data class EndpointDraft(
  val name: String = "",
  val label: String = "",
  val url: String = "",
  val apiMode: String = "",
  /** Model names, separated by commas, spaces or lines. */
  val models: String = "",
  /** Tokens, blank for Hermes to find. */
  val context: String = "",
  val key: String = "",
  val clearKey: Boolean = false,
  /** Dollars per million tokens, both blank when it has no price of its own. */
  val priceIn: String = "",
  val priceOut: String = "",
) {
  val modelList: List<String> get() = models.split(',', ' ', '\n', '\t').map { it.trim() }.filter { it.isNotEmpty() }.distinct()

  /** Why it can't be sent yet, or null when it can. */
  fun problem(): String? {
    val n = name.trim()
    val u = url.trim()
    return when {
      !NAME.matches(n) -> "A short name: lower-case letters, digits and '-'."
      label.trim().length > 48 -> "The label is up to 48 characters."
      !u.startsWith("https://") -> "The address starts with https://."
      u.length > 512 || u.any { it.isWhitespace() } -> "The address is one line, up to 512 characters."
      u.contains('@') || u.contains('?') || u.contains('#') -> "Put the key in its own field, not in the address."
      u.removePrefix("https://").substringBefore('/').isEmpty() -> "The address needs a host."
      modelList.size > 64 -> "Up to 64 models."
      modelList.any { !MODEL.matches(it) } -> "A model's name has no spaces or odd characters."
      context.isNotBlank() && context.trim().toIntOrNull()?.let { it in 1024..10_000_000 } != true -> "Context is 1,024 to 10,000,000 tokens, or blank."
      key.trim().length > 4096 -> "The key is too long."
      priceIn.isBlank() != priceOut.isBlank() -> "Give both prices, input and output, or neither."
      priceIn.isNotBlank() && (!PRICE.matches(price(priceIn)) || !PRICE.matches(price(priceOut))) ->
        "A price is dollars per million tokens, like 0.6, up to 9999."
      else -> null
    }
  }

  fun toRequest(): InstallRequest? {
    if (problem() != null) return null
    return InstallRequest(
      InstallRequest.Kind.ENDPOINT, InstallRequest.Action.ADD, name.trim(),
      url = url.trim().trimEnd('/'),
      key = key.trim().ifEmpty { null },
      label = label.trim().ifEmpty { null },
      apiMode = apiMode.ifEmpty { null },
      models = modelList,
      contextLength = context.trim().toIntOrNull() ?: 0,
      clearKey = clearKey && key.isBlank(),
      priceInput = priceIn.takeIf { it.isNotBlank() }?.let(::price),
      priceOutput = priceOut.takeIf { it.isNotBlank() }?.let(::price),
    )
  }

  companion object {
    private val NAME = Regex("^[a-z0-9][a-z0-9-]{0,31}$")
    private val MODEL = Regex("^[A-Za-z0-9][A-Za-z0-9._:/@+-]{0,127}$")

    /** A typed price as the bridge takes it: "0.6", no sign, up to 4 decimals. */
    val PRICE = Regex("^(0|[1-9][0-9]{0,3})(\\.[0-9]{1,4})?$")

    /** "$0.60" or " .6 " → "0.6"; "00.50" → "0.5"; what isn't a number is left for [PRICE] to refuse. */
    fun price(typed: String): String {
      val t = typed.trim().removePrefix("$").trim()
      val d = t.toBigDecimalOrNull() ?: return t
      if (d.signum() < 0) return t
      return d.stripTrailingZeros().toPlainString()
    }

    fun of(e: ModelEndpoint) = EndpointDraft(
      name = e.name, label = e.label.takeIf { it != e.name }.orEmpty(), url = e.baseUrl, apiMode = e.apiMode,
      models = e.models.joinToString(", "), context = if (e.contextLength > 0) e.contextLength.toString() else "",
      priceIn = e.price?.first.orEmpty(), priceOut = e.price?.second.orEmpty(),
    )

    /** A suggested name from an address's host: "ai.example.org" → "ai-example". */
    fun nameFor(url: String): String {
      val host = url.trim().removePrefix("https://").substringBefore('/').substringBefore(':').lowercase()
      val parts = host.split('.').filter { it.isNotEmpty() && it != "www" && it != "api" }
      val base = (if (parts.size > 1) parts.dropLast(1) else parts).joinToString("-")
      return base.replace(Regex("[^a-z0-9-]"), "-").trim('-').take(32).trimEnd('-')
    }
  }
}
