package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.bool
import io.github.rashkash103.hermes.core.rpc.double
import io.github.rashkash103.hermes.core.rpc.long
import io.github.rashkash103.hermes.core.rpc.obj
import io.github.rashkash103.hermes.core.rpc.objects
import io.github.rashkash103.hermes.core.rpc.string
import io.github.rashkash103.hermes.core.rpc.strings
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Lenient parsers for gateway payloads. Hermes' contract is an open model in places; unknown fields
 * are ignored and missing ones fall back, so a newer Hermes doesn't break the app.
 * Shapes: docs/spikes/events.md (section per event).
 */
internal object Payloads {
  /** Usage (gateway/session_usage.py tui_usage). */
  fun usage(u: JsonObject?): Usage? {
    u ?: return null
    return Usage(
      model = u.string("model"),
      input = u.long("input") ?: 0,
      output = u.long("output") ?: 0,
      reasoning = u.long("reasoning") ?: 0,
      total = u.long("total") ?: 0,
      calls = (u.long("calls") ?: 0).toInt(),
      contextUsed = u.long("context_used"),
      contextMax = u.long("context_max"),
      contextPercent = u.long("context_percent")?.toInt(),
      cacheHitPercent = u.long("cache_hit_pct")?.toInt(),
      costUsd = u.double("cost_usd"),
    )
  }

  private val TODO_STATUSES = setOf("pending", "in_progress", "completed", "cancelled")

  /** A todo snapshot; items without an id or content, or with an unknown status, are dropped as desktop does. */
  fun todos(items: List<JsonObject>, revision: Long): TodoList = TodoList(
    items.mapNotNull { t ->
      val id = t.string("id") ?: (t["id"] as? JsonPrimitive)?.content ?: return@mapNotNull null
      val content = t.string("content")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
      val status = t.string("status")?.takeIf { it in TODO_STATUSES } ?: return@mapNotNull null
      Todo(id, content, status, t.string("parent"))
    },
    revision,
  )

