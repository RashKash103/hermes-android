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

/** The answer to model.options: the session's current route and every model it could switch to. */
data class ModelOptions(val current: ModelRoute?, val providers: List<ProviderModels>) {
  val count: Int get() = providers.sumOf { it.models.size }

  /** The picker is offered only when there's a choice to make. */
  val hasChoice: Boolean get() = count > 1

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
            price = when {
              price == null -> null
              price.bool("free") == true -> "Free"
              else -> listOfNotNull(price.string("input")?.let { "$it in" }, price.string("output")?.let { "$it out" })
                .joinToString(" · ").ifEmpty { null }
            },
          )
        }
        if (models.isEmpty()) null else ProviderModels(slug, p.string("name") ?: slug, models, p.string("warning"))
      }
      val current = r.string("model")?.takeIf { it.isNotBlank() }?.let { ModelRoute(it, r.string("provider").orEmpty()) }
      return ModelOptions(current, providers)
    }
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
