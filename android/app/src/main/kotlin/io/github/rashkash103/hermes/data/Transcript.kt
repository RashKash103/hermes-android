package io.github.rashkash103.hermes.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/**
 * One row in a thread. What each gateway event becomes is in [EventCatalog]; the meaning of every
 * event is in docs/spikes/events.md.
 */
@Serializable
sealed interface TranscriptItem {
  val key: String

  /**
   * The user's message. [rowId] is the stored row, known from history or message.complete's
   * persisted_turn; reactions find their bubble by it. [steer] marks words sent while a turn ran.
   */
  @Serializable
  data class User(
    override val key: String,
    val text: String,
    val pending: Boolean = false,
    val rowId: Long? = null,
    val reactions: List<Reaction> = emptyList(),
    val steer: Boolean = false,
    /** In the outbox: written offline, sent once the phone is back online. */
    val queued: Boolean = false,
    /** Why the bridge refused a queued message. */
    val queuedError: String? = null,
    /** Its pictures: where Hermes keeps them, or this phone's name for one it is sending ([ChatImages]). */
    val images: List<String> = emptyList(),
    /** Waiting in Hermes' queue behind the running turn (Hermes 1.1): it can be taken back or steered in. */
    val waiting: Boolean = false,
    /** Hermes' admission for it once sent, to take it back, steer it in or read where it stands. */
    val admissionId: String? = null,
    /** What became of a message steered into a turn that then stopped (Hermes' steer evidence). */
    val steerNote: String? = null,
  ) : TranscriptItem

  /** A run of the reply, one segment between tool calls. */
  @Serializable
  data class Assistant(
    override val key: String,
    val text: String,
    val streaming: Boolean,
    val interrupted: Boolean = false,
    val rowId: Long? = null,
    val reactions: List<Reaction> = emptyList(),
  ) : TranscriptItem

  /**
   * The model's reasoning. [startedAt] is when the first part arrived (epoch ms, live turns only) and
   * [durationMillis] how long it lasted, set when it ends; both are null for history.
   */
  @Serializable
  data class Thinking(
    override val key: String,
    val text: String,
    val streaming: Boolean,
    val startedAt: Long? = null,
    val durationMillis: Long? = null,
  ) : TranscriptItem

  @Serializable
  data class Tool(
    override val key: String,
    val name: String,
    val summary: String,
    val args: JsonObject?,
    val status: ToolStatus,
    val output: String?,
    val durationSeconds: Double?,
    /** Live progress from an MCP server (tool.progress); cleared when the call ends. */
    val progress: ToolProgress? = null,
    /** The edit's unified diff, for file edits. */
    val diff: String? = null,
    /** An image the tool made or read, as a path on the Hermes host. */
    val imagePath: String? = null,
    /** The inner calls of a tool_call bridge (connectors, MCP). */
    val labels: List<ToolLabel> = emptyList(),
    /** Set when Hermes flagged the output as risky (prompt injection, secrets). */
    val risk: ToolRisk? = null,
    val truncated: Boolean = false,
  ) : TranscriptItem

  @Serializable
  data class Approval(
    override val key: String,
    val promptId: String,
    val generation: Long,
    val command: String,
    val description: String,
    val choices: List<String>,
    val open: Boolean,
    /** Hermes' card kind when not a command: "schedule" (a new job) or "schedule_edit" (a change to one). */
    val approvalKind: String? = null,
    /** A batched schedule card's jobs; the answer says which it keeps (`include`). */
    val jobs: List<ApprovalJob> = emptyList(),
    /** Which policy asked, in Hermes' words. */
    val why: String? = null,
    /** What a connector action does: send, draft or delete, to whom, from which account. */
    val effect: ApprovalEffect? = null,
    /** Where the command runs, when Hermes says ("device" = the user's own computer). */
    val runsOn: String? = null,
  ) : TranscriptItem {
    val schedule: Boolean get() = approvalKind == "schedule" || approvalKind == "schedule_edit"
  }

