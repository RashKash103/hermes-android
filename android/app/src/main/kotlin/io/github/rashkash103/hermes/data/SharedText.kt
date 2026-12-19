package io.github.rashkash103.hermes.data

/** Text another app shared to Hermes, as the draft of a new thread. */
object SharedText {
  /** Long enough for an email thread; past it the draft is cut. */
  const val MAX_CHARS = 100_000

  /**
   * The draft for an ACTION_SEND of plain text, or null for anything else. An email's subject leads
   * when the body doesn't already start with it.
   */
  fun draftOf(action: String?, type: String?, subject: CharSequence?, text: CharSequence?): String? {
    if (action != "android.intent.action.SEND" || type?.startsWith("text/") != true) return null
    val body = text?.toString()?.trim().orEmpty()
    val title = subject?.toString()?.trim().orEmpty()
    val draft = when {
      title.isEmpty() -> body
      body.isEmpty() -> title
      body.startsWith(title) -> body
      else -> "$title\n\n$body"
    }
    return draft.takeIf { it.isNotEmpty() }?.take(MAX_CHARS)
  }
}
