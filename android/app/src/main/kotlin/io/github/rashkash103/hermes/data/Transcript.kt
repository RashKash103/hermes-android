package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.GatewayEvent
import io.github.rashkash103.hermes.core.rpc.bool
import io.github.rashkash103.hermes.core.rpc.double
import io.github.rashkash103.hermes.core.rpc.long
import io.github.rashkash103.hermes.core.rpc.obj
import io.github.rashkash103.hermes.core.rpc.objects
import io.github.rashkash103.hermes.core.rpc.string
import io.github.rashkash103.hermes.core.rpc.strings
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** One row in a thread. */
sealed interface TranscriptItem {
  val key: String

  data class User(override val key: String, val text: String, val pending: Boolean = false) : TranscriptItem

  data class Assistant(
    override val key: String,
    val text: String,
    val streaming: Boolean,
    val interrupted: Boolean = false,
  ) : TranscriptItem

  /**
   * The model's reasoning. [startedAt] is when the first part arrived (epoch ms, live turns only) and
   * [durationMillis] how long it lasted, set when it ends; both are null for history.
   */
  data class Thinking(
    override val key: String,
    val text: String,
    val streaming: Boolean,
    val startedAt: Long? = null,
    val durationMillis: Long? = null,
  ) : TranscriptItem

  data class Tool(
    override val key: String,
    val name: String,
    val summary: String,
    val args: JsonObject?,
    val status: ToolStatus,
    val output: String?,
    val durationSeconds: Double?,
  ) : TranscriptItem

  data class Approval(
    override val key: String,
    val promptId: String,
    val generation: Long,
    val command: String,
    val description: String,
    val choices: List<String>,
    val open: Boolean,
  ) : TranscriptItem

  data class Question(
    override val key: String,
    val promptId: String,
    val generation: Long,
    val question: String,
    val choices: List<String>,
    val multiSelect: Boolean,
    val open: Boolean,
    val answer: String? = null,
  ) : TranscriptItem

  /** A scheduled job's output mirrored into the thread ("[Cron delivery: <job>]"). */
  data class ScheduledDelivery(override val key: String, val jobName: String, val text: String) : TranscriptItem

  data class Notice(override val key: String, val text: String, val isError: Boolean) : TranscriptItem
}

enum class ToolStatus { Generating, Running, Succeeded, Failed }

/** The live state of one thread, built from a session snapshot and its event stream. */
data class Transcript(
  val sessionId: String,
  val title: String? = null,
  val items: List<TranscriptItem> = emptyList(),
  val running: Boolean = false,
  val executionGeneration: Long = 0,
  val revision: Long = 0,
  val lastSequence: Long = 0,
  val replayEpoch: String? = null,
  val model: ModelRoute? = null,
) {
  /** The turn's open approval or question, if any. */
  val openPrompt: TranscriptItem? get() = items.lastOrNull {
    (it is TranscriptItem.Approval && it.open) || (it is TranscriptItem.Question && it.open)
  }

  /** True while waiting for the first token of a reply. */
  val awaitingReply: Boolean get() = running && items.lastOrNull().let {
    it is TranscriptItem.User || it is TranscriptItem.Tool && it.status != ToolStatus.Generating && it.status != ToolStatus.Running
  }
}

object TranscriptReducer {
  private val cronPrefix = Regex("""^\[Cron delivery: (.+?)]\n""")

