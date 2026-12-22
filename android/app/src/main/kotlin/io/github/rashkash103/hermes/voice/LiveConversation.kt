package io.github.rashkash103.hermes.voice

import io.github.rashkash103.hermes.voice.LiveWire.long
import io.github.rashkash103.hermes.voice.LiveWire.str
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * A GPT-Live call's side of the conversation, the way Hermes Desktop runs it
 * (apps/desktop/src/lib/voice-live.ts, use-voice-live-conversation.ts), kept to its core:
 *
 * - GPT-Live listens and talks; when the user asks for anything real it hands off (a delegation).
 *   The hand-off carries no words, so the user's own words since the last one become the Hermes
 *   turn, and the call's recent transcript rides along as model-only context.
 * - Hermes' answer goes back as commentary, which the voice says, a few sentences at a time, never
 *   over the user or the voice itself; a long answer is cut and pointed to the chat.
 * - What Hermes is doing waits as a quiet note until the user next speaks (GPT-Live answers every
 *   note it gets while idle out loud); after a long silence the voice gets one line to say it is
 *   still on it.
 *
 * Approvals stay on the screen: a hand-off is an ordinary message, which the bridge refuses when it
 * would answer one.
 */
class LiveConversation(
  private val send: (JsonObject) -> Unit,
  private val submit: (prompt: String, context: String) -> Unit,
  private val now: () -> Long = System::currentTimeMillis,
  private val onCaption: (user: Boolean, text: String) -> Unit = { _, _ -> },
) {
  private data class Fragment(val user: Boolean, val text: String, val endMs: Long)

  private val transcript = ArrayList<Fragment>()
  private var handled = 0
  private var events = 0
  private var started = false
  private var greeting: String? = null

  /** The hand-off Hermes is answering, and how much of the answer is handed over. */
  private var delegation: String? = null
  private var spoken = SpokenReply()
  private val waiting = ArrayList<String>()
  private var flowing = false
  private var submittedAt = 0L
  private var lastProgress = 0L
  private var toldApproval = false
  private var note: String? = null
  private var heldNote: String? = null

  /** A hand-off that arrived before the user's words were transcribed: retried once they land. */
  private var pending: Pair<String, Long>? = null

  private var lastUser = 0L
  private var lastVoice = 0L

  val speaking: Boolean get() = now() - lastVoice < QUIET_MS

  fun greet(line: String?) {
    greeting = line?.trim()?.ifEmpty { null }
  }

  /** One event from the data channel. Returns why the call ended, when it did. */
  fun onEvent(raw: JsonObject): String? {
    val e = LiveWire.decode(raw)
    when (e.str("type")) {
      "session.started" -> {
        if (!started) greeting?.let { commentary(null, it) }
        started = true
      }
      "session.input_transcript.delta" -> heard(true, e)
      "session.output_transcript.delta" -> heard(false, e)
      "session.delegation.created" -> (e["delegation"] as? JsonObject)?.str("id")?.ifEmpty { null }?.let(::delegated)
      "error" -> {
        val err = e["error"] as? JsonObject
        // Late appends after the call's own close are expected.
        if (err?.str("code") != "context_injection_incomplete") {
          onCaption(false, "(" + (err?.str("message")?.ifEmpty { null } ?: "GPT-Live had a problem") + ")")
        }
      }
      "session.closed" -> return e.str("reason").ifEmpty { "closed" }
    }
    return null
  }

  private fun heard(user: Boolean, e: JsonObject) {
    val text = e.str("delta")
    transcript += Fragment(user, text, e.long("end_ms") ?: now())
    if (transcript.size > 2_000) {
      val drop = transcript.size - 1_500
      repeat(drop) { transcript.removeAt(0) }
      handled = (handled - drop).coerceAtLeast(0)
    }
    if (text.isBlank()) return
    onCaption(user, text)
    if (user) {
      lastUser = now()
      flowing = false
      heldNote?.let {
        heldNote = null
        thinking(delegation, it)
      }
    } else {
      lastVoice = now()
    }
  }

  private fun delegated(id: String) {
    val (prompt, context) = request()
    if (prompt.isEmpty()) {
      pending = id to now() + SETTLE_MS
      return
    }
    open(id, prompt, context)
  }

  private fun open(id: String, prompt: String, context: String) {
    pending = null
    delegation = id
    spoken = SpokenReply()
    waiting.clear()
    flowing = false
    toldApproval = false
    note = null
    heldNote = null
    submittedAt = now()
    lastProgress = now()
    submit(prompt, context)
  }

  /** The user's words since the last hand-off, and the recent conversation. */
  private fun request(): Pair<String, String> {
    val fresh = transcript.subList(handled.coerceAtMost(transcript.size), transcript.size)
    val prompt = fresh.filter { it.user }.joinToString("") { it.text }.replace(Regex("\\s+"), " ").trim()
    if (prompt.isNotEmpty()) handled = transcript.size
    return prompt to context()
  }

  private fun context(): String {
    val last = transcript.lastOrNull() ?: return ""
    val floor = last.endMs - WINDOW_MS
    val kept = ArrayList<Fragment>()
    var chars = 0
    for (f in transcript.asReversed()) {
      if (f.endMs < floor || chars + f.text.length > MAX_CONTEXT) break
      chars += f.text.length
      kept += f
    }
    kept.reverse()
    val lines = ArrayList<Pair<Boolean, StringBuilder>>()
    for (f in kept) {
      if (lines.lastOrNull()?.first == f.user) lines.last().second.append(f.text) else lines += f.user to StringBuilder(f.text)
    }
    return lines.mapNotNull { (user, text) ->
      text.toString().replace(Regex("\\s+"), " ").trim().ifEmpty { null }?.let { (if (user) "User: " else "Voice assistant: ") + it }
    }.joinToString("\n")
  }

  /** Hermes' answer as it stands. */
  fun onReply(reply: Reply) {
    if (delegation == null) return
    if (reply.tool != null && reply.tool != note) {
      note = reply.tool
      heldNote = "Hermes is working on it: ${reply.tool}."
    }
    if (reply.approval && !toldApproval) {
      toldApproval = true
      waiting += "Hermes needs the user's OK for a step. They answer it on their phone's screen, not by voice."
    }
    waiting += spoken.next(reply.text, reply.final)
    if (reply.final && waiting.isEmpty() && (reply.text.isNotEmpty() || spoken.done)) finish()
  }

  /** The bridge refused the hand-off's message. */
  fun refused(why: String) {
    waiting += why
  }

  private fun finish() {
    heldNote = null
    delegation = null
  }

  /** Runs every ~200 ms: hands over what's ready when the floor is free, retries a hand-off. */
  fun tick() {
    val t = now()
    pending?.let { (id, by) ->
      val (prompt, context) = request()
      when {
        prompt.isNotEmpty() -> open(id, prompt, context)
        t > by -> pending = null
      }
    }
    val id = delegation ?: if (waiting.isNotEmpty()) null else return
    val userQuiet = t - lastUser > QUIET_MS
    val free = userQuiet && (flowing || t - lastVoice > QUIET_MS)
    if (waiting.isNotEmpty() && free) {
      commentary(id, waiting.joinToString(" "))
      waiting.clear()
      flowing = true
      lastProgress = t
      if (spoken.done) finish()
      return
    }
    // A long silence before any answer: one line, in the voice's own words, that it's still on it.
    if (id != null && !flowing && free && t - submittedAt > PROGRESS_AFTER_MS && t - lastProgress > PROGRESS_EVERY_MS) {
      lastProgress = t
      thinking(
        id,
        "The user's task is still running; it is not finished. Latest status: ${note ?: "none yet"}. " +
          "Tell the user in one short first-person sentence what you are doing now, from that status only. " +
          "Never say any part is done and do not guess the result.",
      )
    }
  }

  fun mute(on: Boolean) {
    send(event(if (on) "session.input_audio.mute" else "session.input_audio.unmute", if (on) "mute" else "unmute"))
  }

  fun close() {
    send(buildJsonObject { put("type", "session.close") })
  }

  private fun commentary(id: String?, content: String) {
    for (chunk in chunks(content)) {
      send(event("session.commentary.append", "say", id, chunk))
    }
  }

  private fun thinking(id: String?, content: String) {
    send(event("session.thinking.append", "think", id, content.replace(Regex("\\s+"), " ").trim().take(APPEND_CHARS)))
  }

  private fun event(type: String, prefix: String, id: String? = null, content: String? = null) = buildJsonObject {
    put("type", type)
    put("event_id", "${prefix}_${++events}")
    if (content != null) {
      put("content", content)
      if (id != null) put("delegation_id", id) else put("delegation_id", JsonNull)
    }
  }

  companion object {
    /** The vendor's cap is 500 tokens an append; about 4 characters a token, with room. */
    const val APPEND_CHARS = 1_400
    const val QUIET_MS = 900L
    const val SETTLE_MS = 2_000L
    const val PROGRESS_AFTER_MS = 12_000L
    const val PROGRESS_EVERY_MS = 20_000L
    const val WINDOW_MS = 5 * 60_000L
    const val MAX_CONTEXT = 6_000

    /** [text] in append-sized pieces, at sentence ends where it can. */
    fun chunks(text: String, limit: Int = APPEND_CHARS): List<String> {
      val clean = text.replace(Regex("\\s+"), " ").trim()
      if (clean.isEmpty()) return emptyList()
      if (clean.length <= limit) return listOf(clean)
      val out = ArrayList<String>()
      var current = ""
      for (sentence in clean.split(Regex("(?<=[.!?])\\s+"))) {
        if (sentence.length > limit) {
          if (current.isNotEmpty()) out += current
          current = ""
          sentence.chunked(limit).forEach { out += it }
          continue
        }
        val joined = if (current.isEmpty()) sentence else "$current $sentence"
        if (joined.length > limit) {
          out += current
          current = sentence
        } else {
          current = joined
        }
      }
      if (current.isNotEmpty()) out += current
      return out
    }
  }
}
