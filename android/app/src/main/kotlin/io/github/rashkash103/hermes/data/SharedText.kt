package io.github.rashkash103.hermes.data

/**
 * What another app shared: text as a new thread's draft, files (content:// URIs), or both.
 * [dictate] opens the new thread listening (the widget's mic).
 */
data class Shared(val draft: String?, val files: List<String>, val dictate: Boolean = false, val temporary: Boolean = false) {
  val isEmpty: Boolean get() = draft == null && files.isEmpty()
}

object SharedText {
  /** Long enough for an email thread; past it the draft is cut. */
  const val MAX_CHARS = 100_000

  /** Files past this many are left out, like the photo picker's limit. */
  const val MAX_FILES = 10

  private const val SEND = "android.intent.action.SEND"
  private const val SEND_MULTIPLE = "android.intent.action.SEND_MULTIPLE"
  private const val PROCESS_TEXT = "android.intent.action.PROCESS_TEXT"

  /**
   * Text selected in another app, from "Ask Hermes" in its selection menu: a new thread's draft
   * that quotes it, with room under the quote for the question.
   */
  fun selected(action: String?, text: CharSequence?): Shared? {
    if (action != PROCESS_TEXT) return null
    val body = text?.toString()?.trim().orEmpty().take(MAX_CHARS)
    if (body.isEmpty()) return null
    return Shared(body.lines().joinToString("\n") { if (it.isBlank()) ">" else "> $it" } + "\n\n", emptyList())
  }

  /**
   * A share (ACTION_SEND or ACTION_SEND_MULTIPLE), or null for any other intent or an empty one.
   * The text becomes the draft, an email's subject first when the body doesn't already start with
   * it; [streams] (EXTRA_STREAM) become files.
   */
  fun of(action: String?, subject: CharSequence?, text: CharSequence?, streams: List<String> = emptyList()): Shared? {
    if (action != SEND && action != SEND_MULTIPLE) return null
    val body = text?.toString()?.trim().orEmpty()
    val title = subject?.toString()?.trim().orEmpty()
    val draft = when {
      title.isEmpty() -> body
      body.isEmpty() -> title
      body.startsWith(title) -> body
      else -> "$title\n\n$body"
    }
    return Shared(draft.takeIf { it.isNotEmpty() }?.take(MAX_CHARS), streams.take(MAX_FILES)).takeIf { !it.isEmpty }
  }
}
