package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.bool
import io.github.rashkash103.hermes.core.rpc.obj
import io.github.rashkash103.hermes.core.rpc.objects
import io.github.rashkash103.hermes.core.rpc.string
import io.github.rashkash103.hermes.core.rpc.strings
import kotlinx.serialization.json.JsonObject

/** The model a session runs on, from its `info` (tui_gateway/contracts/common.py SessionLiveInfo). */
@kotlinx.serialization.Serializable
data class ModelRoute(val model: String, val provider: String, val reasoningEffort: String = "") {
  companion object {
    fun from(info: JsonObject): ModelRoute? {
      val model = info.string("model")?.takeIf { it.isNotBlank() } ?: return null
      return ModelRoute(model, info.string("provider").orEmpty(), info.string("reasoning_effort").orEmpty())
    }
  }
}

/** One model in the picker. [efforts] are the reasoning levels it takes; empty when it has none to pick. */
data class ModelChoice(
  val id: String,
  val provider: String,
  val reasoning: Boolean = false,
  val efforts: List<String> = emptyList(),
  val price: String? = null,
)

/** A provider's row in model.options. */
data class ProviderModels(
  val slug: String,
  val name: String,
  val models: List<ModelChoice>,
  val warning: String? = null,
)

/**
 * Custom endpoints' prices for the picker: [byModel] from each endpoint's own /models (provider slug
 * → model → label), and [typed], the one the user gave an endpoint for the rest of its models.
 */
data class EndpointPrices(
  val byModel: Map<String, Map<String, String>> = emptyMap(),
  val typed: Map<String, String> = emptyMap(),
)

/** The answer to model.options: the session's current route and every model it could switch to. */
data class ModelOptions(val current: ModelRoute?, val providers: List<ProviderModels>) {
  val count: Int get() = providers.sumOf { it.models.size }

  /** The picker is offered only when there's a choice to make. */
  val hasChoice: Boolean get() = count > 1

  /**
   * With [prices] (provider slug → model → label, from plugin.hermes-android.endpoint_prices) on the
   * models Hermes left unpriced: its picker prices custom endpoints' models only from known catalogs.
   */
  fun withPrices(prices: EndpointPrices): ModelOptions =
    if (prices.byModel.isEmpty() && prices.typed.isEmpty()) this
    else copy(
      providers = providers.map { p ->
        val own = prices.byModel[p.slug].orEmpty()
        val typed = prices.typed[p.slug]
        if (own.isEmpty() && typed == null) return@map p
        p.copy(models = p.models.map { m -> if (m.price == null) m.copy(price = own[m.id] ?: typed) else m })
      },
    )

  fun find(model: String, provider: String): ModelChoice? =
    providers.firstOrNull { it.slug == provider }?.models?.firstOrNull { it.id == model }
      ?: providers.flatMap { it.models }.firstOrNull { it.id == model }

  companion object {
    /** Parses model.options (gateway/session_config.py; contract config_free_tier_control.py). */
    fun parse(r: JsonObject): ModelOptions {
      val providers = r.objects("providers").mapNotNull { p ->
        val slug = p.string("slug") ?: return@mapNotNull null
        if (p.bool("authenticated") == false) return@mapNotNull null
        val unavailable = p.strings("unavailable_models").toSet()
        val caps = p.obj("capabilities")
        val pricing = p.obj("pricing")
        val models = p.strings("models").filter { it !in unavailable }.map { id ->
          val cap = caps?.obj(id)
          val price = pricing?.obj(id)
          ModelChoice(
            id = id,
            provider = slug,
            reasoning = cap?.bool("reasoning") == true,
            efforts = cap?.strings("reasoning_efforts").orEmpty(),
            price = price?.let(::priceLabel),
          )
        }
        if (models.isEmpty()) null else ProviderModels(slug, p.string("name") ?: slug, models, p.string("warning"))
      }
      val current = r.string("model")?.takeIf { it.isNotBlank() }?.let { ModelRoute(it, r.string("provider").orEmpty()) }
      return ModelOptions(current, providers)
    }

    /** "$3.00 in · $15.00 out" (per million tokens), or "Free", from a picker price entry. */
    fun priceLabel(price: JsonObject): String? = when {
      price.bool("free") == true -> "Free"
      else -> listOfNotNull(
        price.string("input")?.takeIf { it.isNotBlank() }?.let { "$it in" },
        price.string("output")?.takeIf { it.isNotBlank() }?.let { "$it out" },
      ).joinToString(" · ").ifEmpty { null }
    }

    /**
     * Parses plugin.hermes-android.endpoint_prices: `{prices: {slug: {model: entry}}, defaults: {slug: entry}}`,
     * the endpoint's own prices and the one the user typed.
     */
    fun parsePrices(r: JsonObject): EndpointPrices = EndpointPrices(
      byModel = r.obj("prices")?.mapNotNull { (slug, row) ->
        val models = (row as? JsonObject)?.mapNotNull { (id, p) -> (p as? JsonObject)?.let(::priceLabel)?.let { id to it } }?.toMap()
        if (models.isNullOrEmpty()) null else slug to models
      }?.toMap().orEmpty(),
      typed = r.obj("defaults")?.mapNotNull { (slug, p) -> (p as? JsonObject)?.let(::priceLabel)?.let { slug to it } }?.toMap().orEmpty(),
    )
  }
}

/** What a model switch came to. */
sealed interface ModelSwitch {
  data object Applied : ModelSwitch

  /**
   * Hermes wants a yes first (cost, data policy, a large context): resend with [token].
   * (gateway/session_mutation_model.py _selection_guard_refusal)
   */
  data class NeedsConfirmation(
    val model: String,
    val provider: String,
    val message: String,
    val warnings: List<Pair<String, String>>,
    val token: String,
  ) : ModelSwitch

  data class Failed(val message: String) : ModelSwitch
}
