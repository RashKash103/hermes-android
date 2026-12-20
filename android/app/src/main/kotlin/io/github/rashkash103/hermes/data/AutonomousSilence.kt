package io.github.rashkash103.hermes.data

import java.text.Normalizer
import java.util.Locale

/**
 * Hermes' rule for an automated run (cron, webhook) that chose to say nothing: its reply is a
 * silence marker such as `[SILENT]`, alone, on its own first or last line, or opening the reply
 * (`[SILENT] nothing new`). Hermes delivers such a run nowhere but keeps its session, so the
 * thread list leaves it out too.
 *
 * A port of `is_autonomous_silence_response` in Hermes' gateway/response_filters.py (v1.0.7),
 * case for case: invisible format characters, code wrapping, padded or fullwidth brackets, the
 * translated markers, and a whole reply that is `[SILENT]` damaged by one letter or cut off.
 * Prose that mentions a marker mid-sentence is not silence.
 */
internal object AutonomousSilence {
  /** LIVE_GATEWAY_SILENT_MARKERS. */
  private val MARKERS = setOf(
    "[SILENT]", "SILENT", "NO_REPLY", "NO REPLY",
    "[静默]", "静默", "[沉默]", "沉默",
    "[审核]", "审核",
  )
  private val BRACKETED = MARKERS.filter { it.startsWith("[") }.sorted()
  private const val MARKER_LENGTH_CAP = 64
  private const val SILENT_LETTERS = "silent"

  // A canonical form's only whitespace is single spaces. No (?U) or \s here: Android's ICU regex
  // rejects the flag, and the JVM's \s is ASCII only.
  private val OPEN_PADDING = Regex("\\[ +")
  private val CLOSE_PADDING = Regex(" +\\]")

  /** Python's str.splitlines() boundaries. */
  private val LINE_BREAKS = Regex("\r\n|[\n\r\u000b\u000c\u001c\u001d\u001e\u0085\u2028\u2029]")

  fun matches(response: String): Boolean {
    val stripped = stripFormat(response).pyStrip()
    if (stripped.isEmpty()) return false
    val lines = stripped.split(LINE_BREAKS).filter { it.pyStrip().isNotEmpty() }
    val candidates = listOf(stripped, lines.first(), lines.last())
    val opening = canonical(stripLeadingCodeSpan(stripped))
    return BRACKETED.any { opening.startsWith(it) } ||
      isDamagedSilentMarker(stripped) ||
      candidates.any { isIntentional(it) || isIntentional(stripCodeWrap(it)) }
  }

  /** is_intentional_silence_response: the whole text is a marker. */
  private fun isIntentional(text: String): Boolean = candidates(text).any { it in MARKERS }

  private fun candidates(text: String): List<String> {
    val stripped = text.pyStrip()
    if (stripped.codePointCount(0, stripped.length) !in 1..MARKER_LENGTH_CAP) return emptyList()
    val depunctuated = stripEdgePunctuation(stripped)
    val forms = if (depunctuated == stripped) listOf(stripped) else listOf(stripped, depunctuated)
    return forms.map(::canonical)
  }

  private fun canonical(text: String): String {
    val words = stripFormat(text).pyStrip().uppercase(Locale.ROOT).pySplit()
    return words.joinToString(" ").replace(OPEN_PADDING, "[").replace(CLOSE_PADDING, "]")
  }

  /** Drops Unicode format characters (category Cf): zero-width spaces and joiners, BOM, bidi marks. */
  private fun stripFormat(text: String): String = buildString {
    text.codePoints().forEach { if (Character.getType(it) != Character.FORMAT.toInt()) appendCodePoint(it) }
  }

  private fun isEdgePunctuation(c: Char): Boolean = c != '[' && c != ']' && Character.getType(c).toByte() in PUNCTUATION

  private val PUNCTUATION = setOf(
    Character.CONNECTOR_PUNCTUATION, Character.DASH_PUNCTUATION, Character.START_PUNCTUATION,
    Character.END_PUNCTUATION, Character.INITIAL_QUOTE_PUNCTUATION, Character.FINAL_QUOTE_PUNCTUATION,
    Character.OTHER_PUNCTUATION,
  )