  /**
   * Builds a transcript from a session.create / session.resume snapshot. With display_projection
   * the gateway sends display_messages (tui_gateway/session_history.py): tool rows carry the name,
   * a preview and the args but not the output, and assistant rows carry their reasoning. Without
   * it only user and assistant text can be shown.
   */
  fun fromSnapshot(snapshot: JsonObject): Transcript {
    val sessionId = snapshot.string("session_id").orEmpty()
    val items = mutableListOf<TranscriptItem>()
    val display = snapshot["display_messages"] as? JsonArray
    val rows = if (display != null) snapshot.objects("display_messages") else snapshot.objects("messages")
    rows.forEachIndexed { index, m ->
      val key = "row-" + (m.long("row_id")?.toString() ?: "d$index")
      val content = if (display != null) m.string("text").orEmpty() else contentText(m)
      when (m.string("role")) {
        "user" -> {
          val cron = cronPrefix.find(content)
          items += if (cron != null) {
            TranscriptItem.ScheduledDelivery(key, cron.groupValues[1], content.substring(cron.range.last + 1))
          } else {
            TranscriptItem.User(key, content)
          }
        }
        "assistant" -> {
          val reasoning = m.string("reasoning") ?: m.string("reasoning_content")
          if (!reasoning.isNullOrBlank()) items += TranscriptItem.Thinking("$key-think", reasoning, streaming = false)
          if (content.isNotBlank()) items += TranscriptItem.Assistant(key, content, streaming = false)
        }
        "tool" -> if (display != null) {
          items += TranscriptItem.Tool(
            key = "tool-" + (m.string("tool_call_id") ?: "d$index"),
            name = m.string("name") ?: "tool",
            summary = m.string("context").orEmpty(),
            args = m.obj("args"),
            status = ToolStatus.Succeeded,
            output = m.string("content"),
            durationSeconds = null,
          )
        }
      }
    }
    snapshot.objects("prompts").forEach { p -> promptItem(p)?.let(items::add) }
    return Transcript(
      sessionId = sessionId,
      title = snapshot.obj("info")?.string("title"),
      items = items,
      running = snapshot.bool("running") ?: false,
      executionGeneration = snapshot.long("execution_generation") ?: 0,
      revision = snapshot.long("revision") ?: 0,
      lastSequence = snapshot.long("last_sequence") ?: 0,
      replayEpoch = snapshot.string("replay_epoch"),
      model = snapshot.obj("info")?.let(ModelRoute::from),
    )
  }

  /** Shows a message the user just sent until the gateway confirms the turn. */
  fun localSubmit(t: Transcript, submissionId: String, text: String): Transcript =
    t.copy(items = t.items + TranscriptItem.User("local-$submissionId", text, pending = true), running = true)

  /** Records the user's answer to a question and closes it, before the gateway confirms. */
  fun answered(t: Transcript, promptId: String, answer: String): Transcript = t.copy(
    items = t.items.map {
      if (it is TranscriptItem.Question && it.promptId == promptId) it.copy(open = false, answer = answer) else it
    },
  )

  /** Marks a local submission as failed to send. */
  fun submitFailed(t: Transcript, submissionId: String, reason: String): Transcript = t.copy(
    items = t.items.filterNot { it.key == "local-$submissionId" } +
      TranscriptItem.Notice("fail-$submissionId", "Not sent: $reason", isError = true),
    running = false,
  )

  /** Applies one event. Events already applied (by sequence number) are ignored. */
  fun apply(t: Transcript, e: GatewayEvent, now: Long = System.currentTimeMillis()): Transcript {
    if (e.sessionId != null && e.sessionId != t.sessionId) return t
    val seq = e.seq
    if (seq != null && e.replayEpoch == t.replayEpoch && seq <= t.lastSequence) return t
    val next = reduce(t, e, now)
    return if (seq != null) next.copy(lastSequence = seq, replayEpoch = e.replayEpoch ?: next.replayEpoch) else next
  }

