package io.github.rashkash103.hermes.push

import io.github.rashkash103.hermes.core.bridge.BridgeCredentials
import io.github.rashkash103.hermes.core.bridge.RequestDetail
import io.github.rashkash103.hermes.core.rpc.string
import java.io.IOException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/** What a notification says. Built from the bridge's answer, never from the push itself. */
data class PromptNotice(
  val tag: String,
  val sessionId: String,
  val title: String,
  val text: String,
  /** The command, shown in monospace when it is one. */
  val isCommand: Boolean,
)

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
          board.prompt(PromptNotice(p.id, p.sessionId ?: return, headline(p.kind.wire), "Open Hermes to see it.", false))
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
      val (text, command) = when (d.kind) {
        "approval" -> (p.string("command") ?: "") to true
        "clarify" -> (p.string("question") ?: (p["questions"] as? JsonArray)?.firstOrNull()?.let { (it as? JsonObject)?.string("question") } ?: "") to false
        else -> "Answer it on the desktop for now." to false
      }
      val title = headline(d.kind) + (d.title?.takeIf { it.isNotBlank() }?.let { " · $it" } ?: "")
      return PromptNotice(tag, d.sessionId, title, text.ifBlank { "Open Hermes to see it." }, command && text.isNotBlank())
    }
  }
}
