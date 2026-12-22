package io.github.rashkash103.hermes.voice

/**
 * Turning Hermes' written reply into what a call says aloud, a sentence at a time while it streams.
 * A long reply is cut: its start is said, then the rest is left to the chat, as Hermes' own voice
 * surfaces do (speech/voice/live_delegation.py: about 90 words, keeping about 60).
 */
object Speech {
  /** Past this many words the reply is cut. */
  const val WORD_CAP = 90

  /** What a cut reply ends with. */
  const val FULL_ANSWER = "The full answer is in the chat."

  private val fence = Regex("(?ms)^\\s*(```|~~~).*?(^\\s*\\1\\s*$|\\z)")
  private val directive = Regex("(?m)^::[a-z-]+.*$")

  /** [markdown] as words to say: no code, links or markup ([io.github.rashkash103.hermes.data.Speech.plain]). */
  fun clean(markdown: String): String {
    var s = fence.replace(markdown, "\nThere's code in the chat.\n")
    s = directive.replace(s, "")
    return io.github.rashkash103.hermes.data.Speech.plain(s)
      // A line or paragraph ends a sentence, so a list is said item by item.
      .replace(Regex("([^.!?:;,\\s])[ \\t]*\\n\\s*"), "$1. ")
      .replace(Regex("\\s+"), " ")
      .trim()
  }

  private val sentenceEnd = Regex("(?<=[.!?…])[\"')\\]]*\\s+")

  /** [text] split into sentences; the last one is unfinished unless [final]. */
  fun sentences(text: String, final: Boolean): Pair<List<String>, String> {
    val parts = text.split(sentenceEnd).map { it.trim() }.filter { it.isNotEmpty() }
    if (parts.isEmpty()) return emptyList<String>() to ""
    // While it streams, the last piece may still grow ("3." of "3.5"): held until more comes.
    if (final) return parts to ""
    return parts.dropLast(1) to parts.last()
  }

  /** Spoken alone, these end the call ("Goodbye", "hang up"). */
  private val stops = setOf(
    "bye", "goodbye", "bye bye", "bye-bye", "hang up", "end call", "end the call", "stop the call",
    "that's all", "that is all", "thats all", "we're done", "were done",
  )

  fun isStop(said: String): Boolean =
    said.lowercase().replace(Regex("[^\\p{L}\\p{N}' -]"), " ").replace(Regex("\\s+"), " ").trim()
      .removePrefix("ok ").removePrefix("okay ").removePrefix("thanks ").removePrefix("thank you ")
      .let { it in stops }
}

/**
 * Hands over a streaming reply a sentence at a time: [next] returns the sentences not said yet,
 * cut once [Speech.WORD_CAP] words are said (then [Speech.FULL_ANSWER], once, when the reply is
 * longer). Feed it the whole reply so far each time.
 */
class SpokenReply {
  private var said = 0
  private var words = 0
  private var cut = false

  val done: Boolean get() = cut

  fun next(reply: String, final: Boolean): List<String> {
    if (cut) return emptyList()
    val (sentences, _) = Speech.sentences(Speech.clean(reply), final)
    val fresh = sentences.drop(said)
    said = sentences.size
    val out = mutableListOf<String>()
    for (s in fresh) {
      val n = s.split(' ').size
      if (words > 0 && words + n > Speech.WORD_CAP) {
        out += Speech.FULL_ANSWER
        cut = true
        break
      }
      out += s
      words += n
    }
    return out
  }
}
