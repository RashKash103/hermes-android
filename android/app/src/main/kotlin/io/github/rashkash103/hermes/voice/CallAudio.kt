package io.github.rashkash103.hermes.voice

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume

/** The phone's side of a call's sound: the line set up as a call, out of the loudspeaker. */
class CallRoute(context: Context) {
  private val audio = context.getSystemService(AudioManager::class.java)
  private var mode = AudioManager.MODE_NORMAL

  fun open() {
    mode = audio.mode
    // A call's mode turns on the phone's echo cancellation for the microphone.
    audio.mode = AudioManager.MODE_IN_COMMUNICATION
    audio.availableCommunicationDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET || it.type == AudioDeviceInfo.TYPE_USB_HEADSET || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET }
      ?.let { audio.setCommunicationDevice(it) }
      ?: audio.availableCommunicationDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }?.let { audio.setCommunicationDevice(it) }
  }

  fun close() {
    audio.clearCommunicationDevice()
    audio.mode = mode
  }
}

/** The microphone, 20 ms frames of 16 kHz mono PCM, echo-cancelled where the phone can. */
class Mic {
  private var record: AudioRecord? = null
  private var effects = emptyList<android.media.audiofx.AudioEffect>()

  /** Reads frames until the coroutine is cancelled. Needs the microphone permission. */
  @SuppressLint("MissingPermission")
  suspend fun frames(onFrame: (ShortArray) -> Unit) = withContext(Dispatchers.IO) {
    val min = AudioRecord.getMinBufferSize(Vad.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
    val r = AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, Vad.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, FRAME * 8))
    check(r.state == AudioRecord.STATE_INITIALIZED) { "The microphone didn't open." }
    record = r
    effects = buildList {
      if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(r.audioSessionId)?.also { it.enabled = true }?.let(::add)
      if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(r.audioSessionId)?.also { it.enabled = true }?.let(::add)
    }
    try {
      r.startRecording()
      val buf = ShortArray(FRAME)
      while (coroutineContext.isActive) {
        var got = 0
        while (got < FRAME) {
          val n = r.read(buf, got, FRAME - got)
          if (n < 0) error("The microphone stopped.")
          got += n
        }
        onFrame(buf.copyOf())
      }
    } finally {
      effects.forEach { it.release() }
      effects = emptyList()
      runCatching { r.stop() }
      r.release()
      record = null
    }
  }

  companion object {
    /** 20 ms at 16 kHz. */
    const val FRAME = 320
  }
}

/**
 * Says a call's sentences: Hermes' own audio when it has some, else the phone's text-to-speech.
 * [stop] cuts it off (the user talked over it).
 */
class CallSpeaker(private val context: Context) {
  private val attributes = AudioAttributes.Builder()
    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
    .build()
  private var player: MediaPlayer? = null
  /** Measures what the player plays, for the call screen's visualizer. */
  private var meter: android.media.audiofx.Visualizer? = null
  private var playing: CompletableDeferred<Unit>? = null
  private var tts: TextToSpeech? = null
  private var ttsReady: CompletableDeferred<Boolean>? = null

  @Volatile
  var speaking = false
    private set

  /** Plays [audio], a file of type [ext], to the end or until [stop]. */
  suspend fun play(audio: ByteArray, ext: String) {
    val file = File(context.cacheDir, "call-${UUID.randomUUID()}.$ext")
    try {
      withContext(Dispatchers.IO) { file.writeBytes(audio) }
      val done = CompletableDeferred<Unit>()
      withContext(Dispatchers.Main) {
        val p = MediaPlayer()
        p.setAudioAttributes(attributes)
        p.setDataSource(file.path)
        p.setOnCompletionListener { done.complete(Unit) }
        p.setOnErrorListener { _, _, _ -> done.complete(Unit); true }
        p.prepare()
        player = p
        playing = done
        speaking = true
        // Not every phone lets an app measure its own output: the screen then makes do without.
        meter = runCatching {
          android.media.audiofx.Visualizer(p.audioSessionId).apply {
            measurementMode = android.media.audiofx.Visualizer.MEASUREMENT_MODE_PEAK_RMS
            enabled = true
          }
        }.getOrNull()
        p.start()
      }
      try {
        done.await()
      } finally {
        withContext(Dispatchers.Main) { release() }
      }
    } finally {
      file.delete()
    }
  }

  /** Says [text] with the phone's own voice. */
  suspend fun say(text: String) {
    val engine = engine() ?: return
    val id = UUID.randomUUID().toString()
    speaking = true
    try {
      suspendCancellableCoroutine { cont ->
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
          override fun onStart(utteranceId: String?) = Unit

          override fun onDone(utteranceId: String?) {
            if (utteranceId == id && cont.isActive) cont.resume(Unit)
          }

          override fun onStop(utteranceId: String?, interrupted: Boolean) {
            if (utteranceId == id && cont.isActive) cont.resume(Unit)
          }

          @Deprecated("Deprecated in Java")
          override fun onError(utteranceId: String?) {
            if (utteranceId == id && cont.isActive) cont.resume(Unit)
          }
        })
        engine.speak(text.take(TextToSpeech.getMaxSpeechInputLength() - 1), TextToSpeech.QUEUE_FLUSH, null, id)
        cont.invokeOnCancellation { engine.stop() }
      }
    } finally {
      speaking = false
    }
  }

  private suspend fun engine(): TextToSpeech? {
    val ready = ttsReady ?: CompletableDeferred<Boolean>().also { d ->
      ttsReady = d
      withContext(Dispatchers.Main) {
        tts = TextToSpeech(context) { d.complete(it == TextToSpeech.SUCCESS) }.apply { setAudioAttributes(attributes) }
      }
    }
    return if (ready.await()) tts else null
  }

  /**
   * How loud Hermes' voice is now, 0..1: measured from the player, or, for the phone's own voice,
   * which can't be measured, a gentle rise and fall while it talks.
   */
  fun level(): Float {
    if (!speaking) return 0f
    val m = meter ?: return (0.35 + 0.2 * kotlin.math.sin(System.nanoTime() / 9e7)).toFloat()
    val peakRms = android.media.audiofx.Visualizer.MeasurementPeakRms()
    if (runCatching { m.getMeasurementPeakRms(peakRms) }.getOrNull() != android.media.audiofx.Visualizer.SUCCESS) return 0.3f
    // In millibels, -9600 for silence: speech sits around -3000 to -1000.
    return ((peakRms.mRms + 4500) / 4000f).coerceIn(0f, 1f)
  }

  fun stop() {
    playing?.complete(Unit)
    tts?.stop()
    speaking = false
  }

  private fun release() {
    meter?.release()
    meter = null
    player?.release()
    player = null
    playing = null
    speaking = false
  }

  fun close() {
    stop()
    meter?.release()
    meter = null
    player?.release()
    player = null
    tts?.shutdown()
    tts = null
  }
}
