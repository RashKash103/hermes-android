package io.github.rashkash103.hermes.push

import io.github.rashkash103.hermes.core.bridge.BridgeCredentials
import io.github.rashkash103.hermes.core.bridge.RequestDetail
import io.github.rashkash103.hermes.core.bridge.ThreadSummary
import io.github.rashkash103.hermes.data.AutonomousSilence
import io.github.rashkash103.hermes.core.rpc.string
import java.io.IOException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/** What a notification says. Built from the bridge's answer, never from the push itself. */
data class PromptNotice(
  val tag: String,
  val sessionId: String,
  val title: String,
  val text: String,
  val kind: Kind = Kind.Other,
  /** For answering from the notification; empty when it can't be. */
  val promptId: String = "",
  val generation: Long = 0,
  /** The thread's title, if it has one. */
  val thread: String? = null,
  /** Approval: what Hermes allows (once, session, always, deny). Question: its choices. */
  val choices: List<String> = emptyList(),
  /** Hermes stops waiting after this many seconds; the notification goes then too. */
  val timeoutSeconds: Long? = null,
) {
  enum class Kind { Approval, Question, Other }

  /** The command, for approvals: shown in monospace. */
  val isCommand: Boolean get() = kind == Kind.Approval && promptId.isNotEmpty()
}

/** A run that ended. [preview] is the start of Hermes's reply, from the bridge. */
data class RunNotice(
  val tag: String,
  val sessionId: String,
  val title: String,
  val text: String,
  val thread: String? = null,
  val preview: String? = null,
  val failed: Boolean = false,
)

/** The tag of a thread's live "working" notification. */
fun runTag(sessionId: String) = "run:$sessionId"

/** Shows and clears notifications. Notifier is the Android one. */
interface NoticeBoard {
  fun prompt(n: PromptNotice)
  fun runEnded(n: RunNotice)
  fun clear(tag: String)

  /** A pinned progress tracker, on the lock screen while it runs. */
  fun progress(t: io.github.rashkash103.hermes.data.Tracker) {}

  /** A tracker unpinned or gone: off the lock screen. */
  fun clearProgress(ref: String) {}
}

/** Tag of a tracker's notification. */
fun progressTag(ref: String) = "progress:$ref"

/** A run going on in a thread the user left. Notifier is the Android one. */
interface RunBoard {
  fun working(sessionId: String, title: String?, since: Long, note: String? = null)
  fun notWorking(sessionId: String)

  /** The thread was read: takes down what said its run ended. What still waits on the user stays. */
  fun read(sessionId: String) {}
}