  private fun reduce(t: Transcript, e: GatewayEvent, now: Long): Transcript {
    val p = e.payload
    val generation = e.executionGeneration ?: t.executionGeneration
    return when (e.type) {
      // Sent after a model, reasoning or other policy change, and with fresh fences for the next one.
      "session.info" -> t.copy(
        model = ModelRoute.from(p) ?: t.model,
        title = p.string("title")?.takeIf { it.isNotBlank() } ?: t.title,
        revision = p.long("revision") ?: t.revision,
        executionGeneration = p.long("execution_generation") ?: t.executionGeneration,
      )
      "message.start" -> t.copy(
        running = true,
        executionGeneration = generation,
        items = t.items.map { if (it is TranscriptItem.User && it.pending) it.copy(pending = false) else it },
      )
      "message.delta" -> {
        val text = p.string("text") ?: return t
        val turn = p.string("turn_id") ?: "turn"
        t.copy(running = true, executionGeneration = generation, items = appendText(finishThinking(t.items, now), "a-$turn", text))
      }
      "reasoning.delta" -> {
        val text = p.string("text") ?: return t
        t.copy(items = appendThinking(t.items, text, now))
      }
      "reasoning.available" -> {
        val text = p.string("text") ?: return t
        t.copy(items = t.items + TranscriptItem.Thinking("think-${t.items.size}", text, streaming = false))
      }
      "tool.generating" -> {
        val name = p.string("name") ?: return t
        t.copy(items = finishThinking(t.items, now) + TranscriptItem.Tool("gen-${t.items.size}", name, "", null, ToolStatus.Generating, null, null))
      }
      "tool.start" -> {
        val id = p.string("tool_call_id") ?: p.string("tool_id") ?: return t
        val tool = TranscriptItem.Tool(
          key = "tool-$id",
          name = p.string("tool_name") ?: p.string("name") ?: "tool",
          summary = p.string("context").orEmpty(),
          args = p.obj("args"),
          status = ToolStatus.Running,
          output = null,
          durationSeconds = null,
        )
        // Replace the placeholder from tool.generating, if there is one.
        val gen = t.items.indexOfLast { it is TranscriptItem.Tool && it.status == ToolStatus.Generating }
        val items = if (gen >= 0) t.items.toMutableList().also { it[gen] = tool } else finishThinking(t.items, now) + tool
        t.copy(items = items)
      }
      "tool.complete" -> {
        val id = p.string("tool_call_id") ?: p.string("tool_id") ?: return t
        val failed = p.bool("is_error") == true
        val output = p.string("result_text") ?: p.string("result") ?: (p["result"] as? JsonObject)?.toString()
        val update = { tool: TranscriptItem.Tool ->
          tool.copy(
            status = if (failed) ToolStatus.Failed else ToolStatus.Succeeded,
            output = output,
            durationSeconds = p.double("duration_s"),
            summary = p.string("summary") ?: tool.summary,
          )
        }
        val index = t.items.indexOfFirst { it.key == "tool-$id" }
        if (index >= 0) {
          t.copy(items = t.items.toMutableList().also { it[index] = update(it[index] as TranscriptItem.Tool) })
        } else {
          val tool = TranscriptItem.Tool("tool-$id", p.string("tool_name") ?: p.string("name") ?: "tool",
            p.string("context").orEmpty(), p.obj("args"), ToolStatus.Running, null, null)
          t.copy(items = t.items + update(tool))
        }
      }
      "approval.request", "clarify.request" -> promptItem(p)?.let { item ->
        if (t.items.any { it.key == item.key }) t else t.copy(items = finishThinking(t.items, now) + item)
      } ?: t
      "approval.settled", "clarify.settled" -> {
        val id = p.string("prompt_id") ?: return t
        t.copy(items = t.items.map {
          when {
            it is TranscriptItem.Approval && it.promptId == id -> it.copy(open = false)
            it is TranscriptItem.Question && it.promptId == id -> it.copy(open = false)
            else -> it
          }
        })
      }
      "message.complete" -> complete(t, p, now)
      "session.title" -> t.copy(title = p.string("title") ?: t.title)
      "error" -> t.copy(items = t.items + TranscriptItem.Notice("err-${t.items.size}", p.string("message") ?: "Error", isError = true))
      else -> t
    }
  }