  @Serializable
  data class ApprovalJob(val index: Int, val name: String, val summary: String)

  @Serializable
  data class ApprovalEffect(
    val action: String,
    val recipients: List<String> = emptyList(),
    val account: String? = null,
    val reversible: Boolean? = null,
    val unreadable: List<String> = emptyList(),
  )

  @Serializable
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

  /**
   * Hermes asks for a sudo password ([command] is what it would run) or a secret ([envVar], saved to
   * the profile's .env and never shown to the model). Answered through the bridge, signed with the
   * approval key.
   */
  @Serializable
  data class ValueRequest(
    override val key: String,
    val requestId: String,
    val kind: Kind,
    val command: String = "",
    val envVar: String = "",
    val prompt: String = "",
    val open: Boolean = true,
  ) : TranscriptItem {
    @Serializable
    enum class Kind { Sudo, Secret }
  }

  /** What a slash command printed, e.g. /status. Shown only on this phone, as on the desktop. */
  @Serializable
  data class CommandResult(
    override val key: String,
    val command: String,
    val output: String,
    val isError: Boolean = false,
  ) : TranscriptItem

  /** A scheduled job's output mirrored into the thread ("[Cron delivery: <job>]"). */
  @Serializable
  data class ScheduledDelivery(override val key: String, val jobName: String, val text: String) : TranscriptItem

  @Serializable
  data class Notice(
    override val key: String,
    val text: String,
    val isError: Boolean,
    val tone: NoticeTone = if (isError) NoticeTone.Error else NoticeTone.Info,
  ) : TranscriptItem

  /** A failed turn, with what Hermes knows: retryable, when a limit resets, models to switch to. */
  @Serializable
  data class TurnFailure(
    override val key: String,
    val message: String,
    val code: String? = null,
    val retryable: Boolean = false,
    val resetsAtMillis: Long? = null,
    val billingUrl: String? = null,
    val suggestions: List<ModelSuggestion> = emptyList(),
  ) : TranscriptItem

  /** Subagents a delegate_task started, as a tree (subagent.*). */
  @Serializable
  data class Subagents(override val key: String, val agents: List<Subagent>) : TranscriptItem

  /** A Mixture-of-Agents step: reference answers, then the aggregator (moa.*). */
  @Serializable
  data class MixtureOfAgents(
    override val key: String,
    val references: List<MoaReference>,
    val done: Int,
    val total: Int,
    val aggregator: String? = null,
    val aggregating: Boolean = false,
  ) : TranscriptItem

  /**
   * A card a plugin posted (plugin.card). Cards never change once posted; a plugin keeps live state
   * in its own session events ([Transcript.pluginState]). [directive] picks a native renderer.
   */
  @Serializable
  data class PluginCard(
    override val key: String,
    val pluginId: String,
    val cardId: String,
    val text: String,
    val directive: String? = null,
    val attrs: Map<String, String> = emptyMap(),
  ) : TranscriptItem

  /** The answer of a /background task or a /btw side question. Never stored in history. */
  @Serializable
  data class SideResult(
    override val key: String,
    val kind: SideKind,
    val taskId: String,
    val question: String?,
    val text: String,
    /** Asked from this phone and not answered yet. */
    val pending: Boolean = false,
  ) : TranscriptItem

  /** Hermes opened a preview (open_preview); [open] is false once it closed it. */
  @Serializable
  data class Preview(override val key: String, val url: String, val label: String, val open: Boolean = true) : TranscriptItem

  /** A manage_connections operation waiting on the user (connection.request / update). */
  @Serializable
  data class Connection(
    override val key: String,
    val opId: String,
    val seq: Long,
    val deadlineAtMillis: Long?,
    val targets: List<ConnectionTarget>,
    val settled: Boolean = false,
    val settledBy: String? = null,
  ) : TranscriptItem

