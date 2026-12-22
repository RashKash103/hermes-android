package io.github.rashkash103.hermes.voice

import android.content.Context
import io.github.rashkash103.hermes.core.rpc.RpcException
import io.github.rashkash103.hermes.data.ThreadRepository
import io.github.rashkash103.hermes.data.VoiceTurn
import java.nio.ByteBuffer
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.webrtc.AudioTrack
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.audio.JavaAudioDeviceModule

/**
 * A GPT-Live call over WebRTC. Hermes opens the session with its own credential and passes back
 * only the answer to the phone's offer ([VoiceApi.liveSession]); the phone then talks to the
 * vendor directly, and hands work to Hermes on the thread ([LiveConversation]).
 */
class LiveCall(
  private val context: Context,
  private val threads: ThreadRepository,
  private val api: VoiceApi,
  private val state: MutableStateFlow<CallState>,
) {
  private sealed interface Msg {
    class Event(val json: JsonObject) : Msg
    data object Tick : Msg
    data object Answer : Msg
    class Refused(val why: String) : Msg
  }

  private val inbox = Channel<Msg>(Channel.UNLIMITED)
  private var track: AudioTrack? = null
  private var conversation: LiveConversation? = null
  private var channel: DataChannel? = null
  private var frameless = false

  fun setMuted(on: Boolean) {
    track?.setEnabled(!on)
    conversation?.mute(on)
    state.update { it.copy(muted = on) }
  }

  private fun send(event: JsonObject) {
    val dc = channel?.takeIf { it.state() == DataChannel.State.OPEN } ?: return
    for (frame in LiveWire.encode(frameless, event)) {
      dc.send(DataChannel.Buffer(ByteBuffer.wrap(frame.toString().toByteArray(Charsets.UTF_8)), false))
    }
  }

  suspend fun run() = coroutineScope {
    PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(context.applicationContext).createInitializationOptions())
    val adm = JavaAudioDeviceModule.builder(context)
      .setUseHardwareAcousticEchoCanceler(true)
      .setUseHardwareNoiseSuppressor(true)
      .createAudioDeviceModule()
    val factory = PeerConnectionFactory.builder().setAudioDeviceModule(adm).createPeerConnectionFactory()
    val gathered = CompletableDeferred<Unit>()
    val dropped = CompletableDeferred<String>()
    val config = PeerConnection.RTCConfiguration(emptyList()).apply { sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN }
    val peer = factory.createPeerConnection(config, object : PeerConnection.Observer {
      override fun onIceGatheringChange(s: PeerConnection.IceGatheringState) {
        if (s == PeerConnection.IceGatheringState.COMPLETE) gathered.complete(Unit)
      }

      override fun onConnectionChange(s: PeerConnection.PeerConnectionState) {
        if (s == PeerConnection.PeerConnectionState.FAILED || s == PeerConnection.PeerConnectionState.DISCONNECTED) dropped.complete("The connection dropped.")
      }

      override fun onSignalingChange(s: PeerConnection.SignalingState) = Unit
      override fun onIceConnectionChange(s: PeerConnection.IceConnectionState) = Unit
      override fun onIceConnectionReceivingChange(b: Boolean) = Unit
      override fun onIceCandidate(c: IceCandidate) = Unit
      override fun onIceCandidatesRemoved(c: Array<out IceCandidate>) = Unit
      override fun onAddStream(s: MediaStream) = Unit
      override fun onRemoveStream(s: MediaStream) = Unit
      override fun onDataChannel(d: DataChannel) = Unit
      override fun onRenegotiationNeeded() = Unit
      override fun onAddTrack(r: RtpReceiver, s: Array<out MediaStream>) = Unit
    }) ?: error("The call couldn't start.")
    var releaseId: String? = null
    try {
      val source = factory.createAudioSource(MediaConstraints())
      val mic = factory.createAudioTrack("mic", source).also { track = it }
      peer.addTrack(mic, listOf("call"))
      // Opened before the offer, so the offer carries it.
      val dc = peer.createDataChannel("oai-events", DataChannel.Init())
      channel = dc
      dc.registerObserver(object : DataChannel.Observer {
        override fun onBufferedAmountChange(previous: Long) = Unit

        override fun onStateChange() {
          if (dc.state() == DataChannel.State.CLOSED) dropped.complete("The call ended.")
        }

        override fun onMessage(buffer: DataChannel.Buffer) {
          val bytes = ByteArray(buffer.data.remaining()).also { buffer.data.get(it) }
          runCatching { Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)) as? JsonObject }.getOrNull()?.let { inbox.trySend(Msg.Event(it)) }
        }
      })
      val offer = peer.sdp { o -> peer.createOffer(o, MediaConstraints()) }
      peer.done { o -> peer.setLocalDescription(o, offer) }
      // No STUN servers: the host candidates gather at once, and the vendor answers with them.
      withTimeoutOrNull(ICE_GATHER_MS) { gathered.await() }
      val local = peer.localDescription?.description ?: error("The call couldn't start.")
      val history = threads.transcript.value?.let { Reply.history(it) }.orEmpty()
      val answer = api.liveSession(local, history)
      releaseId = answer.releaseId
      frameless = answer.frameless
      peer.done { o -> peer.setRemoteDescription(o, SessionDescription(SessionDescription.Type.ANSWER, answer.sdp)) }

      val talk = LiveConversation(
        send = ::send,
        submit = { prompt, ctx ->
          state.update { it.copy(phase = CallPhase.Thinking, asked = prompt, thinking = null) }
          threads.submit(prompt, voice = VoiceTurn(live = true, context = ctx)) { e: RpcException ->
            inbox.trySend(Msg.Refused(if (e.reason == "approval_requires_signature") "That needs the user's OK on their phone's screen; tell them to look at it there." else e.describe()))
          }
        },
        onCaption = { user, text -> state.update { it.said(user, text) } },
      )
      talk.greet(answer.greeting)
      conversation = talk
      state.update { it.copy(phase = CallPhase.Listening) }

      // Hermes' answer, as it streams.
      launch {
        threads.transcript.filterNotNull().collect { t ->
          val r = Reply.of(t)
          state.update { it.copy(approval = r.approval, activity = if (r.final) null else r.tool, thinking = r.thinking) }
          inbox.trySend(Msg.Answer)
        }
      }
      launch {
        while (true) {
          delay(TICK_MS)
          inbox.trySend(Msg.Tick)
        }
      }
      // How loud each side is, from WebRTC's own stats, for the call screen's visualizer.
      launch {
        while (true) {
          delay(LEVEL_MS)
          peer.getStats { report ->
            var heard = 0.0
            var said = 0.0
            for (st in report.statsMap.values) {
              val level = (st.members["audioLevel"] as? Number)?.toDouble() ?: continue
              when (st.type) {
                "inbound-rtp" -> heard = maxOf(heard, level)
                "media-source" -> said = maxOf(said, level)
              }
            }
            // WebRTC's levels are linear amplitude: speech is quiet on that scale.
            val louder = if (heard > said * 0.6) heard else said
            state.update { it.copy(level = kotlin.math.sqrt(louder).toFloat().coerceIn(0f, 1f)) }
          }
        }
      }
      launch {
        val why = dropped.await()
        state.update { it.copy(phase = CallPhase.Ended, ended = why) }
      }
      for (msg in inbox) {
        when (msg) {
          Msg.Tick -> talk.tick()
          Msg.Answer -> threads.transcript.value?.let { talk.onReply(Reply.of(it)) }
          is Msg.Refused -> talk.refused(msg.why)
          is Msg.Event -> talk.onEvent(msg.json)?.let { why ->
            state.update { it.copy(phase = CallPhase.Ended, ended = if (why == "closed") null else "GPT-Live ended the call ($why).") }
          }
        }
        state.update {
          if (it.phase == CallPhase.Ended) it
          else it.copy(
            phase = when {
              talk.speaking -> CallPhase.Speaking
              threads.transcript.value?.running == true -> CallPhase.Thinking
              else -> CallPhase.Listening
            },
          )
        }
      }
    } finally {
      withContext(Dispatchers.Default + kotlinx.coroutines.NonCancellable) {
        conversation?.close()
        delay(150)
        releaseId?.let { api.release(it) }
        channel?.dispose()
        peer.dispose()
        factory.dispose()
        adm.release()
        track = null
        channel = null
        conversation = null
      }
    }
  }

  companion object {
    private const val ICE_GATHER_MS = 400L
    private const val TICK_MS = 200L
    private const val LEVEL_MS = 80L
  }
}

private suspend fun PeerConnection.sdp(start: (SdpObserver) -> Unit): SessionDescription = suspendCancellableCoroutine { cont ->
  start(object : SdpObserver {
    override fun onCreateSuccess(d: SessionDescription) = cont.resume(d)
    override fun onCreateFailure(e: String?) = cont.resumeWithException(IllegalStateException(e ?: "The call couldn't start."))
    override fun onSetSuccess() = Unit
    override fun onSetFailure(e: String?) = Unit
  })
}

private suspend fun PeerConnection.done(start: (SdpObserver) -> Unit): Unit = suspendCancellableCoroutine { cont ->
  start(object : SdpObserver {
    override fun onCreateSuccess(d: SessionDescription) = Unit
    override fun onCreateFailure(e: String?) = Unit
    override fun onSetSuccess() = cont.resume(Unit)
    override fun onSetFailure(e: String?) = cont.resumeWithException(IllegalStateException(e ?: "The call couldn't connect."))
  })
}
