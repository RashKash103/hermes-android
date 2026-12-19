package io.github.rashkash103.hermes.data

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** A reply as it should be spoken: its words, without markdown's marks, code or links' addresses. */
object Speech {
  private val fence = Regex("(?ms)^\\s*(```|~~~).*?^\\s*\\1\\s*$")
  private val image = Regex("!\\[([^\\]]*)]\\([^)]*\\)")
  private val link = Regex("\\[([^\\]]+)]\\([^)]*\\)")
  private val url = Regex("[ \\t]*<?https?://[^\\s<>]*[^\\s<>.,;:!?)]>?")
  private val code = Regex("`([^`]+)`")
  private val strong = Regex("(\\*\\*|__|~~)(.+?)\\1")
  private val em = Regex("(?<![\\w*])[*_](\\S(?:.*?\\S)?)[*_](?![\\w*])")
  private val heading = Regex("(?m)^\\s{0,3}#{1,6}\\s+")
  private val bullet = Regex("(?m)^\\s*(?:[-*+]|\\d+[.)])\\s+")
  private val quote = Regex("(?m)^\\s*>\\s?")
  private val tableRule = Regex("(?m)^[ \\t]*\\|?[ \\t:|-]*-[ \\t:|-]*\\|[ \\t:|-]*(\\n|$)")
  private val pipes = Regex("\\s*\\|\\s*")
  private val blank = Regex("\\n{3,}")

  fun plain(markdown: String): String {
    var s = fence.replace(markdown, "")
    s = image.replace(s, "$1")
    s = link.replace(s, "$1")
    s = url.replace(s, "")
    s = code.replace(s, "$1")
    s = strong.replace(s, "$2")
    s = em.replace(s, "$1")
    s = heading.replace(s, "")
    s = bullet.replace(s, "")
    s = quote.replace(s, "")
    s = tableRule.replace(s, "")
    s = s.lines().joinToString("\n") { line -> pipes.replace(line.trim().trim('|').trim(), ", ") }
    return blank.replace(s, "\n\n").trim()
  }

  /** [text] in pieces the engine takes, split at sentence or line ends where it can. */
  fun chunks(text: String, max: Int): List<String> {
    val out = ArrayList<String>()
    var rest = text
    while (rest.length > max) {
      val cut = listOf("\n", ". ", "? ", "! ", ", ", " ").firstNotNullOfOrNull { sep ->
        rest.lastIndexOf(sep, max - 1).takeIf { it > max / 2 }?.plus(sep.length)
      } ?: max
      out += rest.substring(0, cut).trim()
      rest = rest.substring(cut)
    }
    if (rest.isNotBlank()) out += rest.trim()
    return out
  }
}

/**
 * Reads replies aloud with the phone's own text-to-speech: nothing leaves the phone. One reply at
 * a time; [speaking] is the key of the one being read.
 */
@Singleton
class ReadAloud @Inject constructor(@ApplicationContext private val context: Context) {
  private val _speaking = MutableStateFlow<String?>(null)
  val speaking: StateFlow<String?> = _speaking.asStateFlow()

  private var tts: TextToSpeech? = null
  private var ready = false
  private var waiting: Pair<String, String>? = null

  /** Reads [markdown] as [key], or stops if that's the one being read. */
  fun toggle(key: String, markdown: String) {
    if (_speaking.value == key) stop() else speak(key, markdown)
  }

  fun stop() {
    waiting = null
    tts?.stop()
    _speaking.value = null
  }

  private fun speak(key: String, markdown: String) {
    val text = Speech.plain(markdown).ifBlank { return }
    _speaking.value = key
    if (ready) {
      say(key, text)
      return
    }
    waiting = key to text
    if (tts == null) {
      tts = TextToSpeech(context) { status ->
        if (status == TextToSpeech.SUCCESS) {
          ready = true
          waiting?.let { (k, t) -> say(k, t) }
          waiting = null
        } else {
          tts = null
          waiting = null
          _speaking.value = null
        }
      }.apply { setOnUtteranceProgressListener(progress) }
    }
  }

  private fun say(key: String, text: String) {
    val t = tts ?: return
    val parts = Speech.chunks(text, TextToSpeech.getMaxSpeechInputLength() - 1)
    parts.forEachIndexed { i, part ->
      val id = if (i == parts.lastIndex) "$key#end" else "$key#$i"
      t.speak(part, if (i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, id)
    }
  }

  private val progress = object : UtteranceProgressListener() {
    override fun onStart(utteranceId: String?) = Unit

    override fun onDone(utteranceId: String?) {
      if (utteranceId == "${_speaking.value}#end") _speaking.value = null
    }

    @Deprecated("Deprecated in Java")
    override fun onError(utteranceId: String?) {
      if (utteranceId?.substringBeforeLast('#') == _speaking.value) _speaking.value = null
    }
  }
}