  /** Lines the agent printed during a turn (agent.print): compaction, budget, subagent notes. */
  @Serializable
  data class Activity(override val key: String, val lines: List<String>) : TranscriptItem
}

@Serializable
enum class ToolStatus { Generating, Running, Succeeded, Failed }

@Serializable
enum class NoticeTone { Info, Error, Warning, Memory, Fallback, Model }

@Serializable
enum class SideKind { Background, Btw }

@Serializable
data class Reaction(val emoji: String, val byAgent: Boolean)

@Serializable
data class ToolProgress(val progress: Double, val total: Double?, val percent: Int?, val message: String?) {
  /** 0..1 when the server gave a total or percent, else null (indeterminate). */
  val fraction: Float? get() = when {
    percent != null -> (percent / 100f).coerceIn(0f, 1f)
    total != null && total > 0 -> (progress / total).toFloat().coerceIn(0f, 1f)
    else -> null
  }
}

@Serializable
data class ToolLabel(val kind: String, val text: String, val app: String?, val action: String?, val emoji: String?)

@Serializable
data class ToolRisk(val level: String, val findings: List<String>, val redacted: Boolean)

@Serializable
data class ModelSuggestion(val model: String, val label: String, val provider: String?, val note: String?)

@Serializable
data class Subagent(
  val id: String,
  val parentId: String?,
  val goal: String,
  val index: Int,
  val count: Int,
  val status: String,
  val model: String? = null,
  /** Tool lines, newest last ("read_file  src/main.kt"). */
  val tools: List<String> = emptyList(),
  val thinking: String = "",
  val summary: String? = null,
  val durationSeconds: Double? = null,
  val inputTokens: Long? = null,
  val outputTokens: Long? = null,
  val filesRead: List<String> = emptyList(),
  val filesWritten: List<String> = emptyList(),
  val childSessionId: String? = null,
  /** Hermes named it (subagent_id), so its transcript can be opened. */
  val openable: Boolean = false,
  /** Still running after the turn that started it ended (a background delegation). */
  val background: Boolean = false,
) {
  val finished: Boolean get() = status in FINISHED

  val failed: Boolean get() = status in FAILED

  companion object {
    val FAILED = setOf("failed", "error", "timeout")

    /** "ended": it stopped while nothing here was watching; its outcome is in the thread. */
    val FINISHED = FAILED + setOf("completed", "interrupted", "ended")
  }
}

@Serializable
data class MoaReference(val label: String, val text: String)

@Serializable
data class ConnectionTarget(
  val name: String,
  val kind: String,
  val action: String,
  val state: String,
  val detail: String? = null,
  val instructions: String? = null,
  val connectUrl: String? = null,
)

/** The session's task list (todo.updated, or the resume snapshot's todo_state). */
@Serializable
data class TodoList(val items: List<Todo>, val revision: Long) {
  val done: Int get() = items.count { it.status == "completed" }
  val active: Todo? get() = items.firstOrNull { it.status == "in_progress" }
}

@Serializable
data class Todo(val id: String, val content: String, val status: String, val parent: String? = null)

/** The session's goal, loop and heartbeat (session.control.update). */
@Serializable
data class SessionControl(val goal: Goal?, val loop: Loop?, val heartbeat: Heartbeat?, val revision: String) {
  val isEmpty: Boolean get() = goal == null && loop == null && heartbeat == null
}

@Serializable
data class Goal(
  val title: String,
  val status: String,
  val turnsUsed: Int?,
  val maxTurns: Int?,
  val subgoals: List<String>,
  val lastVerdict: String?,
  /** The goal round (Hermes 1.1): a goal set again with the same text is another round. */
  val createdAt: Double? = null,
)

@Serializable
data class Loop(val prompt: String, val status: String, val mode: String?, val intervalSeconds: Long?, val ticksFired: Int?, val nextDueAtMillis: Long?)

@Serializable
data class Heartbeat(val prompt: String, val status: String, val intervalSeconds: Long?, val fireCount: Int?)

