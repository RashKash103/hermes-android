package io.github.rashkash103.hermes.data

/**
 * Hermes' thinking phrase, as `thinking.delta` carries it: `f"{face} {verb}..."` when a model call
 * starts (agent/turn_iteration_prep.py), "" when it ends. Verbs come from the skin's
 * `spinner.thinking_verbs` ("forging", "holding the line"), else Hermes' own list ("pondering").
 */
data class ThinkingPhrase(val face: String?, val words: String) {
  /** "Forging", or "(⚔) Forging" with [faces]. */
  fun label(faces: Boolean): String {
    val w = words.replaceFirstChar { it.titlecase() }
    return if (faces && face != null) "$face $w" else w
  }

  companion object {
    // The words start at the first lowercase letter after a space: faces hold spaces and letters
    // ("( •_•)>⌐■-■", "ಠ_ಠ") but none of their letters is lowercase right after a space.
    private val WORDS = Regex("""(?:^|\s)(\p{Ll}[\p{L}\p{M}'’ -]*?)\s*(?:\.\.\.|…)?\s*$""")
    private const val MAX = 60

    fun parse(text: String?): ThinkingPhrase? {
      val t = text?.trim()?.take(MAX * 2)?.takeIf { it.isNotEmpty() } ?: return null
      val m = WORDS.find(t)
      if (m == null) {
        // A language whose verbs have no case: keep the whole phrase, face and all.
        val whole = t.trimEnd('.', '…', ' ').takeIf { it.isNotEmpty() } ?: return null
        return ThinkingPhrase(null, whole.take(MAX))
      }
      val face = t.substring(0, m.range.first).trim().takeIf { it.isNotEmpty() }
      return ThinkingPhrase(face?.take(MAX / 2), m.groupValues[1].trim().take(MAX))
    }
  }
}

/** The settings for [ThinkingPhrase]s: show Hermes' words, and its faces with them. */
data class ThinkingStyle(val words: Boolean = true, val faces: Boolean = false)
