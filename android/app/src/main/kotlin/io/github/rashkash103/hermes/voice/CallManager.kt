package io.github.rashkash103.hermes.voice

import android.content.Context
import android.content.Intent
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.rashkash103.hermes.data.Gateway
import io.github.rashkash103.hermes.data.ThreadRepository
import io.github.rashkash103.hermes.di.AppScope
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * The call in progress, if any: one at a time, on the open thread. It belongs to the app, not a
 * screen, so it keeps going with the screen off ([CallService] holds the microphone meanwhile).
 */
@Singleton
class CallManager @Inject constructor(
  @ApplicationContext private val context: Context,
  private val threads: ThreadRepository,
  gateway: Gateway,
  @AppScope private val scope: CoroutineScope,
) {
  private val api = VoiceApi(gateway)
  private val _state = MutableStateFlow<CallState?>(null)

  /** The call, or null when there's none. An ended call stays until [dismiss], to say why. */
  val state: StateFlow<CallState?> = _state.asStateFlow()

  private var job: Job? = null
  private var mute: ((Boolean) -> Unit)? = null

  /** Calls Hermes on the open thread; on GPT-Live when Hermes is set to it, or when [live]. */
  fun start(live: Boolean? = null) {
    val sessionId = threads.transcript.value?.sessionId ?: return
    if (job?.isActive == true) return
    val flow = MutableStateFlow(CallState(sessionId, live = live == true))
    _state.value = flow.value
    job = scope.launch {
      val forward = launch { flow.collect { _state.value = it } }
      val route = CallRoute(context)
      val speaker = CallSpeaker(context)
      try {
        val status = api.status()
        val onLive = live ?: status.live
        flow.update { it.copy(live = onLive && status.liveAvailable, canGoLive = !onLive && status.liveAvailable) }
        context.startForegroundService(Intent(context, CallService::class.java))
        route.open()
        // Ends on its own when the user opens another thread.
        val left = launch {
          threads.transcript.map { it?.sessionId }.filter { it != sessionId }.first()
          flow.update { it.copy(phase = CallPhase.Ended, ended = "You opened another thread.") }
        }
        val ended = launch { flow.first { it.phase == CallPhase.Ended } ; job?.cancel() }
        if (flow.value.live) {
          val call = LiveCall(context, threads, api, flow)
          mute = call::setMuted
          call.run()
        } else {
          val call = ChainedCall(threads, api, Mic(), speaker, status.speaks, flow)
          mute = call::setMuted
          call.run()
        }
        left.cancel()
        ended.cancel()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        flow.update { it.copy(phase = CallPhase.Ended, ended = e.message ?: "The call dropped.") }
      } finally {
        mute = null
        speaker.close()
        route.close()
        flow.update { if (it.phase == CallPhase.Ended) it else it.copy(phase = CallPhase.Ended) }
        _state.value = flow.value
        forward.cancel()
        context.stopService(Intent(context, CallService::class.java))
      }
    }
  }

  fun setMuted(on: Boolean) {
    mute?.invoke(on)
  }

  /** Hangs up. */
  fun hangUp() {
    job?.cancel()
    job = null
    _state.update { it?.copy(phase = CallPhase.Ended) }
  }

  /** Puts an ended call away. */
  fun dismiss() {
    if (job?.isActive != true) _state.value = null
  }

  /** Hangs up and calls again on GPT-Live. */
  fun goLive() {
    val old = job
    hangUp()
    scope.launch {
      old?.join()
      _state.value = null
      start(live = true)
    }
  }
}