/** Token and context use, cumulative for the session (session.usage, message.complete). */
@Serializable
data class Usage(
  val model: String?,
  val input: Long,
  val output: Long,
  val reasoning: Long,
  val total: Long,
  val calls: Int,
  val contextUsed: Long?,
  val contextMax: Long?,
  val contextPercent: Int?,
  val cacheHitPercent: Int?,
  val costUsd: Double?,
)

/** A keyed notice Hermes asked clients to show (notification.show). */
@Serializable
data class HermesNotification(
  val key: String,
  val text: String,
  val level: String,
  val sticky: Boolean,
  val ttlMillis: Long?,
  val detail: String?,
  val shownAt: Long,
)

/** Output of a background process a turn started (agent.terminal.output), capped at [MAX_OUTPUT] chars. */
@Serializable
data class ProcessOutput(
  val id: String,
  val output: String,
  val open: Boolean = true,
  /** What was run, once process.list has said. */
  val command: String? = null,
  val exitCode: Int? = null,
) {
  companion object {
    const val MAX_OUTPUT = 64 * 1024
  }
}

/** Ghost text for the empty composer after a turn (prompt.suggestion). */
@Serializable
data class Suggestion(val text: String, val turnId: String)

/** Where the open segment of the reply ends, to drop frames a reconnect sends again. */
@Serializable
data class StreamCursor(val turnId: String, val segment: Int, val end: Int)

/** The live state of one thread, built from a session snapshot and its event stream. */
@Serializable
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
  /** The turn message.start opened last, and whether message.complete closed it. */
  val turnId: String? = null,
  val turnComplete: Boolean = true,
  val cursor: StreamCursor? = null,
  val todos: TodoList? = null,
  val control: SessionControl? = null,
  val usage: Usage? = null,
  /** A short line about what Hermes is doing right now (status.update, the provider-wait phrase). */
  val status: String? = null,
  /** The last `thinking.delta`: Hermes' thinking phrase for the model call in flight. */
  val thinking: String? = null,
  /** Context compaction is under way. */
  val compacting: Boolean = false,
  /** The agent loop's step in this turn (agent.step). */
  val step: Int? = null,
  val suggestion: Suggestion? = null,
  val notifications: List<HermesNotification> = emptyList(),
  val processes: Map<String, ProcessOutput> = emptyMap(),
  /** Counts affection reactions ("thanks", "<3"), so the screen can float hearts once per event. */
  val vibes: Int = 0,
  /** The newest payload of each plugin session event, keyed "plugin_id.event". */
  val pluginState: Map<String, JsonObject> = emptyMap(),
  /** Hermes asked to show a pane: "sessions", "terminal", "chat"... (pane.reveal). Consumed by the screen. */
  val reveal: String? = null,
  val cwd: String? = null,
  val branch: String? = null,
  /** The session's events overflowed the replay buffer; resubscribe for a fresh snapshot. */
  val replayGap: Boolean = false,
  /** This phone's copy, shown until Hermes sends the thread ([TranscriptReducer.forCache]): to read, not to act on. */
  val cached: Boolean = false,
  /** When this phone kept [cached]'s copy (epoch ms), to say how old it is while offline. */
  val savedAt: Long? = null,
) {
  /** The turn's open approval or question, if any. */
  val openPrompt: TranscriptItem? get() = items.lastOrNull {
    (it is TranscriptItem.Approval && it.open) || (it is TranscriptItem.Question && it.open)
  }

  /** True while waiting for the first token of a reply. */
  val awaitingReply: Boolean get() = running && items.lastOrNull().let {
    it is TranscriptItem.User || it is TranscriptItem.Tool && it.status != ToolStatus.Generating && it.status != ToolStatus.Running
  }

  /** The suggestion, while it still applies to the newest finished turn. */
  val liveSuggestion: Suggestion? get() = suggestion?.takeIf { !running && turnComplete && it.turnId == turnId }
}
