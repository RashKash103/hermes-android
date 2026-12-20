package io.github.rashkash103.hermes.ui.artifacts

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * What a pinned dashboard's card lists: the dashboard's own preview when it gives one, else the next
 * few dated things in its calendar or galleries ("Fallout Season 3 · Jan 14"). Empty leaves the card
 * to its stats.
 */
internal object PinPreview {
  const val LINES = 3

  fun lines(d: Dashboard, today: LocalDate, locale: Locale = Locale.getDefault()): List<Dashboard.Item> {
    d.preview?.let { return it.take(LINES) }
    val day = DateTimeFormatter.ofPattern("MMM d", locale)
    val dated = d.sections.flatMap { s ->
      when (s) {
        is Dashboard.Calendar -> s.events.map { it.title to it.date }
        is Dashboard.Gallery -> s.items.mapNotNull { t -> t.date?.let { t.title to it } }
        else -> emptyList()
      }
    }
    return dated.filter { !it.second.isBefore(today) }
      .distinctBy { it.first.lowercase() }
      .sortedBy { it.second }
      .take(LINES)
      .map { (title, date) -> Dashboard.Item(title, null, countdown(date, today, locale).takeIf { date.isBefore(today.plusDays(14)) } ?: date.format(day), null) }
  }
}
