package io.github.rashkash103.hermes.data

import it.burning.cron.CronExpressionDescriptor
import it.burning.cron.CronExpressionParser
import java.util.Locale

/**
 * Says a routine's schedule in words. Hermes shows a cron schedule as the expression it was given
 * ("0 7 * * 1-5") and others as words already ("every 30m", "once at 2026-01-02 09:00"): only the
 * first is translated, by the cron-expression-descriptor port, set to verbose.
 */
object CronText {
  private val field = Regex("""[0-9*/,?LW#A-Za-z-]+""")

  /** Whether [schedule] reads as a 5–7 part cron expression rather than words. */
  fun isCron(schedule: String): Boolean {
    val parts = schedule.trim().split(Regex("\\s+"))
    if (parts.size !in 5..7 || !parts.all { field.matches(it) }) return false
    // Words like "every day at 9am" have letters in most parts; cron has digits or * in nearly all.
    return parts.count { p -> p.any { it.isDigit() || it == '*' || it == '?' } } >= parts.size - 1
  }

  /** "At 07:00 AM, Monday through Friday", or null when [schedule] isn't cron or won't parse. */
  fun describe(schedule: String, use24Hour: Boolean = false, locale: Locale = Locale.getDefault()): String? {
    if (!isCron(schedule)) return null
    val options = CronExpressionParser.Options().apply {
      isVerbose = true
      isThrowExceptionOnParseError = true
      isUse24HourTimeFormat = use24Hour
      setLocale(locale)
    }
    return runCatching { CronExpressionDescriptor.getDescription(schedule.trim(), options) }
      .getOrNull()
      ?.takeIf { it.isNotBlank() }
  }
}
