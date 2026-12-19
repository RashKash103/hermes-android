package io.github.rashkash103.hermes.data

/**
 * Find in a thread: which rows hold the words searched for. It searches what the thread shows as
 * text (messages, replies, side answers, scheduled deliveries, command output, notices), not tool
 * arguments or reasoning, which are folded away. Case and accents are ignored, and each word may
 * appear anywhere in the row, so "deploy friday" finds "Friday's deploy".
 */
object ThreadFind {
  /** The keys of the rows that match [query], oldest first; empty for a blank query. */
  fun matches(items: List<TranscriptItem>, query: String): List<String> {
    val words = fold(query).split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (words.isEmpty()) return emptyList()
    return items.mapNotNull { item ->
      val text = text(item)?.let(::fold) ?: return@mapNotNull null
      item.key.takeIf { words.all { it in text } }
    }
  }

  /** The text of a row that find looks in, or null for rows it skips. */
  fun text(item: TranscriptItem): String? = when (item) {
    is TranscriptItem.User -> item.text
    is TranscriptItem.Assistant -> item.text
    is TranscriptItem.SideResult -> listOfNotNull(item.question, item.text).joinToString("\n")
    is TranscriptItem.ScheduledDelivery -> item.jobName + "\n" + item.text
    is TranscriptItem.CommandResult -> item.command + "\n" + item.output
    is TranscriptItem.Notice -> item.text
    is TranscriptItem.TurnFailure -> item.message
    else -> null
  }

  private val marks = Regex("\\p{Mn}+")

  private fun fold(s: String): String =
    marks.replace(java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD), "").lowercase()
}
