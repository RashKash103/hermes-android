package io.github.rashkash103.hermes.voice

import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Finds where the user starts and stops talking in the microphone's 16-bit mono PCM, a frame at a
 * time, against a noise floor it learns from the quiet between words. An utterance ends after
 * [silenceMs] of quiet (Hermes' own default is about a second) or at [maxMs].
 *
 * [loud] raises the bar, for while the call itself is talking: the phone's echo cancellation
 * leaves some of it, and only the user talking over it should count.
 */
class Vad(
  private val rate: Int = RATE,
  private val silenceMs: Int = 1_000,
  private val maxMs: Int = 60_000,
  private val startMs: Int = 120,
  private val preRollMs: Int = 300,
) {
  sealed interface Event {
    data object Started : Event

    /** The utterance, PCM, pre-roll included. */
    class Ended(val pcm: ShortArray) : Event
  }

  private var floor = 300.0
  private var voicedMs = 0
  private var quietMs = 0
  private var talking = false
  private val preRoll = ArrayDeque<ShortArray>()
  private val utterance = ArrayList<ShortArray>()
  private var utteranceMs = 0

  /** The last frame's level, 0..1, for the call screen. */
  var level = 0f
    private set

  val speaking: Boolean get() = talking

  /** Forgets anything half heard (after a mute, or while the answer is being fetched). */
  fun reset() {
    talking = false
    voicedMs = 0
    quietMs = 0
    utterance.clear()
    utteranceMs = 0
  }

  fun feed(frame: ShortArray, loud: Boolean = false): Event? {
    val ms = frame.size * 1000 / rate
    val rms = rms(frame)
    level = (rms / 6000.0).coerceIn(0.0, 1.0).toFloat()
    val threshold = max(floor * 3.0, MIN_LEVEL) * if (loud) 2.5 else 1.0
    val voiced = rms > threshold
    if (!talking) {
      // The room's noise, learned only while the call is quiet: its own voice isn't the room.
      if (!voiced && !loud) floor = floor * 0.95 + rms * 0.05
      preRoll.addLast(frame)
      while (preRoll.sumOf { it.size } * 1000 / rate > preRollMs) preRoll.removeFirst()
      voicedMs = if (voiced) voicedMs + ms else 0
      if (voicedMs >= startMs) {
        talking = true
        quietMs = 0
        utterance.clear()
        utterance.addAll(preRoll)
        utteranceMs = utterance.sumOf { it.size } * 1000 / rate
        preRoll.clear()
        return Event.Started
      }
      return null
    }
    utterance += frame
    utteranceMs += ms
    quietMs = if (voiced) 0 else quietMs + ms
    if (quietMs >= silenceMs || utteranceMs >= maxMs) {
      val pcm = ShortArray(utterance.sumOf { it.size })
      var at = 0
      for (f in utterance) {
        f.copyInto(pcm, at)
        at += f.size
      }
      reset()
      return Event.Ended(pcm)
    }
    return null
  }

  companion object {
    const val RATE = 16_000

    /** Below this, never speech, however quiet the room. */
    const val MIN_LEVEL = 450.0

    fun rms(frame: ShortArray): Double {
      if (frame.isEmpty()) return 0.0
      var sum = 0.0
      for (s in frame) sum += s.toDouble() * s
      return sqrt(sum / frame.size)
    }
  }
}

/** 16-bit mono PCM as a WAV file, for Hermes' speech-to-text. */
fun wav(pcm: ShortArray, rate: Int = Vad.RATE): ByteArray {
  val data = pcm.size * 2
  val out = ByteArrayOutputStream(44 + data)
  fun int(v: Int) = repeat(4) { out.write((v shr (8 * it)) and 0xff) }
  fun short(v: Int) = repeat(2) { out.write((v shr (8 * it)) and 0xff) }
  out.write("RIFF".toByteArray())
  int(36 + data)
  out.write("WAVEfmt ".toByteArray())
  int(16)
  short(1)
  short(1)
  int(rate)
  int(rate * 2)
  short(2)
  short(16)
  out.write("data".toByteArray())
  int(data)
  for (s in pcm) short(s.toInt())
  return out.toByteArray()
}
