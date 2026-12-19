package io.github.rashkash103.hermes.capture

import android.content.Context
import android.media.MediaRecorder
import java.io.File

/**
 * Records a voice note on the phone: AAC in an MPEG-4 file, mono at 16 kHz and 32 kb/s, which is
 * about 4 KB a second. [MAX_MS] stops it. The file is the app's own cache and is deleted after.
 */
class VoiceRecorder(private val context: Context) {
  private var recorder: MediaRecorder? = null
  private var file: File? = null

  /** Starts recording; false when the microphone couldn't be opened. */
  fun start(): Boolean {
    stop()
    val out = File.createTempFile("voice-", ".m4a", context.cacheDir)
    return try {
      recorder = MediaRecorder(context).apply {
        setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
        setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
        setAudioChannels(1)
        setAudioSamplingRate(16_000)
        setAudioEncodingBitRate(32_000)
        setMaxDuration(MAX_MS)
        setOutputFile(out)
        prepare()
        start()
      }
      file = out
      true
    } catch (e: Exception) {
      recorder?.release()
      recorder = null
      out.delete()
      false
    }
  }

  /** Stops and returns the note, or null when there is none worth sending (too short, or failed). */
  fun stop(): ByteArray? {
    val r = recorder ?: return null
    val f = file
    recorder = null
    file = null
    val ok = try {
      r.stop()
      true
    } catch (e: RuntimeException) {
      false // stopped before any audio arrived
    } finally {
      r.release()
    }
    return try {
      f?.takeIf { ok && it.length() > MIN_BYTES }?.readBytes()
    } finally {
      f?.delete()
    }
  }

  companion object {
    const val MAX_MS = 120_000
    const val EXT = "m4a"

    /** Less than this is a tap, not a note. */
    private const val MIN_BYTES = 2_000L
  }
}
