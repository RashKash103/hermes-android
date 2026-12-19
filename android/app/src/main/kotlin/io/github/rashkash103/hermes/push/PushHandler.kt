package io.github.rashkash103.hermes.push

import io.github.rashkash103.hermes.core.bridge.BridgeCredentials
import io.github.rashkash103.hermes.core.bridge.RequestDetail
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

data class RunNotice(val tag: String, val sessionId: String, val title: String, val text: String)

/** Shows and clears notifications. Notifier is the Android one. */
interface NoticeBoard {
  fun prompt(n: PromptNotice)
  fun runEnded(n: RunNotice)
  fun clear(tag: String)
}

/** Turns a push into a notification: it fetches what to show from the bridge, signed. */
class PushHandler(
  private val credentials: suspend () -> BridgeCredentials?,
  private val request: suspend (BridgeCredentials, String) -> RequestDetail?,
  private val board: NoticeBoard,
) {
  suspend fun handle(p: PushPayload) {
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
        if (detail == null) board.clear(p.id) else board.prompt(notice(p.id, detail))
      }
      PushPayload.Kind.Resolved -> board.clear(p.id)
      PushPayload.Kind.Done -> board.runEnded(RunNotice(p.id, p.sessionId ?: return, "Hermes finished", "Tap to see the reply."))
      PushPayload.Kind.Error -> board.runEnded(RunNotice(p.id, p.sessionId ?: return, "Hermes ran into an error", "Tap to see what happened."))
      PushPayload.Kind.Delivery -> board.runEnded(RunNotice(p.id, p.sessionId ?: return, "New in Main", "Tap to read it."))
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

    internal fun notice(tag: String, d: RequestDetail): PromptNotice {
      val p = d.payload
      val thread = d.title?.takeIf { it.isNotBlank() }
      val timeout = (p["timeout_s"] as? JsonPrimitive)?.longOrNull?.takeIf { it > 0 }
      fun strings(o: JsonObject, key: String) = (o[key] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
      return when (d.kind) {
        "approval" -> {
          val command = p.string("command").orEmpty()
          PromptNotice(
            tag, d.sessionId, headline(d.kind), command.ifBlank { "Open Hermes to see it." },
            kind = if (command.isBlank()) PromptNotice.Kind.Other else PromptNotice.Kind.Approval,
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
        else -> PromptNotice(tag, d.sessionId, headline(d.kind), "Answer it on the desktop for now.", thread = thread)
      }
    }
  }
}
