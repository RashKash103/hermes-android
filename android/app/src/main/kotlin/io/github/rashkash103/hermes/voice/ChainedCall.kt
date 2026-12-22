package io.github.rashkash103.hermes.voice

import io.github.rashkash103.hermes.data.ThreadRepository
import io.github.rashkash103.hermes.data.VoiceTurn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * A chained call: the phone hears the user out (its own voice detection), Hermes transcribes it,
 * answers it as a turn of the thread (on its voice model, voice_turn), and the answer is said a
 * sentence at a time in Hermes' voice, or the phone's when Hermes has none. Talking over the
 * answer cuts it off, and the next turn tells Hermes so.
 *
 * Approvals stay on the screen: the call says one is waiting and never answers it.
 */
class ChainedCall(
  private val threads: ThreadRepository,
  private val api: VoiceApi,
  private val mic: Mic,
  private val speaker: CallSpeaker,
  private val hermesVoice: Boolean,
  private val state: MutableStateFlow<CallState>,
) {
  private val vad = Vad()
  private val lines = Channel<String>(Channel.UNLIMITED)
  private var reply: Job? = null
  private var heardOver = false

  @Volatile
  private var muted = false

  fun setMuted(on: Boolean) {
    muted = on
    if (on) vad.reset()
    state.update { it.copy(muted = on) }
  }

  /** Runs the call until cancelled. */
  suspend fun run() = coroutineScope {
    launch { speakLines() }
    state.update { it.copy(phase = CallPhase.Listening) }
    mic.frames { frame ->
      if (muted) return@frames
      val event = vad.feed(frame, loud = speaker.speaking)
      // Whoever is talking: Hermes while it speaks, else the user.
      state.update { it.copy(level = if (speaker.speaking) speaker.level() else vad.level) }
      when (event) {
        Vad.Event.Started -> {
          if (speaker.speaking || state.value.phase == CallPhase.Speaking) {
            // Talked over: the rest of the answer isn't said.
            heardOver = true
            reply?.cancel()
            drain()
            speaker.stop()
          }
          state.update { it.copy(phase = CallPhase.Hearing) }
        }
        is Vad.Event.Ended -> launch { heard(event.pcm, this@coroutineScope) }
        null -> Unit
      }
    }
  }

  private fun drain() {
    while (lines.tryReceive().isSuccess) Unit
  }

  private suspend fun heard(pcm: ShortArray, scope: CoroutineScope) {
    // Under a third of a second is a cough or a click.
    if (pcm.size < Vad.RATE / 3) {
      state.update { it.copy(phase = idlePhase()) }
      return
    }
    state.update { it.copy(phase = CallPhase.Thinking) }
    val text = runCatching { threads.transcribe(wav(pcm), "wav").trim() }.getOrElse {
      say("I couldn't make that out.")
      return
    }
    if (text.isEmpty()) {
      state.update { it.copy(phase = idlePhase()) }
      return
    }
    state.update { it.said(true, text) }
    if (Speech.isStop(text)) {
      state.update { it.copy(phase = CallPhase.Ended) }
      return
    }
    // A newer request replaces one still running: the answer said is for what was asked last.
    if (threads.transcript.value?.running == true) {
      threads.interrupt()
      withTimeoutOrNull(5_000) { threads.transcript.filterNotNull().first { !it.running } }
    }
    val interrupted = heardOver
    heardOver = false
    threads.submit(text, voice = VoiceTurn(live = false, interrupted = interrupted)) { refused ->
      scope.launch {
        say(if (refused.reason == "approval_requires_signature") "Answer that on your screen. I can't approve things by voice." else refused.describe())
      }
    }
    reply?.cancel()
    reply = scope.launch { follow() }
  }

  /** Hands the answer's sentences over as Hermes writes them, until the turn ends. */
  private suspend fun follow() {
    val spoken = SpokenReply()
    var toldApproval = false
    // The turn starts running a moment after it is sent.
    delay(300)
    threads.transcript.filterNotNull().first { t ->
      val r = Reply.of(t)
      state.update { it.copy(approval = r.approval, activity = if (r.final) null else r.tool, thinking = r.thinking) }
      if (r.approval && !toldApproval) {
        toldApproval = true
        lines.send("Hermes needs your OK. It's on your screen.")
      }
      spoken.next(r.text, r.final).forEach { lines.send(it) }
      r.final || spoken.done
    }
  }

  private suspend fun say(line: String) {
    lines.send(line)
  }

  /** Says each line in turn: one fetched while the one before plays. */
  private suspend fun speakLines() {
    while (true) {
      val first = lines.receive()
      // Short lines join the next ones, up to a few sentences, so there are fewer pauses.
      val batch = StringBuilder(first)
      while (batch.length < 240) batch.append(' ').append(lines.tryReceive().getOrNull() ?: break)
      val line = batch.toString()
      state.update { it.copy(phase = CallPhase.Speaking).said(false, line) }
      val audio = if (hermesVoice) api.speak(line) else null
      if (audio != null) speaker.play(audio.first, audio.second) else speaker.say(line)
      if (lines.isEmpty) state.update { it.copy(phase = idlePhase()) }
    }
  }

  private fun idlePhase(): CallPhase =
    if (threads.transcript.value?.running == true) CallPhase.Thinking else CallPhase.Listening
}
