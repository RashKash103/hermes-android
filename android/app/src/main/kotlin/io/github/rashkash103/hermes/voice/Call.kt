package io.github.rashkash103.hermes.voice

import io.github.rashkash103.hermes.data.ToolStatus
import io.github.rashkash103.hermes.data.Transcript
import io.github.rashkash103.hermes.data.TranscriptItem

/** Where a call is: what the call screen shows and the turtle does. */
enum class CallPhase {
  /** Opening the microphone, or GPT-Live's connection. */
  Connecting,

  /** Waiting for the user to talk. */
  Listening,

  /** The user is talking. */
  Hearing,

  /** Hermes is working on what they said. */
  Thinking,

  /** The call is saying the answer. */
  Speaking,
  Ended,
}

/** A line of the call's captions: the user's words or the call's. */
data class Caption(val user: Boolean, val text: String)

data class CallState(
  val sessionId: String,
  /** GPT-Live, rather than a chained call (the phone listens, Hermes answers, Hermes' voice speaks). */
  val live: Boolean,
  val phase: CallPhase = CallPhase.Connecting,
  val captions: List<Caption> = emptyList(),
  val muted: Boolean = false,
  /** How loud whoever is talking is, 0..1: Hermes while it speaks, else the user. */
  val level: Float = 0f,
  /** Why the call ended, when it ended on its own. */
  val ended: String? = null,
  /** Hermes is waiting for an approval: the user answers it on the screen, never by voice. */
  val approval: Boolean = false,
  /** Hermes could take this call on GPT-Live instead. */
  val canGoLive: Boolean = false,
  /** What Hermes is doing, while it works ("Searching the web"). */
  val activity: String? = null,
  /** What GPT-Live asked Hermes to do, in its own words: the latest hand-off. */
  val asked: String? = null,
  /** Hermes' reasoning on this turn so far, while it streams: shown as it thinks, never said. */
  val thinking: String? = null,
) {
  fun said(user: Boolean, text: String): CallState {
    val t = text.trim().ifEmpty { return this }
    val last = captions.lastOrNull()
    val lines = if (last != null && last.user == user && !user) captions.dropLast(1) + Caption(false, last.text + " " + t) else captions + Caption(user, t)
    return copy(captions = lines.takeLast(MAX_CAPTIONS))
  }

  companion object {
    const val MAX_CAPTIONS = 12
  }
}

/** The answer to the user's latest message in [t], as it stands. */
data class Reply(
  val text: String,
  /** Hermes finished the turn. */
  val final: Boolean,
  /** An approval waits on the user. */
  val approval: Boolean,
  /** The tool running now, for "still working" notes. */
  val tool: String?,
  /** Hermes' reasoning on this turn so far, or null when it shows none. */
  val thinking: String? = null,
) {
  companion object {
    /** Everything Hermes wrote after the last message the user sent (not a steer). */
    fun of(t: Transcript): Reply {
      val start = t.items.indexOfLast { it is TranscriptItem.User && !it.steer }
      val after = if (start < 0) emptyList() else t.items.drop(start + 1)
      val text = after.filterIsInstance<TranscriptItem.Assistant>().joinToString("\n\n") { it.text.trim() }.trim()
      val tool = after.filterIsInstance<TranscriptItem.Tool>().lastOrNull { it.status == ToolStatus.Running }
      return Reply(
        text = text,
        final = !t.running,
        approval = after.any { it is TranscriptItem.Approval && it.open },
        tool = tool?.let { it.summary.ifBlank { it.name } },
        thinking = after.filterIsInstance<TranscriptItem.Thinking>().joinToString("\n\n") { it.text.trim() }.trim().ifEmpty { null },
      )
    }

    /** The thread's last turns, for GPT-Live to know what was said: (assistant, text), oldest first. */
    fun history(t: Transcript, turns: Int = 12): List<Pair<Boolean, String>> = t.items.mapNotNull {
      when (it) {
        is TranscriptItem.User -> if (it.text.isBlank()) null else false to Speech.clean(it.text)
        is TranscriptItem.Assistant -> if (it.text.isBlank()) null else true to Speech.clean(it.text)
        else -> null
      }
    }.takeLast(turns)
  }
}
