package io.github.rashkash103.hermes.data

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CronTextTest {
  private fun say(s: String, h24: Boolean = false) = CronText.describe(s, h24, Locale.ENGLISH)

  @Test
  fun cronReadsAsWords() {
    assertEquals("At 07:00 AM, every day, Monday through Friday", say("0 7 * * 1-5"))
    assertEquals("At 07:00, every day, Monday through Friday", say("0 7 * * 1-5", h24 = true))
    assertEquals("At 06:30 AM, every day", say("30 6 * * *"))
    // Cron's 0 is Sunday, as croniter (Hermes) reads it.
    assertEquals("At 06:00 PM, every day, only on Sunday", say("0 18 * * 0"))
    assertEquals("Every 15 minutes, every hour, every day", say("*/15 * * * *"))
  }

  @Test
  fun wordsStayWords() {
    assertFalse(CronText.isCron("every 30m"))
    assertFalse(CronText.isCron("once at 2026-01-02 09:00"))
    assertFalse(CronText.isCron("every weekday at 9am please now"))
    assertNull(say("every 30m"))
    assertNull(say(""))
    assertTrue(CronText.isCron("0 7 * * MON-FRI"))
  }

  @Test
  fun hermesTimesFollowThePhoneClock() {
    val us = java.util.Locale.US
    assertEquals("every day at 8:00 AM", CronText.localTimes("every day at 08:00", use24Hour = false, locale = us))
    assertEquals("once at 2026-01-02 9:05 PM", CronText.localTimes("once at 2026-01-02 21:05", use24Hour = false, locale = us))
    assertEquals("every day at 08:00", CronText.localTimes("every day at 08:00", use24Hour = true, locale = us))
    assertEquals("every 30m", CronText.localTimes("every 30m", use24Hour = false, locale = us))
  }
}