  private fun complete(t: Transcript, p: JsonObject, now: Long): Transcript {
    val status = p.string("status")
    val finalText = p.string("text")
    val streamingIndex = t.items.indexOfLast { it is TranscriptItem.Assistant && it.streaming }
    val items = finishThinking(t.items, now).toMutableList()
    if (streamingIndex >= 0) {
      val current = items[streamingIndex] as TranscriptItem.Assistant
      // The final text fills in deltas missed during a reconnect, but only when it
      // extends what was streamed; across tool calls it may cover several bubbles.
      items[streamingIndex] = current.copy(
        text = finalText?.takeIf { it.length > current.text.length && it.startsWith(current.text) } ?: current.text,
        streaming = false,
        interrupted = status == "interrupted",
      )
    } else if (!finalText.isNullOrEmpty()) {
      items += TranscriptItem.Assistant("a-final-${items.size}", finalText, streaming = false, interrupted = status == "interrupted")
    }
    for (i in items.indices) {
      val item = items[i]
      if (item is TranscriptItem.User && item.pending) items[i] = item.copy(pending = false)
      if (item is TranscriptItem.Tool && (item.status == ToolStatus.Running || item.status == ToolStatus.Generating)) {
        items[i] = item.copy(status = ToolStatus.Failed)
      }
    }
    if (status == "error") {
      items += TranscriptItem.Notice("err-${items.size}", p.string("failure_reason") ?: p.string("error") ?: "The run failed", isError = true)
    } else if (status == "interrupted" && streamingIndex < 0) {
      items += TranscriptItem.Notice("stop-${items.size}", "Stopped", isError = false)
    }
    return t.copy(items = items, running = false)
  }

  private fun promptItem(p: JsonObject): TranscriptItem? {
    val id = p.string("prompt_id") ?: return null
    val generation = p.long("execution_generation") ?: 0
    return when (p.string("kind")) {
      "approval" -> TranscriptItem.Approval(
        key = "prompt-$id", promptId = id, generation = generation,
        command = p.string("command").orEmpty(), description = p.string("description").orEmpty(),
        choices = p.strings("choices").ifEmpty { listOf("once", "deny") }, open = true,
      )
      "clarify" -> TranscriptItem.Question(
        key = "prompt-$id", promptId = id, generation = generation,
        question = p.string("question").orEmpty(), choices = p.strings("choices"),
        multiSelect = p.bool("multi_select") ?: false, open = true,
      )
      else -> null
    }
  }

  private fun appendText(items: List<TranscriptItem>, key: String, delta: String): List<TranscriptItem> {
    val index = items.indexOfLast { it is TranscriptItem.Assistant && (it.key == key || it.key.startsWith("$key~")) }
    if (index < 0) return items + TranscriptItem.Assistant(key, delta, streaming = true)
    val current = items[index] as TranscriptItem.Assistant
    if (index == items.lastIndex) {
      return items.toMutableList().also { it[index] = current.copy(text = current.text + delta, streaming = true) }
    }
    // Something (a tool call, a question) came between segments: start a new bubble so
    // the reading order matches the run.
    return items.toMutableList().also { it[index] = current.copy(streaming = false) } +
      TranscriptItem.Assistant("$key~${items.size}", delta, streaming = true)
  }

  private fun appendThinking(items: List<TranscriptItem>, delta: String, now: Long): List<TranscriptItem> {
    val last = items.lastOrNull()
    if (last is TranscriptItem.Thinking && last.streaming) {
      return items.dropLast(1) + last.copy(text = last.text + delta)
    }
    return items + TranscriptItem.Thinking("think-${items.size}", delta, streaming = true, startedAt = now)
  }

  private fun finishThinking(items: List<TranscriptItem>, now: Long): List<TranscriptItem> = items.map {
    if (it is TranscriptItem.Thinking && it.streaming) {
      it.copy(streaming = false, durationMillis = it.startedAt?.let { start -> (now - start).coerceAtLeast(0) })
    } else {
      it
    }
  }

  private fun contentText(m: JsonObject): String {
    m.string("content")?.let { return it }
    m.string("text")?.let { return it }
    // Multi-part content: join the text parts.
    return m.objects("content").mapNotNull { part -> part.string("text") }.joinToString("\n")
      .ifEmpty { (m["content"] as? JsonPrimitive)?.content.orEmpty() }
  }
}