  fun control(c: JsonObject?): SessionControl? {
    c ?: return null
    val goal = c.obj("goal")?.let { g ->
      Goal(
        title = g.string("title").orEmpty(),
        status = g.string("status") ?: "active",
        turnsUsed = g.long("turns_used")?.toInt(),
        maxTurns = g.long("max_turns")?.toInt(),
        subgoals = g.strings("subgoals"),
        lastVerdict = g.string("last_verdict"),
        createdAt = (g["created_at"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toDoubleOrNull(),
      )
    }
    val loop = c.obj("loop")?.let { l ->
      Loop(
        prompt = l.string("prompt").orEmpty(),
        status = l.string("status") ?: "active",
        mode = l.string("mode"),
        // Hermes sends a float (3600.0), which longOrNull won't read.
        intervalSeconds = l.double("interval_seconds")?.toLong()?.takeIf { it > 0 && l.string("mode") != "self_paced" },
        ticksFired = l.long("ticks_fired")?.toInt(),
        nextDueAtMillis = l.double("next_due_at")?.let { (it * 1000).toLong() },
      )
    }
    val heartbeat = c.obj("heartbeat")?.let { h ->
      Heartbeat(h.string("prompt").orEmpty(), h.string("status") ?: "active", h.double("interval_seconds")?.toLong()?.takeIf { it > 0 }, h.long("fire_count")?.toInt())
    }
    return SessionControl(goal, loop, heartbeat, c.string("revision").orEmpty()).takeUnless { it.isEmpty }
  }

  fun reactions(list: List<JsonObject>): List<Reaction> =
    list.mapNotNull { r -> r.string("emoji")?.let { Reaction(it, byAgent = r.string("author") == "agent") } }

  fun labels(list: List<JsonObject>): List<ToolLabel> = list.mapNotNull { l ->
    val text = l.string("text") ?: listOfNotNull(l.string("app"), l.string("action")).joinToString(" · ").ifEmpty { null }
    text?.let { ToolLabel(l.string("kind") ?: "tool", it, l.string("app"), l.string("action"), l.string("emoji")) }
  }

  fun connectionTargets(list: List<JsonObject>): List<ConnectionTarget> = list.mapNotNull { t ->
    val name = t.string("name") ?: return@mapNotNull null
    ConnectionTarget(
      name = name,
      kind = t.string("kind") ?: "connector",
      action = t.string("action") ?: "connect",
      state = t.string("state") ?: "pending",
      detail = t.string("detail"),
      instructions = t.string("instructions"),
      connectUrl = t.string("connect_url")?.takeIf { it.startsWith("https://") || it.startsWith("http://") },
    )
  }

  /** A turn failure from message.complete's (or a stored row's) error_surface. */
  fun failure(key: String, message: String, surface: JsonObject?): TranscriptItem.TurnFailure {
    val limit = surface?.obj("usage_limit")
    val resetsAt = surface?.double("resets_at")?.let { (it * 1000).toLong() } ?: limit?.long("resets_at_ms")
    return TranscriptItem.TurnFailure(
      key = key,
      message = limit?.string("message")?.takeIf { it.isNotBlank() } ?: message,
      code = surface?.string("code"),
      retryable = surface?.bool("retryable") == true,
      resetsAtMillis = resetsAt,
      billingUrl = surface?.string("billing_url")?.takeIf { it.startsWith("https://") },
      suggestions = limit?.objects("suggestions").orEmpty().mapNotNull { s ->
        val model = s.string("model") ?: return@mapNotNull null
        ModelSuggestion(model, s.string("label") ?: model, s.string("provider"), s.string("note"))
      },
    )
  }

  /** The attrs of a plugin card's directive: string values only (gateway/plugin_cards.py). */
  fun attrs(o: JsonObject?): Map<String, String> =
    o?.entries?.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.takeIf { it.isString }?.content?.let { k to it } }?.toMap().orEmpty()

  /** A subagent from one subagent.* payload, merged into what is known about it. */
  fun subagent(type: String, p: JsonObject, known: Subagent?): Subagent {
    val id = subagentId(p)
    val base = known ?: Subagent(
      id = id,
      parentId = p.string("parent_id"),
      goal = p.string("goal").orEmpty(),
      index = (p.long("task_index") ?: 0).toInt(),
      count = (p.long("task_count") ?: 1).toInt(),
      status = "queued",
    )
    val merged = base.copy(
      model = p.string("model") ?: base.model,
      childSessionId = p.string("child_session_id") ?: base.childSessionId,
      openable = base.openable || p.string("subagent_id") != null,
      inputTokens = p.long("input_tokens") ?: base.inputTokens,
      outputTokens = p.long("output_tokens") ?: base.outputTokens,
      filesRead = p.strings("files_read").ifEmpty { base.filesRead },
      filesWritten = p.strings("files_written").ifEmpty { base.filesWritten },
    )
    return when (type) {
      "subagent.spawn_requested" -> merged
      "subagent.start" -> merged.copy(status = if (merged.finished) merged.status else "running")
      "subagent.tool" -> {
        val line = listOfNotNull(p.string("tool_name"), p.string("tool_preview") ?: p.string("text")).joinToString("  ")
        merged.copy(status = if (merged.finished) merged.status else "running", tools = (merged.tools + line).takeLast(MAX_LINES))
      }
      "subagent.progress" -> {
        val line = p.string("text") ?: return merged
        merged.copy(tools = (merged.tools + line).takeLast(MAX_LINES))
      }
      "subagent.thinking" -> merged.copy(thinking = (merged.thinking + p.string("text").orEmpty()).takeLast(MAX_THINKING))
      "subagent.complete" -> merged.copy(
        status = p.string("status") ?: "completed",
        background = false,
        summary = p.string("summary") ?: p.string("text") ?: merged.summary,
        durationSeconds = p.double("duration_seconds") ?: merged.durationSeconds,
      )
      else -> merged
    }
  }

  /** Desktop's fallback key when a child has no id (gateway-event.ts). */
  fun subagentId(p: JsonObject): String =
    p.string("subagent_id") ?: "${p.string("parent_id") ?: "root"}:${p.long("task_index") ?: 0}:${p.string("goal").orEmpty()}"

  const val MAX_LINES = 50
  const val MAX_THINKING = 8_000
}
