package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.ui.artifacts.ArtifactBlocks
import io.github.rashkash103.hermes.ui.artifacts.ArtifactKind
import io.github.rashkash103.hermes.ui.artifacts.Dashboard
import io.github.rashkash103.hermes.ui.artifacts.Dashboard.Tone
import io.github.rashkash103.hermes.ui.artifacts.ReplyPart
import io.github.rashkash103.hermes.ui.artifacts.formatNumber
import io.github.rashkash103.hermes.ui.artifacts.niceCeiling
import io.github.rashkash103.hermes.ui.artifacts.pointAt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DashboardTest {
  @Test
  fun parsesEverySectionType() {
    val d = Dashboard.parse(
      """
      {"title": "CI", "subtitle": "main", "sections": [
        {"type": "stats", "items": [{"label": "Runs", "value": 412, "delta": "-5%", "trend": "down"},
                                    {"label": "Median", "value": "6m", "trend": "up", "good": false},
                                    {"label": "Flaky", "value": "7", "tone": "warning"}]},
        {"type": "chart", "title": "Per day", "chart": "stacked", "x": ["a", "b", "c"],
         "series": [{"name": "Passed", "tone": "good", "values": [1, 2]}, {"values": [null, null]}]},
        {"type": "table", "columns": ["name", {"key": "s", "label": "Status", "format": "status"}],
         "rows": [{"name": "x", "s": "Passed"}, ["y", "Failed", "extra"]]},
        {"type": "text", "markdown": "**hi**"},
        {"type": "callout", "text": "careful", "tone": "warn"},
        {"type": "list", "items": [{"title": "one", "meta": "4 of 30"}, {"subtitle": "no title"}]},
        {"type": "progress", "items": [{"label": "cover", "value": 94}, {"label": "half", "value": 0.5}]},
        {"type": "timeline", "items": [{"time": "today", "title": "ship", "tone": "good"}]}
      ]}
      """.trimIndent(),
    )!!
    assertEquals("CI", d.title)
    assertEquals("main", d.subtitle)
    assertEquals(8, d.sections.size)

    val stats = d.sections[0] as Dashboard.Stats
    assertEquals("412", stats.items[0].value)
    // Down is bad unless the stat says down is good; up is good unless it says otherwise.
    assertEquals(listOf(Tone.Bad, Tone.Bad, Tone.Warning), stats.items.map { it.tone })

    val chart = d.sections[1] as Dashboard.Chart
    assertEquals("stacked", chart.style)
    // A series with no values is dropped; a short one is padded to the x axis.
    assertEquals(1, chart.series.size)
    assertEquals(listOf(1.0, 2.0, null), chart.series[0].values)

    val table = d.sections[2] as Dashboard.Table
    assertEquals(listOf("name", "Status"), table.columns.map { it.label })
    assertEquals(listOf("text", "status"), table.columns.map { it.format })
    assertEquals(2, table.rows.size)
    assertEquals(2, table.rows[1].size)

    assertEquals(Tone.Warning, (d.sections[4] as Dashboard.Callout).tone)
    assertEquals(1, (d.sections[5] as Dashboard.ItemList).items.size)
    // A value over 1 is out of 100 unless a max is given; up to 1, a fraction.
    assertEquals(listOf(0.94, 0.5), (d.sections[6] as Dashboard.Progress).items.map { it.value })
    assertEquals(Tone.Good, (d.sections[7] as Dashboard.Timeline).items[0].tone)
  }

  @Test
  fun skipsWhatItCantShowButNotTheRest() {
    val d = Dashboard.parse("""{"sections": [{"type": "sparkle"}, {"type": "chart", "x": []}, "text", {"type": "text", "text": "kept"}]}""")!!
    assertEquals(listOf(Dashboard.Text(null, "kept")), d.sections)
    assertNull(Dashboard.parse("not json"))
    assertNull(Dashboard.parse("""{"sections": [{"type": "sparkle"}]}"""))
    assertNull(Dashboard.parse("[]"))
  }

  @Test
  fun statusWordsHaveTones() {
    assertEquals(Tone.Good, Dashboard.statusTone(" Passed "))
    assertEquals(Tone.Bad, Dashboard.statusTone("failed"))
    assertEquals(Tone.Warning, Dashboard.statusTone("Running"))
    assertEquals(Tone.Neutral, Dashboard.statusTone("whatever"))
  }

  @Test
  fun numbersAreShortAndAxesRound() {
    assertEquals("1,234", formatNumber(1234.0))
    assertEquals("12.3k", formatNumber(12_340.0))
    assertEquals("2.5M", formatNumber(2_500_000.0))
    assertEquals("6.25", formatNumber(6.25))
    assertEquals("0.125", formatNumber(0.125))
    assertEquals(50.0, niceCeiling(41.0), 1e-9)
    assertEquals(2.5, niceCeiling(2.1), 1e-9)
    assertEquals(1.0, niceCeiling(0.0), 1e-9)
    // Four gridline steps, whole for counts.
    assertEquals(8.0, io.github.rashkash103.hermes.ui.artifacts.axisTop(5.0, whole = true), 1e-9)
    assertEquals(4.0, io.github.rashkash103.hermes.ui.artifacts.axisTop(3.0, whole = true), 1e-9)
    assertEquals(60.0, io.github.rashkash103.hermes.ui.artifacts.axisTop(41.0, whole = true), 1e-9)
    assertEquals(1.0, io.github.rashkash103.hermes.ui.artifacts.axisTop(0.9, whole = false), 1e-9)
  }

  @Test
  fun aTouchPicksThePointUnderIt() {
    assertNull(pointAt(10f, 440f, 40f, 4))
    assertEquals(0, pointAt(41f, 440f, 40f, 4))
    assertEquals(2, pointAt(260f, 440f, 40f, 4))
    assertEquals(3, pointAt(999f, 440f, 40f, 4))
  }

  @Test
  fun aFencedDashboardBecomesACard() {
    val parts = ArtifactBlocks.split("Here:\n```dashboard\n{\"title\": \"Pulse\", \"sections\": [{\"type\": \"text\", \"text\": \"x\"}]}\n```")
    val artifact = (parts[1] as ReplyPart.Block).artifact
    assertEquals(ArtifactKind.Dashboard, artifact.kind)
    assertEquals("Pulse", artifact.title)
    assertEquals(ArtifactKind.Dashboard, ArtifactKind.ofTool("dashboard"))
  }

  @Test
  fun galleriesAndCalendarsParse() {
    val d = Dashboard.parse(
      """
      {"sections": [
        {"type": "gallery", "shape": "square", "items": [
          {"title": "Dune", "image": "https://covers.example.com/d.jpg", "date": "2026-12-28"},
          {"title": "No picture", "image": "http://insecure.example.com/x.jpg"},
          {"subtitle": "no title"}]},
        {"type": "calendar", "events": [
          {"date": "2026-12-28T20:00:00Z", "title": "Dune", "tone": "good"},
          {"date": "someday", "title": "Bad date"},
          {"date": "2026-12-01", "title": "First"}]}
      ]}
      """.trimIndent(),
    )!!
    val g = d.sections[0] as Dashboard.Gallery
    assertEquals("square", g.shape)
    assertEquals(2, g.items.size)
    assertEquals(java.time.LocalDate.of(2026, 12, 28), g.items[0].date)
    // Only https pictures: the plugin fetches nothing else.
    assertNull(g.items[1].image)
    val c = d.sections[1] as Dashboard.Calendar
    assertEquals(listOf("First", "Dune"), c.events.map { it.title })
  }

  @Test
  fun countdownsReadNaturally() {
    val today = java.time.LocalDate.of(2026, 12, 20)
    val cd = { days: Long -> io.github.rashkash103.hermes.ui.artifacts.countdown(today.plusDays(days), today) }
    assertEquals("Today", cd(0))
    assertEquals("Tomorrow", cd(1))
    assertEquals("In 9 days", cd(9))
    assertEquals("Just out", cd(-4))
    assertEquals("Out", cd(-40))
  }

  @Test
  fun formsParseTheirFields() {
    val d = Dashboard.parse(
      """
      {"title": "Releases", "sections": [{"type": "form", "title": "Track a release", "submit": "Add release", "fields": [
        {"key": "title", "label": "Title", "required": true},
        {"key": "kind", "label": "Kind", "options": ["Film", "Show"]},
        {"label": "When", "type": "date"},
        {"label": "Broken select", "type": "select"},
        {"key": "nolabel"}
      ]}]}
      """.trimIndent(),
    )!!
    val f = d.sections.single() as Dashboard.Form
    assertEquals("Add release", f.submit)
    assertEquals(listOf("title", "kind", "f2"), f.fields.map { it.key })
    assertEquals(listOf("text", "select", "date"), f.fields.map { it.type })
    assertEquals(true, f.fields[0].required)
  }

  @Test
  fun aFormSendsOnlyWhatTheUserSaw() {
    val form = Dashboard.Form(
      "Track a release",
      "Add release",
      listOf(
        Dashboard.Field("title", "Title", "text", emptyList(), true, null),
        Dashboard.Field("notes", "Notes", "longtext", emptyList(), false, null),
        Dashboard.Field("kind", "Kind", "select", listOf("Film"), false, null),
      ),
    )
    val message = Dashboard.formMessage(form, "Releases", "releases", mapOf("title" to " Mickey 17 ", "notes" to "line one\nline two", "hidden" to "ignore this"))
    assertEquals(
      """
      Form "Track a release" on the dashboard "Releases":
      - Title: Mickey 17
      - Notes: line one
        line two
      Please do what this asks, then update the dashboard (artifact id "releases") so it's current.
      """.trimIndent(),
      message,
    )
  }
}
