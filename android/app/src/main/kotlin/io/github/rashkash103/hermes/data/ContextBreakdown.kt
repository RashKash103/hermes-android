package io.github.rashkash103.hermes.data

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.longOrNull

/**
 * What fills a thread's context window (session.context_breakdown): each part's estimated tokens,
 * and how much of the window the last prompt used.
 */
data class ContextBreakdown(
  val parts: List<Part>,
  val used: Long,
  val max: Long,
  val percent: Int,
  /** The figures are the gateway's estimate, not the provider's count. */
  val estimated: Boolean,
  val model: String,
  /** Hermes' own tally of prompt-cache misses in this thread (1.1); null from an older Hermes. */
  val cache: CacheMisses? = null,
) {
  data class Part(val id: String, val label: String, val tokens: Long)

  /**
   * agent/prompt_cache_lifecycle/miss.py: replies that read much less of the cached prompt than the
   * one before. [expected] ones Hermes caused itself (compaction, a model switch); [surprises] it
   * didn't, and cost [recached] prompt tokens read afresh. [lastCause] names the latest miss.
   */
  data class CacheMisses(
    val requests: Long,
    val expected: Long,
    val surprises: Long,
    val recached: Long,
    val lastCause: String?,
    val lastExpected: Boolean,
    val subagentSurprises: Long,
  ) {
    /** Why the latest miss happened, in words; null when Hermes named no cause. */
    val because: String? get() = lastCause?.let(::cause)

    companion object {
      fun of(o: JsonObject?): CacheMisses? {
        o ?: return null
        fun long(x: JsonObject?, k: String) = (x?.get(k) as? JsonPrimitive)?.longOrNull ?: 0L
        val last = o["last"] as? JsonObject
        return CacheMisses(
          long(o, "requests"),
          long(o, "expected"),
          long(o, "surprises"),
          long(o, "recached_tokens"),
          (last?.get("cause") as? JsonPrimitive)?.contentOrNull,
          (last?.get("kind") as? JsonPrimitive)?.contentOrNull == "expected",
          long(o["children"] as? JsonObject, "surprises"),
        )
      }

      fun cause(c: String): String = when (c) {
        "compaction" -> "Hermes compacted the thread"
        "route_change" -> "the model or its route changed"
        "new_session" -> "a new session started"
        "upstream_changed" -> "another provider server answered"
        "scope_changed" -> "the cache key changed"
        "tools_changed" -> "the tool list changed"
        "system_changed" -> "the system prompt changed"
        "history_changed" -> "an earlier message changed"
        "thinking_changed" -> "thinking was switched"
        "effort_changed" -> "the reasoning effort changed"
        "expired" -> "the cache had probably expired"
        else -> "nothing on Hermes' side changed"
      }
    }
  }

  /** Tokens the parts add up to (an estimate, near [used]). */
  val total: Long get() = parts.sumOf { it.tokens }

  companion object {
    fun of(o: JsonObject): ContextBreakdown {
      fun long(k: String) = (o[k] as? JsonPrimitive)?.longOrNull ?: (o[k] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()?.toLong() ?: 0L
      val parts = runCatching { o["categories"]!!.jsonArray }.getOrNull().orEmpty().mapNotNull { c ->
        val obj = c as? JsonObject ?: return@mapNotNull null
        val id = (obj["id"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
        val tokens = (obj["tokens"] as? JsonPrimitive)?.longOrNull ?: 0L
        Part(id, (obj["label"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: label(id), tokens)
      }.filter { it.tokens > 0 }.sortedByDescending { it.tokens }
      return ContextBreakdown(
        parts,
        long("context_used"),
        long("context_max"),
        long("context_percent").toInt().coerceIn(0, 100),
        (o["context_estimated"] as? JsonPrimitive)?.booleanOrNull ?: true,
        (o["model"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
        CacheMisses.of(o["prompt_cache_miss"] as? JsonObject),
      )
    }

    /** A name for a part Hermes sent without one. */
    fun label(id: String) = when (id) {
      "system_prompt" -> "System prompt"
      "tool_definitions" -> "Tools"
      "rules" -> "Rules and context files"
      "skills" -> "Skills"
      "mcp" -> "MCP tools"
      "subagent_definitions" -> "Subagents"
      "memory" -> "Memory"
      "conversation" -> "Conversation"
      else -> id.replace('_', ' ').replaceFirstChar { it.uppercase() }
    }

    /** 1234 -> "1.2k", 128000 -> "128k". */
    fun tokens(n: Long): String = when {
      n >= 1_000_000 -> String.format(java.util.Locale.US, "%.1fM", n / 1_000_000.0).replace(".0M", "M")
      n >= 10_000 -> "${n / 1000}k"
      n >= 1000 -> String.format(java.util.Locale.US, "%.1fk", n / 1000.0).replace(".0k", "k")
      else -> n.toString()
    }
  }
}

/** The context sheet: null in the screen's state while it's closed. */
data class ContextState(val loading: Boolean = true, val breakdown: ContextBreakdown? = null, val error: String? = null)
