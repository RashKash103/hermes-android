package io.github.rashkash103.hermes.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RoutineEditTest {
  // As tools/cronjob_consent.py approve_job_edit words it (v1.1.1).
  private val card = "Change \"Morning digest\": prompt: Summarize my unread email; and list today's meetings, " +
    "then post it -> Summarize my unread email and news; and list today's meetings, then post it; " +
    "schedule: every day at 07:00 -> every weekday at 07:30; delivers to: (none) -> this thread; " +
    "next run Mon Jan 04 07:30 EST\nWhy: you said \"make the digest weekdays only\""

  @Test
  fun eachChangedFieldComesApartEvenWithSemicolonsInAValue() {
    val e = RoutineEdit.parse(card)!!
    assertEquals("Morning digest", e.name)
    assertEquals(listOf("prompt", "schedule", "delivers to"), e.changes.map { it.label })
    assertEquals("Summarize my unread email; and list today's meetings, then post it", e.changes[0].before)
    assertEquals("Summarize my unread email and news; and list today's meetings, then post it", e.changes[0].after)
    assertEquals("", e.changes[2].before)
    assertEquals(listOf("next run Mon Jan 04 07:30 EST"), e.notes)
    assertEquals(listOf("Why: you said \"make the digest weekdays only\""), e.why)
  }

  @Test
  fun aPromptOverSeveralLinesStaysWhole() {
    val e = RoutineEdit.parse("Change \"x\": prompt: line one\nline two -> line one\nline 2\nWhy: Hermes suggested it; you did not ask for a job this turn")!!
    assertEquals("line one\nline two", e.changes.single().before)
    assertEquals("line one\nline 2", e.changes.single().after)
  }

  @Test
  fun anythingElseIsNotAnEditCard() {
    assertNull(RoutineEdit.parse("Run the backup every night"))
    assertNull(RoutineEdit.parse("Change \"x\": something odd"))
  }

  @Test
  fun theDiffMarksOnlyTheWordsThatChanged() {
    val runs = WordDiff.of("check the weather and email me", "check the news and text me")
    assertEquals("check the weather and email me", runs.filter { it.kind != WordDiff.Kind.Added }.joinToString("") { it.text })
    assertEquals("check the news and text me", runs.filter { it.kind != WordDiff.Kind.Removed }.joinToString("") { it.text })
    assertEquals(listOf("weather ", "email "), runs.filter { it.kind == WordDiff.Kind.Removed }.map { it.text })
  }

  @Test
  fun longUnchangedStretchesAreCutDown() {
    val words = (1..60).joinToString(" ") { "w$it" }
    val runs = WordDiff.condensed(WordDiff.of("$words old", "$words new"))
    val same = runs.first()
    assertTrue(same.text.startsWith("… "))
    assertTrue(same.text.length < 40)
    assertEquals(listOf("old", "new"), runs.drop(1).map { it.text })
  }
}
