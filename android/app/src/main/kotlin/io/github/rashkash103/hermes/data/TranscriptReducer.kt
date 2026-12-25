package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.GatewayJson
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

/**
 * Folds a session snapshot and its events into a [Transcript]. Pure: no I/O, time passed in.
 * Each event's meaning and the source it comes from is in docs/spikes/events.md.
 */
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
      val rowId = m.long("row_id")
      val key = "row-" + (rowId?.toString() ?: "d$index")
      val content = if (display != null) m.string("text").orEmpty() else contentText(m)
      val meta = m.obj("display_metadata")
      val reactions = Payloads.reactions(meta?.objects("reactions").orEmpty())
      when (m.string("role")) {
        "user" -> items += userRow(key, rowId, content, m.string("display_kind"), meta, reactions)
        "assistant" -> {
          val reasoning = m.string("reasoning") ?: m.string("reasoning_content")
          if (!reasoning.isNullOrBlank()) items += TranscriptItem.Thinking("$key-think", reasoning, streaming = false)
          if (content.isNotBlank()) items += TranscriptItem.Assistant(key, content, streaming = false, rowId = rowId, reactions = reactions)
        }
        "system" -> if (content.isNotBlank()) items += TranscriptItem.Notice(key, content, isError = false)
        "tool" -> if (display != null) {
          val (name, args) = unwrap(m.string("name") ?: "tool", m.obj("args"))
          items += TranscriptItem.Tool(
            key = "tool-" + (m.string("tool_call_id") ?: "d$index"),
            name = name,
            summary = m.string("context").orEmpty(),
            args = args,
            status = ToolStatus.Succeeded,
            output = m.string("content"),
            durationSeconds = null,
            labels = Payloads.labels(m.objects("labels")),
          )
        }
      }
      // A turn the gateway refused keeps its failure on the row (session_settlement_recovery.py:171-178).
      meta?.obj("error_surface")?.let { surface ->
        items += Payloads.failure("$key-fail", meta.string("error") ?: "That turn failed", surface)
      }
    }
    snapshot.objects("prompts").forEach { p -> promptItem(p)?.let(items::add) }
    snapshot.objects("open_requests").forEach { r -> valueRequest(r.string("id"), r.string("method"), r.obj("params"))?.let(items::add) }
    snapshot.obj("pending_connection")?.let { connection(it, null) }?.let(items::add)
    val info = snapshot.obj("info")
    val todoState = snapshot.obj("todo_state")
    return Transcript(
      sessionId = sessionId,
      title = info?.string("title"),
      items = items,
      running = snapshot.bool("running") ?: false,
      executionGeneration = snapshot.long("execution_generation") ?: 0,
      revision = snapshot.long("revision") ?: 0,
      lastSequence = snapshot.long("last_sequence") ?: 0,
      replayEpoch = snapshot.string("replay_epoch"),
      model = info?.let(ModelRoute::from),
      todos = todoState?.let { Payloads.todos(it.objects("todos"), it.long("revision") ?: 0) }?.takeIf { it.items.isNotEmpty() },
      usage = Payloads.usage(info?.obj("usage")),
      cwd = info?.string("cwd")?.takeIf { it.isNotBlank() },
      branch = info?.string("branch"),
    )
  }

  private fun userRow(
    key: String,
    rowId: Long?,
    content: String,
    kind: String?,
    meta: JsonObject?,
    reactions: List<Reaction>,
  ): TranscriptItem {
    val cron = cronPrefix.find(content)
    val shown = meta?.string("display_text")?.takeIf { it.isNotBlank() }
    return when {
      kind == "plugin_card" -> {
        val card = meta?.obj("plugin_card")
        TranscriptItem.PluginCard(
          key = "card-${card?.string("plugin_id")}-${card?.string("card_id")}",
          pluginId = card?.string("plugin_id").orEmpty(),
          cardId = card?.string("card_id").orEmpty(),
          text = shown ?: content,
          directive = card?.obj("directive")?.string("name"),
          attrs = Payloads.attrs(card?.obj("directive")?.obj("attrs")),
        )
      }
      kind in AUTOMATION_KINDS -> TranscriptItem.Notice(key, shown ?: content, isError = false)
      kind == "model_switch" || kind == "personality_switch" -> TranscriptItem.Notice(key, shown ?: content, isError = false, tone = NoticeTone.Model)
      cron != null -> TranscriptItem.ScheduledDelivery(key, cron.groupValues[1], content.substring(cron.range.last + 1))
      else -> ImageRefs.split(content).let { (caption, images) ->
        TranscriptItem.User(key, caption, rowId = rowId, reactions = reactions, steer = kind == "steer", images = images)
      }
    }
  }

  /** Shows a message the user just sent until the gateway confirms the turn. */
  fun localSubmit(t: Transcript, submissionId: String, text: String, images: List<String> = emptyList(), waiting: Boolean = false): Transcript = t.copy(
    items = t.items + TranscriptItem.User("local-$submissionId", text, pending = true, images = images, waiting = waiting),
    running = true,
    suggestion = null,
  )

  /** Hermes admitted [submissionId]'s message as [admissionId]. */
  fun admitted(t: Transcript, submissionId: String, admissionId: String): Transcript = t.copy(
    items = t.items.map { if (it is TranscriptItem.User && it.key == "local-$submissionId") it.copy(admissionId = admissionId) else it },
  )

  /** A waiting message taken back: it never runs. */
  fun withdrawn(t: Transcript, key: String): Transcript = t.copy(items = t.items.filterNot { it.key == key })

  /** A waiting message handed to the running turn. */
  fun steeredIn(t: Transcript, key: String): Transcript = t.copy(
    items = t.items.map { if (it is TranscriptItem.User && it.key == key) it.copy(waiting = false, pending = false, steer = true) else it },
  )

  fun steerNote(t: Transcript, key: String, note: String): Transcript = t.copy(
    items = t.items.map { if (it is TranscriptItem.User && it.key == key) it.copy(steerNote = note) else it },
  )

  /**
   * The thread cut just before the user message at [rowId], for an edit or a regenerate, and how
   * many of the user's messages the cut drops (Hermes asks for consent past one). Null when that
   * message isn't in the thread or has no stored row yet.
   */
  fun cutBefore(t: Transcript, rowId: Long): Pair<Transcript, Int>? {
    val index = t.items.indexOfFirst { it is TranscriptItem.User && it.rowId == rowId && !it.steer }
    if (index < 0) return null
    val dropped = t.items.drop(index).count { it is TranscriptItem.User && !it.steer }
    return t.copy(items = t.items.take(index), suggestion = null) to dropped
  }

  /** The user message that started the turn [item] belongs to, if any. */
  fun turnPrompt(t: Transcript, key: String): TranscriptItem.User? {
    val index = t.items.indexOfFirst { it.key == key }
    if (index < 0) return null
    return t.items.take(index).lastOrNull { it is TranscriptItem.User && !it.steer } as TranscriptItem.User?
  }

  /** Records the user's answer to a question and closes it, before the gateway confirms. */
  fun answered(t: Transcript, promptId: String, answer: String): Transcript = t.copy(
    items = t.items.map {
      if (it is TranscriptItem.Question && it.promptId == promptId) it.copy(open = false, answer = answer) else it
    },
  )

  /** Marks a local submission as failed to send. */
  /**
   * A fresh snapshot of the same thread ([adopted]) with the messages this phone sent that Hermes
   * hasn't stored yet, from [previous]. Hermes stores a turn's user message when the turn ends
   * (message.complete's persisted_turn), so a snapshot taken mid-turn (a reconnect, the app coming
   * back) doesn't have it, and the message would vanish until the thread was opened again. One is
   * dropped once the snapshot's newest user messages include its text.
   */
  fun keepUnsaved(previous: Transcript, adopted: Transcript): Transcript {
    if (previous.sessionId != adopted.sessionId) return adopted
    val local = previous.items.filterIsInstance<TranscriptItem.User>().filter { it.key.startsWith("local-") }
    if (local.isEmpty()) return adopted
    val stored = adopted.items.filter { it.key.startsWith("row-") }
    val recent = stored.filterIsInstance<TranscriptItem.User>().takeLast(local.size).map { it.text.trim() to it.images.size }.toMutableList()
    val keep = local.filter { u -> !recent.remove(u.text.trim() to u.images.size) }
    if (keep.isEmpty()) return adopted
    // After the stored rows, before what's open now (prompts, requests), where the turn would be.
    val at = adopted.items.indexOfLast { it.key.startsWith("row-") } + 1
    val items = adopted.items.toMutableList().apply { addAll(at, keep) }
    return adopted.copy(items = items)
  }

  fun submitFailed(t: Transcript, submissionId: String, reason: String): Transcript = t.copy(
    items = t.items.filterNot { it.key == "local-$submissionId" } +
      TranscriptItem.Notice("fail-$submissionId", "Not sent: $reason", isError = true),
    running = false,
  )

  /**
   * [t] as this phone keeps it, to show at once when the thread is opened again. Only what can be
   * read: nothing half done, and nothing to answer, which may be settled by then. The message
   * sent last stays marked as this phone's while its turn runs, as Hermes doesn't have it stored yet.
   */
  fun forCache(t: Transcript): Transcript {
    val unsaved = if (t.running) t.items.lastOrNull { it is TranscriptItem.User && it.key.startsWith("local-") }?.key else null
    val items = idle(t).items.mapNotNull { item ->
      when {
        item is TranscriptItem.User && item.key.startsWith("local-") && item.key != unsaved -> item.copy(key = "cached-" + item.key, pending = false, waiting = false)
        item is TranscriptItem.Tool && (item.status == ToolStatus.Generating || item.status == ToolStatus.Running) -> null
        item is TranscriptItem.Approval && item.open -> null
        item is TranscriptItem.Question && item.open -> null
        item is TranscriptItem.ValueRequest -> null
        item is TranscriptItem.Connection && !item.settled -> null
        else -> item
      }
    }
    return Transcript(
      t.sessionId, t.title, items.takeLast(MAX_CACHED_ITEMS), model = t.model, todos = t.todos, usage = t.usage,
      pluginState = t.pluginState, cwd = t.cwd, branch = t.branch, cached = true,
    )
  }

  private const val MAX_CACHED_ITEMS = 300

  /** Ends a turn Hermes no longer runs but never closed: what streamed so far stays as it is. */
  fun idle(t: Transcript): Transcript = if (!t.running) {
    t
  } else {
    t.copy(
      items = t.items.map {
        when {
          it is TranscriptItem.Assistant && it.streaming -> it.copy(streaming = false)
          it is TranscriptItem.Thinking && it.streaming -> it.copy(streaming = false)
          else -> it
        }
      },
      running = false,
      turnComplete = true,
      compacting = false,
      status = null,
      thinking = null,
      step = null,
    )
  }

  /** The screen showed the pane Hermes asked for. */
  fun revealed(t: Transcript): Transcript = t.copy(reveal = null)

  /** Applies one event. Events already applied (by sequence number) are ignored. */
  fun apply(t: Transcript, e: GatewayEvent, now: Long = System.currentTimeMillis()): Transcript {
    // Hermes' own copy, on its way, has whatever happened.
    if (t.cached) return t
    // Broadcasts carry session_id "" and belong to GlobalEvents; other sessions' events are not ours.
    if (e.sessionId != null && e.sessionId != t.sessionId) return t
    val seq = e.seq
    if (seq != null && e.replayEpoch == t.replayEpoch && seq <= t.lastSequence) return t
    val next = reduce(t, e, now)
    return if (seq != null) next.copy(lastSequence = seq, replayEpoch = e.replayEpoch ?: next.replayEpoch) else next
  }

  private fun reduce(t: Transcript, e: GatewayEvent, now: Long): Transcript {
    val p = e.payload
    val generation = e.executionGeneration ?: t.executionGeneration
    if (e.type.startsWith("plugin.") && e.type != "plugin.card") {
      // plugin.<id>.<event>: a plugin's own session event, kept for its card renderer.
      return t.copy(pluginState = t.pluginState + (e.type.removePrefix("plugin.") to p))
    }
    return when (e.type) {
      // --- The reply ---
      "message.start" -> start(t, p, generation)
      "message.delta" -> delta(t, p, generation, now)
      "message.interim" -> interim(t, p, now)
      "message.complete" -> complete(t, p, now)
      "reasoning.delta" -> {
        val text = p.string("text") ?: return t
        t.copy(items = appendThinking(t.items, text, now))
      }
      "reasoning.available" -> reasoningBlock(t, p.string("text") ?: return t, now)
      // Not reasoning: the "waiting on the provider" phrase; "" clears it (local_viewer_events.py:43-44).
      "thinking.delta" -> t.copy(thinking = p.string("text")?.takeIf { it.isNotBlank() })
      "agent.step" -> t.copy(step = p.long("iteration")?.toInt())

      // --- Tools ---
      "tool.generating" -> {
        val name = p.string("name") ?: return t
        t.copy(items = finishThinking(t.items, now) + TranscriptItem.Tool("gen-${t.items.size}", name, "", null, ToolStatus.Generating, null, null))
      }
      "tool.start" -> toolStart(t, p, now)
      "tool.progress" -> updateTool(t, toolId(p) ?: return t) {
        it.copy(progress = ToolProgress(p.double("progress") ?: 0.0, p.double("total"), p.long("percent")?.toInt(), p.string("message")))
      }
      "tool.complete" -> toolComplete(t, p)
      "tool.output_risk" -> updateTool(t, toolId(p) ?: return t) {
        it.copy(risk = ToolRisk(p.string("risk") ?: "unknown", p.strings("findings"), p.bool("redacted") == true))
      }
      "todo.updated" -> todos(t, p.objects("todos"), p.long("revision") ?: 0)

      // --- Prompts ---
      "approval.request", "clarify.request" -> promptItem(p)?.let { item ->
        if (t.items.any { it.key == item.key }) t else t.copy(items = finishThinking(t.items, now) + item)
      } ?: t
      "approval.settled", "clarify.settled" -> closePrompt(t, p.string("prompt_id") ?: return t)
      // A sudo or secret request answered (here or elsewhere), timed out or interrupted.
      "request.cancel" -> closeRequest(t, p.string("id") ?: return t)
      // Legacy sidecar broadcast about its own sessions; only ever ours if the id matches (events.md §2.14).
      "approval.cancelled" -> if (p.string("session_id") == t.sessionId || p.string("stored_session_id") == t.sessionId) {
        t.copy(items = t.items.map { if (it is TranscriptItem.Approval && it.open) it.copy(open = false) else it })
      } else {
        t
      }
      "connection.request" -> connection(p, null)?.let { item ->
        if (t.items.any { it.key == item.key }) t else t.copy(items = t.items + item)
      } ?: t
      "connection.update" -> {
        val opId = p.string("op_id") ?: return t
        val index = t.items.indexOfFirst { it is TranscriptItem.Connection && it.opId == opId }
        val known = t.items.getOrNull(index) as? TranscriptItem.Connection
        if (known != null && (p.long("seq") ?: 0) <= known.seq) return t
        val updated = connection(p, known) ?: return t
        if (index >= 0) t.copy(items = t.items.replaceAt(index, updated)) else t.copy(items = t.items + updated)
      }

      // --- Agents ---
      "subagent.spawn_requested", "subagent.start", "subagent.tool", "subagent.progress",
      "subagent.thinking", "subagent.complete" -> subagent(t, e.type, p)
      "moa.progress", "moa.reference", "moa.phase", "moa.aggregating" -> moa(t, e.type, p)
      "background.complete", "btw.complete" -> {
        val id = p.string("task_id") ?: return t
        val kind = if (e.type == "btw.complete") SideKind.Btw else SideKind.Background
        val item = TranscriptItem.SideResult("side-$id", kind, id, p.string("question"), p.string("text").orEmpty())
        val asked = t.items.indexOfFirst { it.key == item.key }
        when {
          asked < 0 -> t.copy(items = t.items + item)
          // The question this phone asked (Repository.btw): its answer replaces the waiting card.
          (t.items[asked] as? TranscriptItem.SideResult)?.pending == true ->
            t.copy(items = t.items.toMutableList().also { it[asked] = item.copy(question = item.question ?: (t.items[asked] as TranscriptItem.SideResult).question) })
          else -> t
        }
      }

      // --- Cards and notes ---
      "plugin.card" -> {
        val pluginId = p.string("plugin_id") ?: return t
        val cardId = p.string("card_id") ?: return t
        val key = "card-$pluginId-$cardId"
        // A card never changes; a stored copy or an earlier live one wins (plugin-card.ts:26-32).
        if (t.items.any { it.key == key }) return t
        val directive = p.obj("directive")
        t.copy(items = t.items + TranscriptItem.PluginCard(key, pluginId, cardId, p.string("text").orEmpty(), directive?.string("name"), Payloads.attrs(directive?.obj("attrs"))))
      }
      "review.summary" -> note(t, p.string("text"), NoticeTone.Memory)
      "notice" -> note(t, p.string("message"), NoticeTone.Info)
      "error" -> t.copy(items = t.items + Payloads.failure("err-${t.items.size}", p.string("message") ?: "Something went wrong", p.obj("error_surface")))
      "agent.print" -> activity(t, p.string("text") ?: return t)
      "status.update" -> status(t, p.string("kind").orEmpty(), p.string("text").orEmpty())
      "message.reaction" -> reaction(t, p)
      "reaction" -> t.copy(vibes = t.vibes + 1)
      "preview.open" -> {
        val url = p.string("url") ?: return t
        // The call that opened it is drawn as its card (PreviewCalls).
        if (t.items.any { it is TranscriptItem.Tool && it.name == "desktop_preview" && it.status == ToolStatus.Running }) return t
        if (t.items.any { it is TranscriptItem.Preview && it.url == url && it.open }) return t
        t.copy(items = t.items + TranscriptItem.Preview("preview-${t.items.size}", url, p.string("label") ?: url))
      }
      "preview.close" -> {
        val url = p.string("url").orEmpty()
        t.copy(items = t.items.map { if (it is TranscriptItem.Preview && (url.isEmpty() || it.url == url)) it.copy(open = false) else it })
      }
      "pane.reveal" -> t.copy(reveal = p.string("pane"))

      // --- Session state ---
      "session.info" -> t.copy(
        model = ModelRoute.from(p) ?: t.model,
        title = p.string("title")?.takeIf { it.isNotBlank() } ?: t.title,
        revision = p.long("revision") ?: t.revision,
        executionGeneration = p.long("execution_generation") ?: t.executionGeneration,
        cwd = p.string("cwd")?.takeIf { it.isNotBlank() } ?: t.cwd,
        branch = if (p.containsKey("branch")) p.string("branch") else t.branch,
        usage = Payloads.usage(p.obj("usage")) ?: t.usage,
      )
      "session.title" -> t.copy(title = p.string("title") ?: t.title)
      "session.usage" -> t.copy(usage = Payloads.usage(p.obj("usage")) ?: t.usage)
      "session.control.update" -> t.copy(control = Payloads.control(p.obj("control")))
      "session.replay_gap" -> t.copy(replayGap = true)
      "session.reclaimed" -> if (p.string("session_id") == t.sessionId || p.string("stored_session_id") == t.sessionId) {
        t.copy(replayGap = true)
      } else {
        t
      }
      "session.resume_progress" -> t.copy(status = if (p.string("status") == "loading") "Loading history…" else null)
      "session.tools_changed" -> activity(t, "Hermes' tools for this thread changed.")
      "prompt.suggestion" -> {
        val text = p.string("text")?.takeIf { it.isNotBlank() } ?: return t
        t.copy(suggestion = Suggestion(text, p.string("turn_id") ?: t.turnId.orEmpty()))
      }
      "notification.show" -> {
        val text = p.string("text") ?: return t
        val key = p.string("key") ?: p.string("id") ?: "n-$now"
        val n = HermesNotification(key, text, p.string("level") ?: "info", sticky = p.string("kind") != "ttl", ttlMillis = p.long("ttl_ms"), detail = p.string("detail"), shownAt = now)
        t.copy(notifications = t.notifications.filterNot { it.key == key } + n)
      }
      "notification.clear" -> t.copy(notifications = t.notifications.filterNot { it.key == p.string("key") })
      "agent.terminal.output" -> {
        val id = p.string("process_id") ?: return t
        val chunk = p.string("chunk").orEmpty()
        val old = t.processes[id]
        val output = ((old?.output ?: "") + chunk).takeLast(ProcessOutput.MAX_OUTPUT)
        t.copy(processes = t.processes + (id to (old?.copy(output = output, open = true) ?: ProcessOutput(id, output))))
      }
      "terminal.close" -> {
        val id = p.string("process_id") ?: return t
        val old = t.processes[id] ?: return t
        t.copy(processes = t.processes + (id to old.copy(open = false)))
      }
      else -> t
    }
  }

  // --- The reply -------------------------------------------------------------------------------

  private fun start(t: Transcript, p: JsonObject, generation: Long): Transcript {
    val turn = p.string("turn_id")
    // A replayed start for the open turn changes nothing (stream_segments.py).
    if (turn != null && turn == t.turnId && !t.turnComplete) return t.copy(running = true, executionGeneration = generation)
    // Hermes 1.1 names the send that started the turn: a message still waiting behind it stays
    // waiting, and one sent from elsewhere (another phone, the desktop, Tasker) shows live. An
    // older Hermes names none: every message sent so far counts as started, as before.
    val submission = p.string("user_submission_id")
    val batch = p.bool("user_prompt_batch") == true
    val ours = submission?.let { "local-$it" }
    val items = t.items.map {
      if (it is TranscriptItem.User && (it.pending || it.waiting) && (!it.waiting || it.key == ours || batch || submission == null)) it.copy(pending = false, waiting = false) else it
    }.toMutableList()
    val peer = p.string("user_text")?.takeIf { it.isNotBlank() && p.string("display_kind") == null }
    if (peer != null && (ours == null || t.items.none { it.key == ours }) && !(submission == null && t.items.any { it is TranscriptItem.User && it.pending })) {
      val key = ours ?: "local-peer-${turn ?: items.size}"
      // A start replayed after a reload may follow its own stored row.
      val stored = (items.lastOrNull { it is TranscriptItem.User } as? TranscriptItem.User)?.text?.trim() == peer.trim()
      if (!stored && items.none { it.key == key }) items += TranscriptItem.User(key, peer)
    }
    // An automation turn (a finished process, a delegation's result) says what started it.
    p.string("display_text")?.takeIf { p.string("display_kind") != null && it.isNotBlank() }?.let {
      items += TranscriptItem.Notice("auto-${turn ?: items.size}", it, isError = false)
    }
    return t.copy(
      running = true,
      executionGeneration = generation,
      items = items,
      turnId = turn ?: t.turnId,
      turnComplete = false,
      cursor = turn?.let { StreamCursor(it, 0, 0) },
      suggestion = null,
      step = null,
      status = null,
      thinking = null,
    )
  }

  private fun delta(t: Transcript, p: JsonObject, generation: Long, now: Long): Transcript {
    val raw = p.string("text")
    if (raw == null) {
      // A segment boundary before tool lines: close the visible box (run_turn_runner.py:445-463).
      return t.copy(items = t.items.map { if (it is TranscriptItem.Assistant && it.streaming) it.copy(streaming = false) else it })
    }
    if (raw.isEmpty()) return t
    val turn = p.string("turn_id") ?: t.turnId ?: "turn"
    val cursor = t.cursor?.takeIf { it.turnId == turn }
    val segment = p.long("segment")?.toInt() ?: cursor?.segment ?: 0
    val offset = p.long("offset")?.toInt()
    var text: String = raw
    if (cursor != null) {
      // A replay sends frames again; keep only the part not seen (segment-identity.ts:33-66).
      if (segment < cursor.segment) return t
      if (segment == cursor.segment && offset != null) {
        if (offset + raw.length <= cursor.end) return t
        if (offset < cursor.end) text = raw.substring(cursor.end - offset)
      }
    }
    val end = when {
      offset != null -> offset + raw.length
      cursor != null && segment == cursor.segment -> cursor.end + raw.length
      else -> raw.length
    }
    return t.copy(
      running = true,
      executionGeneration = generation,
      status = null,
      cursor = StreamCursor(turn, segment, end),
      items = appendText(finishThinking(t.items, now), "a-$turn-$segment", text),
    )
  }

  /**
   * message.interim seals the open segment. With already_streamed the text is what the deltas
   * already showed; otherwise it is new commentary to show (run_turn_runner.py:436-483).
   */
  private fun interim(t: Transcript, p: JsonObject, now: Long): Transcript {
    val turn = p.string("turn_id") ?: t.turnId ?: "turn"
    val cursor = t.cursor?.takeIf { it.turnId == turn }
    val segment = p.long("segment")?.toInt() ?: cursor?.segment ?: 0
    if (cursor != null && segment < cursor.segment) return t // a seal already applied
    val text = p.string("text").orEmpty()
    val streamed = p.bool("already_streamed") == true
    val key = "a-$turn-$segment"
    val index = t.items.indexOfLast { it is TranscriptItem.Assistant && (it.key == key || it.key.startsWith("$key~")) }
    var items = finishThinking(t.items, now)
    if (index >= 0) {
      val current = items[index] as TranscriptItem.Assistant
      val fills = text.length > current.text.length && text.startsWith(current.text)
      val newText = if (text.isNotEmpty() && (!streamed || fills)) text else current.text
      items = items.replaceAt(index, current.copy(text = newText, streaming = false))
    } else if (text.isNotEmpty()) {
      items = items + TranscriptItem.Assistant(key, text, streaming = false)
    }
    return t.copy(items = items, cursor = StreamCursor(turn, segment + 1, 0))
  }

  private fun complete(t: Transcript, p: JsonObject, now: Long): Transcript {
    val status = p.string("status")
    val finalText = p.string("text") ?: p.string("content")
    val reused = p.bool("response_reused") == true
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
    } else if (!finalText.isNullOrEmpty() && !reused && !alreadyShown(items, finalText)) {
      items += TranscriptItem.Assistant("a-final-${items.size}", finalText, streaming = false, interrupted = status == "interrupted")
    }
    for (i in items.indices) {
      val item = items[i]
      if (item is TranscriptItem.User && item.pending && !item.waiting) items[i] = item.copy(pending = false)
      if (item is TranscriptItem.Tool && (item.status == ToolStatus.Running || item.status == ToolStatus.Generating)) {
        items[i] = item.copy(status = ToolStatus.Failed, progress = null)
      }
    }
    assignRowIds(items, p.obj("persisted_turn"))
    when (status) {
      "error" -> items += Payloads.failure(
        "err-${items.size}",
        p.string("failure_reason")?.let(::failureText) ?: p.string("error") ?: "The run failed",
        p.obj("error_surface"),
      )
      "interrupted" -> if (streamingIndex < 0) items += TranscriptItem.Notice("stop-${items.size}", "Stopped", isError = false)
    }
    p.string("warning")?.takeIf { it.isNotBlank() }?.let { items += TranscriptItem.Notice("warn-${items.size}", it, isError = false, tone = NoticeTone.Warning) }
    p.obj("billing")?.string("message")?.takeIf { it.isNotBlank() }?.let { items += TranscriptItem.Notice("bill-${items.size}", it, isError = false, tone = NoticeTone.Warning) }
    return t.copy(
      items = items,
      running = false,
      turnComplete = true,
      compacting = false,
      status = null,
      thinking = null,
      step = null,
      usage = Payloads.usage(p.obj("usage")) ?: t.usage,
    )
  }

  private fun failureText(reason: String) = when (reason) {
    "disk_full" -> "Hermes couldn't save that reply: its disk is full."
    else -> reason
  }

  private fun alreadyShown(items: List<TranscriptItem>, text: String): Boolean {
    val lastUser = items.indexOfLast { it is TranscriptItem.User }
    return items.drop(lastUser + 1).any { it is TranscriptItem.Assistant && it.text == text }
  }

  /** message.complete's persisted_turn is the only live source of stored row ids (events.md §2.3). */
  private fun assignRowIds(items: MutableList<TranscriptItem>, persisted: JsonObject?) {
    persisted ?: return
    persisted.long("user_row_id")?.let { id ->
      val i = items.indexOfLast { it is TranscriptItem.User && it.rowId == null }
      if (i >= 0) items[i] = (items[i] as TranscriptItem.User).copy(rowId = id)
    }
    persisted.long("final_assistant_row_id")?.let { id ->
      val i = items.indexOfLast { it is TranscriptItem.Assistant && it.rowId == null }
      if (i >= 0) items[i] = (items[i] as TranscriptItem.Assistant).copy(rowId = id)
    }
  }

  /** A whole reasoning block from a provider that doesn't stream it: replaces the turn's, unless the reply began. */
  private fun reasoningBlock(t: Transcript, text: String, now: Long): Transcript {
    val lastUser = t.items.indexOfLast { it is TranscriptItem.User }
    val index = t.items.indexOfLast { it is TranscriptItem.Thinking }
    val replyBegan = t.items.drop(lastUser + 1).any { it is TranscriptItem.Assistant }
    return if (index > lastUser && !replyBegan) {
      val current = t.items[index] as TranscriptItem.Thinking
      t.copy(items = t.items.replaceAt(index, current.copy(text = text)))
    } else {
      t.copy(items = t.items + TranscriptItem.Thinking("think-${t.items.size}", text, streaming = false, startedAt = now, durationMillis = 0))
    }
  }

  // --- Tools -----------------------------------------------------------------------------------

  /**
   * The tool behind Hermes' tool_call bridge, which models call plugin and MCP tools through. Live
   * events already name the tool itself, but the stored thread keeps the bridge: {calls: [{name,
   * arguments}]}, one entry each (agent/tool_call_batches.py), or the older {name, arguments}. A
   * batch of connector calls stays as it is.
   */
  internal fun unwrap(name: String, args: JsonObject?): Pair<String, JsonObject?> {
    if (name != "tool_call" || args == null) return name to args
    fun parsed(e: kotlinx.serialization.json.JsonElement?) = when {
      e is JsonPrimitive && e.isString -> runCatching { GatewayJson.parseToJsonElement(e.content) }.getOrNull()
      else -> e
    }
    val calls = parsed(args["calls"])
    val call = when (calls) {
      null -> args
      is JsonArray -> calls.singleOrNull() as? JsonObject
      else -> calls as? JsonObject
    }
    val inner = call?.string("name")?.trim()?.takeIf { it.isNotEmpty() } ?: return name to args
    return inner to (parsed(call["arguments"]) as? JsonObject ?: JsonObject(emptyMap()))
  }

  private fun toolId(p: JsonObject) = p.string("tool_call_id") ?: p.string("tool_id")

  private fun toolStart(t: Transcript, p: JsonObject, now: Long): Transcript {
    val id = toolId(p) ?: return t
    if (t.items.any { it.key == "tool-$id" }) return t
    val (name, args) = unwrap(p.string("tool_name") ?: p.string("name") ?: "tool", p.obj("args"))
    val tool = TranscriptItem.Tool(
      key = "tool-$id",
      name = name,
      summary = p.string("context").orEmpty(),
      args = args,
      status = ToolStatus.Running,
      output = null,
      durationSeconds = null,
      labels = Payloads.labels(p.objects("labels")),
    )
    // Replace the placeholder from tool.generating, if there is one.
    val gen = t.items.indexOfLast { it is TranscriptItem.Tool && it.status == ToolStatus.Generating }
    val items = if (gen >= 0) t.items.replaceAt(gen, tool) else finishThinking(t.items, now) + tool
    return t.copy(items = items, status = null)
  }

  private fun toolComplete(t: Transcript, p: JsonObject): Transcript {
    val id = toolId(p) ?: return t
    val failed = p.bool("is_error") == true
    // result is a string, or {output|error, truncated} past 64 KiB (session_tool_events.py:25-30).
    val result = p.obj("result")
    val output = p.string("result_text") ?: p.string("result") ?: result?.let { it.string("output") ?: it.string("error") ?: it.toString() }
    val update = { tool: TranscriptItem.Tool ->
      tool.copy(
        status = if (failed) ToolStatus.Failed else ToolStatus.Succeeded,
        output = output,
        durationSeconds = p.double("duration_s"),
        summary = p.string("summary") ?: tool.summary,
        progress = null,
        diff = p.string("inline_diff")?.takeIf { it.isNotBlank() },
        imagePath = p.string("image_path"),
        labels = Payloads.labels(p.objects("labels")).ifEmpty { tool.labels },
        truncated = result?.bool("truncated") == true,
      )
    }
    val index = t.items.indexOfFirst { it.key == "tool-$id" }
    val withTool = if (index >= 0) {
      t.copy(items = t.items.replaceAt(index, update(t.items[index] as TranscriptItem.Tool)))
    } else {
      val (name, args) = unwrap(p.string("tool_name") ?: p.string("name") ?: "tool", p.obj("args"))
      val tool = TranscriptItem.Tool("tool-$id", name, p.string("context").orEmpty(), args, ToolStatus.Running, null, null)
      t.copy(items = t.items + update(tool))
    }
    // Todo tools carry the new snapshot too (local_viewer_events.py:207-232).
    return if (p["todos"] is JsonArray) todos(withTool, p.objects("todos"), p.long("revision") ?: 0) else withTool
  }

  private fun updateTool(t: Transcript, id: String, f: (TranscriptItem.Tool) -> TranscriptItem.Tool): Transcript {
    val index = t.items.indexOfFirst { it.key == "tool-$id" }
    if (index < 0) return t
    return t.copy(items = t.items.replaceAt(index, f(t.items[index] as TranscriptItem.Tool)))
  }

  /** The newest revision wins; {todos:[], revision:0} means none (tool_progress.py:119-132). */
  private fun todos(t: Transcript, items: List<JsonObject>, revision: Long): Transcript {
    if (items.isEmpty() && revision == 0L) return t
    if (t.todos != null && revision < t.todos.revision) return t
    val list = Payloads.todos(items, revision)
    return t.copy(todos = list.takeIf { it.items.isNotEmpty() })
  }

  // --- Prompts ---------------------------------------------------------------------------------

  private fun promptItem(p: JsonObject): TranscriptItem? {
    val id = p.string("prompt_id") ?: return null
    val generation = p.long("execution_generation") ?: 0
    return when (p.string("kind")) {
      "approval" -> TranscriptItem.Approval(
        key = "prompt-$id", promptId = id, generation = generation,
        command = p.string("command").orEmpty(), description = p.string("description").orEmpty(),
        choices = p.strings("choices").ifEmpty { listOf("once", "deny") }, open = true,
        approvalKind = p.string("approval_kind")?.takeIf { it != "command" },
        jobs = (p["jobs"] as? JsonArray).orEmpty().mapNotNull { j ->
          val o = j as? JsonObject ?: return@mapNotNull null
          TranscriptItem.ApprovalJob(o.long("index")?.toInt() ?: return@mapNotNull null, o.string("name").orEmpty(), o.string("summary").orEmpty())
        },
        why = p.string("why")?.takeIf { it.isNotBlank() },
        effect = (p["effect"] as? JsonObject)?.let { e ->
          TranscriptItem.ApprovalEffect(
            action = e.string("action") ?: return@let null,
            recipients = e.strings("recipients"), account = e.string("account"),
            reversible = e.bool("reversible"), unreadable = e.strings("unreadable"),
          )
        },
        runsOn = p.string("runs_on"),
      )
      "clarify" -> TranscriptItem.Question(
        key = "prompt-$id", promptId = id, generation = generation,
        question = p.string("question").orEmpty(), choices = p.strings("choices"),
        multiSelect = p.bool("multi_select") ?: false, open = true,
      )
      else -> null
    }
  }

  /** A sudo or secret server request, as it arrives on the socket. Others are declined elsewhere. */
  fun serverRequest(t: Transcript, id: String, method: String, params: JsonObject): Transcript {
    if (params.string("session_id")?.let { it != t.sessionId } == true) return t
    if (t.items.any { it is TranscriptItem.ValueRequest && it.requestId == id }) return t
    val item = valueRequest(id, method, params) ?: return t
    return t.copy(items = t.items + item)
  }

  /** The server requests the phone answers; the rest it declines. */
  val VALUE_REQUESTS = setOf("sudo", "secret")

  private fun valueRequest(id: String?, method: String?, params: JsonObject?): TranscriptItem.ValueRequest? {
    if (id == null) return null
    return when (method) {
      "sudo" -> TranscriptItem.ValueRequest("request-$id", id, TranscriptItem.ValueRequest.Kind.Sudo, command = params?.string("command").orEmpty())
      "secret" -> TranscriptItem.ValueRequest(
        "request-$id", id, TranscriptItem.ValueRequest.Kind.Secret,
        envVar = params?.string("env_var").orEmpty(), prompt = params?.string("prompt").orEmpty(),
      )
      else -> null
    }
  }

  private fun closeRequest(t: Transcript, id: String) = t.copy(
    items = t.items.map { if (it is TranscriptItem.ValueRequest && it.requestId == id) it.copy(open = false) else it },
  )

  private fun closePrompt(t: Transcript, id: String) = t.copy(
    items = t.items.map {
      when {
        it is TranscriptItem.Approval && it.promptId == id -> it.copy(open = false)
        it is TranscriptItem.Question && it.promptId == id -> it.copy(open = false)
        else -> it
      }
    },
  )

  private fun connection(p: JsonObject, known: TranscriptItem.Connection?): TranscriptItem.Connection? {
    val opId = p.string("op_id") ?: known?.opId ?: return null
    return TranscriptItem.Connection(
      key = "conn-$opId",
      opId = opId,
      seq = p.long("seq") ?: known?.seq ?: 0,
      deadlineAtMillis = p.double("deadline_at")?.let { (it * 1000).toLong() } ?: known?.deadlineAtMillis,
      targets = Payloads.connectionTargets(p.objects("targets")).ifEmpty { known?.targets.orEmpty() },
      settled = p.bool("settled") ?: known?.settled ?: false,
      settledBy = p.string("settled_by") ?: known?.settledBy,
    )
  }

  // --- Agents ----------------------------------------------------------------------------------

  /** Subagents of one delegation share a card; a child nested deeper joins its parent's card. */
  private fun subagent(t: Transcript, type: String, p: JsonObject): Transcript {
    val id = Payloads.subagentId(p)
    var index = t.items.indexOfFirst { it is TranscriptItem.Subagents && it.agents.any { a -> a.id == id } }
    if (index < 0) {
      val parent = p.string("parent_id")
      index = t.items.indexOfFirst { it is TranscriptItem.Subagents && it.agents.any { a -> a.id == parent } }
    }
    if (index < 0) {
      val group = "sub-" + (p.string("delegation_id") ?: t.turnId ?: id)
      index = t.items.indexOfFirst { it.key == group }
      if (index < 0) return t.copy(items = t.items + TranscriptItem.Subagents(group, listOf(Payloads.subagent(type, p, null))))
    }
    val card = t.items[index] as TranscriptItem.Subagents
    val known = card.agents.firstOrNull { it.id == id }
    val updated = Payloads.subagent(type, p, known)
    val agents = if (known != null) card.agents.map { if (it.id == id) updated else it } else card.agents + updated
    return t.copy(items = t.items.replaceAt(index, card.copy(agents = agents)))
  }

  /**
   * subagent.list's answer (methods_subagents.py): the children live now and the session's failed
   * background delegations. It corrects what events alone can miss: a child that ended while
   * nothing here was watching, one still running after its turn (a background delegation), and one
   * that is running in a thread just opened. While a turn runs, a child not yet listed is left be.
   */
  fun subagentRoster(t: Transcript, roster: JsonObject): Transcript {
    val live = roster.objects("subagents").associateBy { Payloads.subagentId(it) }
    val failed = roster.objects("delegations")
    // Hermes 1.1: every finished task's final status, from its durable store, so a fan-out card
    // settles after a reload emptied the live roster ({delegation_id, task_index, status}).
    val outcomes = roster.objects("outcomes").mapNotNull { o ->
      val key = "sub-" + (o.string("delegation_id") ?: return@mapNotNull null)
      (key to (o.long("task_index") ?: 0).toInt()) to (o.string("status")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null)
    }.toMap()
    val known = HashSet<String>()
    val items = t.items.map { item ->
      if (item !is TranscriptItem.Subagents) return@map item
      item.copy(
        agents = item.agents.map { a ->
          known += a.id
          val now = live[a.id]
          val lost = failed.firstOrNull { f ->
            (item.key == "sub-" + f.string("delegation_id") && (f.long("task_index") ?: 0).toInt() == a.index) ||
              (a.goal.isNotEmpty() && f.string("goal") == a.goal)
          }
          val outcome = outcomes[item.key to a.index]
          when {
            now != null -> live(a, now, background = !t.running)
            outcome != null && !a.finished -> a.copy(
              status = outcome.takeIf { it in Subagent.FINISHED } ?: "ended",
              summary = if (outcome in Subagent.FAILED) lost?.string("error") ?: a.summary else a.summary,
              background = false,
            )
            lost != null && !a.finished -> a.copy(
              status = lost.string("status")?.takeIf { it in Subagent.FAILED } ?: "failed",
              summary = lost.string("error") ?: a.summary,
              background = false,
            )
            a.finished || t.running -> a
            else -> a.copy(status = "ended", background = false)
          }
        },
      )
    }
    val unseen = live.filterKeys { it !in known }.values.map { live(null, it, background = !t.running) }
    return t.copy(items = if (unseen.isEmpty()) items else items + TranscriptItem.Subagents("sub-live-${t.sessionId}", unseen))
  }

  private fun live(known: Subagent?, p: JsonObject, background: Boolean): Subagent {
    val merged = Payloads.subagent("subagent.list", p, known)
    val tool = p.string("last_tool")
    return merged.copy(
      status = p.string("status")?.takeIf { it.isNotBlank() && it !in Subagent.FINISHED } ?: "running",
      tools = if (tool != null && merged.tools.lastOrNull()?.startsWith(tool) != true) (merged.tools + tool).takeLast(Payloads.MAX_LINES) else merged.tools,
      background = background,
    )
  }

  /**
   * process.list's answer (methods_tools_processes.py): the session's background processes, each
   * with its command, status and the end of its output. Fills in what the stream missed.
   */
  fun processRoster(t: Transcript, list: JsonObject): Transcript {
    val rows = list.objects("processes").mapNotNull { row ->
      val id = row.string("session_id") ?: return@mapNotNull null
      val old = t.processes[id]
      val tail = row.string("output_tail") ?: row.string("output_preview").orEmpty()
      // The stream's copy is longer when the app watched it all; the tail when it didn't.
      val output = if ((old?.output?.length ?: 0) >= tail.length) old?.output.orEmpty() else tail
      id to ProcessOutput(
        id = id,
        output = output.takeLast(ProcessOutput.MAX_OUTPUT),
        open = row.string("status") == "running",
        command = row.string("command") ?: old?.command,
        exitCode = row.long("exit_code")?.toInt() ?: old?.exitCode,
      )
    }
    return if (rows.isEmpty()) t else t.copy(processes = t.processes + rows)
  }

  /** One card per MoA iteration: progress, then references, then the aggregator (moa_loop.py). */
  private fun moa(t: Transcript, type: String, p: JsonObject): Transcript {
    val lastUser = t.items.indexOfLast { it is TranscriptItem.User }
    val index = t.items.indexOfLast { it is TranscriptItem.MixtureOfAgents }.takeIf { it > lastUser }
    val current = index?.let { t.items[it] as TranscriptItem.MixtureOfAgents }?.takeIf { !it.aggregating || type != "moa.progress" }
    val card = current ?: TranscriptItem.MixtureOfAgents("moa-${t.items.size}", emptyList(), 0, 0)
    val next = when (type) {
      "moa.progress" -> card.copy(done = p.long("refs_done")?.toInt() ?: card.done, total = p.long("refs_total")?.toInt() ?: card.total)
      "moa.reference" -> {
        val ref = MoaReference(p.string("label") ?: "Reference", p.string("text").orEmpty())
        val count = p.long("count")?.toInt()
        card.copy(references = card.references + ref, total = count ?: card.total, done = maxOf(card.done, card.references.size + 1))
      }
      "moa.phase" -> card.copy(aggregator = p.string("aggregator") ?: card.aggregator)
      else -> card.copy(aggregator = p.string("aggregator") ?: card.aggregator, aggregating = true)
    }
    return if (current != null && index != null) t.copy(items = t.items.replaceAt(index, next)) else t.copy(items = t.items + next)
  }

  // --- Notes -----------------------------------------------------------------------------------

  private fun note(t: Transcript, text: String?, tone: NoticeTone): Transcript {
    if (text.isNullOrBlank()) return t
    return t.copy(items = t.items + TranscriptItem.Notice("note-${t.items.size}", text, isError = false, tone = tone))
  }

  /** agent.print lines of a turn collect in one card. */
  private fun activity(t: Transcript, line: String): Transcript {
    val key = "act-${t.turnId ?: "none"}"
    val index = t.items.indexOfFirst { it.key == key }
    return if (index >= 0) {
      val card = t.items[index] as TranscriptItem.Activity
      t.copy(items = t.items.replaceAt(index, card.copy(lines = (card.lines + line).takeLast(MAX_ACTIVITY))))
    } else {
      t.copy(items = t.items + TranscriptItem.Activity(key, listOf(line)))
    }
  }

  /** status.update kinds (events.md §2.11): compaction toggles, fallbacks get a row, the rest is a status line. */
  private fun status(t: Transcript, kind: String, text: String): Transcript = when (kind) {
    "compacting", "compressing" -> t.copy(compacting = true, status = text.ifBlank { "Compacting the conversation…" })
    "compacted", "ready" -> t.copy(compacting = false, status = null).let { if (text.isNotBlank()) activity(it, text) else it }
    "fallback" -> note(t, text, NoticeTone.Fallback)
    "warn", "lifecycle" -> if (text.isNotBlank()) activity(t, text) else t
    else -> t.copy(status = text.takeIf { it.isNotBlank() })
  }

  /** message.reaction: by row id, else the newest bubble of that role without one (desktop-bridge.ts:61-124). */
  private fun reaction(t: Transcript, p: JsonObject): Transcript {
    val rowId = p.long("row_id")
    val reactions = Payloads.reactions(p.objects("reactions"))
    val role = p.string("role")
    var index = t.items.indexOfFirst {
      rowId != null && ((it is TranscriptItem.User && it.rowId == rowId) || (it is TranscriptItem.Assistant && it.rowId == rowId))
    }
    if (index < 0) {
      index = t.items.indexOfLast {
        (role == "user" && it is TranscriptItem.User && it.rowId == null) || (role == "assistant" && it is TranscriptItem.Assistant && it.rowId == null)
      }
    }
    if (index < 0) return t
    val updated = when (val item = t.items[index]) {
      is TranscriptItem.User -> item.copy(reactions = reactions, rowId = item.rowId ?: rowId)
      is TranscriptItem.Assistant -> item.copy(reactions = reactions, rowId = item.rowId ?: rowId)
      else -> item
    }
    return t.copy(items = t.items.replaceAt(index, updated))
  }

  // --- Helpers ---------------------------------------------------------------------------------

  private fun appendText(items: List<TranscriptItem>, key: String, delta: String): List<TranscriptItem> {
    val index = items.indexOfLast { it is TranscriptItem.Assistant && (it.key == key || it.key.startsWith("$key~")) }
    if (index < 0) return items + TranscriptItem.Assistant(key, delta, streaming = true)
    val current = items[index] as TranscriptItem.Assistant
    // Side answers (/btw) aren't part of the run: the reply keeps growing above them.
    if (index == items.lastIndex || items.subList(index + 1, items.size).all { it is TranscriptItem.SideResult }) {
      return items.replaceAt(index, current.copy(text = current.text + delta, streaming = true))
    }
    // Something (a tool call, a question) came between: start a new bubble so the reading order matches the run.
    return items.replaceAt(index, current.copy(streaming = false)) + TranscriptItem.Assistant("$key~${items.size}", delta, streaming = true)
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

  private fun <T> List<T>.replaceAt(index: Int, value: T): List<T> = toMutableList().also { it[index] = value }

  private val AUTOMATION_KINDS = setOf("internal_notification", "process_complete", "async_delegation_complete")
  private const val MAX_ACTIVITY = 200
}