  private fun stripEdgePunctuation(text: String): String {
    var start = 0
    var end = text.length
    while (start < end && isEdgePunctuation(text[start])) start++
    while (end > start && isEdgePunctuation(text[end - 1])) end--
    return text.substring(start, end).pyStrip()
  }

  /** The content of a leading inline code span (`[SILENT]` note); unchanged when there is none. */
  private fun stripLeadingCodeSpan(text: String): String {
    if (!text.startsWith("`")) return text
    val run = text.length - text.trimStart('`').length
    val close = text.indexOf("`".repeat(run), run)
    return if (close != -1 && '\n' !in text.substring(run, close)) text.substring(run, close).pyStrip() else text
  }

  /** Peels a whole-value code fence, then symmetric inline backtick runs. */
  private fun stripCodeWrap(text: String): String {
    var t = text.pyStrip()
    if (t.startsWith("```") && t.endsWith("```") && t.length >= 6) {
      var inner = t.substring(3, t.length - 3)
      if ('\n' in inner) inner = inner.substringAfter('\n')
      t = inner.pyStrip()
    }
    while (t.length >= 2 && t.first() == '`' && t.last() == '`') t = t.trim('`').pyStrip()
    return t
  }

  /** A whole reply that is one bracketed token within one letter of `silent`, or a cut-off `[SIL`. */
  private fun isDamagedSilentMarker(text: String): Boolean {
    val folded = Normalizer.normalize(stripFormat(text), Normalizer.Form.NFKC).lowercase(Locale.ROOT)
    val form = stripEdgePunctuation(stripCodeWrap(folded))
    if (form.codePointCount(0, form.length) > MARKER_LENGTH_CAP) return false
    val (letters, closed) = bracketedToken(form) ?: return false
    val truncated = !closed && SILENT_LETTERS.startsWith(letters)
    return truncated || withinOneEdit(letters, SILENT_LETTERS)
  }

  /**
   * Python's fullmatch of `\[\s*([^\s\[\]]*)\s*(\]?)`: the token between `[` and an optional `]`,
   * with whitespace around it, and whether the bracket closed. Null when [form] isn't that shape.
   */
  private fun bracketedToken(form: String): Pair<String, Boolean>? {
    if (!form.startsWith("[")) return null
    var i = 1
    while (i < form.length && form[i].isPyWhitespace()) i++
    val start = i
    while (i < form.length && !form[i].isPyWhitespace() && form[i] != '[' && form[i] != ']') i++
    val letters = form.substring(start, i)
    while (i < form.length && form[i].isPyWhitespace()) i++
    val closed = i < form.length && form[i] == ']'
    if (closed) i++
    return if (i == form.length) letters to closed else null
  }

  /** Optimal-string-alignment distance of at most one: a dropped, extra, replaced or swapped letter. */
  private fun withinOneEdit(a: String, b: String): Boolean {
    if (kotlin.math.abs(a.length - b.length) > 1) return false
    if (a.length == b.length) {
      val diffs = a.indices.filter { a[it] != b[it] }
      return diffs.size <= 1 ||
        (diffs.size == 2 && diffs[1] == diffs[0] + 1 && a[diffs[0]] == b[diffs[1]] && a[diffs[1]] == b[diffs[0]])
    }
    val (short, long) = if (a.length < b.length) a to b else b to a
    return long.indices.any { long.removeRange(it, it + 1) == short }
  }

  /** Python's str.strip(): Unicode whitespace only (a zero-width space is not whitespace). */
  private fun String.pyStrip(): String = trim { it.isPyWhitespace() }

  /** Python's str.split() with no separator. */
  private fun String.pySplit(): List<String> = split { it.isPyWhitespace() }

  private inline fun String.split(isSeparator: (Char) -> Boolean): List<String> {
    val out = mutableListOf<String>()
    var start = -1
    forEachIndexed { i, c ->
      if (isSeparator(c)) {
        if (start >= 0) out += substring(start, i)
        start = -1
      } else if (start < 0) {
        start = i
      }
    }
    if (start >= 0) out += substring(start)
    return out
  }

  private fun Char.isPyWhitespace(): Boolean = isWhitespace() || this in "\u001c\u001d\u001e\u001f\u0085"
}