/** Turns a push into a notification: it fetches what to show from the bridge, signed. */
class PushHandler(
  private val credentials: suspend () -> BridgeCredentials?,
  private val request: suspend (BridgeCredentials, String) -> RequestDetail?,
  private val board: NoticeBoard,
  private val summary: suspend (BridgeCredentials, String) -> ThreadSummary? = { _, _ -> null },
  /** The refs of the trackers pinned on the bridge (the user's state); only those show. */
  private val pinnedTrackers: suspend (BridgeCredentials) -> Set<String> = { emptySet() },
  /** A tracker by ref (GET /v1/progress/{ref}); null when gone. */
  private val tracker: suspend (BridgeCredentials, String) -> io.github.rashkash103.hermes.data.Tracker? = { _, _ -> null },
  /** After every push: e.g. the widget refreshes, since what needs the user may have changed. */
  private val afterPush: suspend () -> Unit = {},
  /** Whether the user is looking at this thread now. */
  private val onScreen: (String) -> Boolean = { false },
  /** The Main thread's session id, as last known: its notifications call it Main, as the app does. */
  private val mainSessionId: suspend () -> String? = { null },
  /** A routine asks this phone for something: the ask's id (push/PhoneAskWork.kt). */
  private val phoneAsk: (String) -> Unit = {},
  /** The bridge said Hermes is back (true) or going down: no notification, the connection knows. */
  private val bridgeSaid: (Boolean) -> Unit = {},
) {
  suspend fun handle(p: PushPayload) {
    try {
      show(p)
    } finally {
      afterPush()
    }
  }

  /** What a notification calls thread [sessionId]: Main for the Matrix chat, else Hermes' [title]. */
  private suspend fun threadName(sessionId: String, title: String?): String? =
    if (runCatching { mainSessionId() }.getOrNull() == sessionId) "Main" else title

  private suspend fun show(p: PushPayload) {
    when (p.kind) {
      PushPayload.Kind.Approval, PushPayload.Kind.Question -> {
        val creds = credentials() ?: return
        val detail = try {
          request(creds, p.requestId ?: return)
        } catch (_: IOException) {
          // Offline: say something is waiting rather than nothing.
          board.prompt(PromptNotice(p.id, p.sessionId ?: return, headline(p.kind.wire), "Open Hermes to see it."))
          return
        }
        if (detail == null) board.clear(p.id) else board.prompt(notice(p.id, detail).let { n -> n.copy(thread = threadName(n.sessionId, n.thread)) })
      }
      PushPayload.Kind.Resolved -> board.clear(p.id)
      PushPayload.Kind.Done, PushPayload.Kind.Error -> {
        val session = p.sessionId ?: return
        board.clear(runTag(session))
        // Sent just before the thread was opened: the user is reading the reply already.
        if (onScreen(session)) return
        val failed = p.kind == PushPayload.Kind.Error
        // The reply's start makes the notification worth reading; without it, a plain one.
        val sum = credentials()?.let { c -> runCatching { summary(c, session) }.getOrNull() }
        // Hermes' "nothing to say" marker: it delivers that reply nowhere, so neither do we. The plugin
        // already holds back a silent scheduled run; this covers an older plugin.
        if (!failed && sum?.preview?.let(AutonomousSilence::matches) == true) return
        board.runEnded(
          RunNotice(
            p.id, session,
            title = if (failed) "Hermes ran into an error" else "Hermes finished",
            text = if (failed) "Tap to see what happened." else sum?.preview ?: "Tap to see the reply.",
            thread = threadName(session, sum?.title?.takeIf { it.isNotBlank() }),
            preview = sum?.preview?.takeIf { !failed && it.isNotBlank() },
            failed = failed,
          ),
        )
      }
      PushPayload.Kind.Delivery -> board.runEnded(RunNotice(p.id, p.sessionId ?: return, "New in Main", "Tap to read it."))
      PushPayload.Kind.Phone -> phoneAsk(p.requestId ?: return)
      PushPayload.Kind.Status -> bridgeSaid(p.up ?: return)
      PushPayload.Kind.Progress -> {
        val ref = p.ref ?: return
        val creds = credentials() ?: return
        // Only trackers the user pinned: the rest stay in their thread. Offline, leave what's shown.
        val pinned = try {
          ref in pinnedTrackers(creds)
        } catch (e: Exception) {
          if (e is kotlinx.coroutines.CancellationException) throw e
          return
        }
        if (!pinned) {
          board.clearProgress(ref)
          return
        }
        val t = try {
          tracker(creds, ref)
        } catch (e: Exception) {
          if (e is kotlinx.coroutines.CancellationException) throw e
          return
        }
        if (t == null || t.hidden) board.clearProgress(ref) else board.progress(t)
      }
    }
  }

  companion object {
    internal fun headline(kind: String): String = when {
      kind == "approval" -> "Approve a command?"
      kind == "clarify" || kind == "question" -> "Hermes has a question"
      kind == "sudo" -> "Hermes needs a sudo password"
      kind == "secret" -> "Hermes needs a secret"
      else -> "Hermes is waiting for you"
    }

    private fun jobHeadline(p: JsonObject) = when {
      p.string("approval_kind") == "schedule_edit" -> "Hermes wants to change a job"
      ((p["jobs"] as? JsonArray)?.size ?: 0) > 1 -> "Hermes wants to schedule jobs"
      else -> "Hermes wants to schedule a job"
    }

    internal fun notice(tag: String, d: RequestDetail): PromptNotice {
      val p = d.payload
      val thread = d.title?.takeIf { it.isNotBlank() }
      val timeout = (p["timeout_s"] as? JsonPrimitive)?.longOrNull?.takeIf { it > 0 }
      fun strings(o: JsonObject, key: String) = (o[key] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
      return when (d.kind) {
        "approval" -> {
          val command = p.string("command").orEmpty()
          // A job card (Hermes 1.1) is answered in the app, where its jobs show: its command is a placeholder.
          val job = p.string("approval_kind")?.startsWith("schedule") == true
          val body = if (job) p.string("description").orEmpty() else command
          PromptNotice(
            tag, d.sessionId, if (job) jobHeadline(p) else headline(d.kind), body.ifBlank { "Open Hermes to see it." },
            kind = if (command.isBlank() || job) PromptNotice.Kind.Other else PromptNotice.Kind.Approval,
            promptId = d.id, generation = d.generation, thread = thread, choices = strings(p, "choices"), timeoutSeconds = timeout,
          )
        }
        "clarify" -> {
          // One question, or the first of a batch: a batch is answered in the app.
          val batch = (p["questions"] as? JsonArray)?.firstOrNull() as? JsonObject
          val question = p.string("question") ?: batch?.string("question") ?: ""
          val single = batch == null && (p["multi_select"] as? JsonPrimitive)?.booleanOrNull != true
          PromptNotice(
            tag, d.sessionId, headline(d.kind), question.ifBlank { "Open Hermes to see it." },
            kind = if (single && question.isNotBlank()) PromptNotice.Kind.Question else PromptNotice.Kind.Other,
            promptId = d.id, generation = d.generation, thread = thread,
            choices = if (single) strings(p, "choices") else emptyList(), timeoutSeconds = timeout,
          )
        }
        "sudo" -> PromptNotice(tag, d.sessionId, headline(d.kind), p.string("command")?.let { "sudo $it" } ?: "Open Hermes to answer it.", thread = thread)
        "secret" -> PromptNotice(tag, d.sessionId, headline(d.kind), p.string("env_var")?.let { "Hermes asks for $it." } ?: "Open Hermes to answer it.", thread = thread)
        else -> PromptNotice(tag, d.sessionId, headline(d.kind), "Answer it on the desktop for now.", thread = thread)
      }
    }
  }
}
