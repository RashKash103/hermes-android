package io.github.rashkash103.hermes.ui.artifacts

import java.time.LocalDate
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseDashboardTest {
  private val today = LocalDate.of(2027, 1, 10)

  private fun gallery(items: String, extra: String = "") = Dashboard.parse(
    """{"sections":[{"type":"gallery"$extra,"items":[$items]}]}""",
  )!!.sections.single() as Dashboard.Gallery

  @Test
  fun tilesComeInReleaseOrderWithTbaLast() {
    val g = gallery(
      """
      {"title":"Unknown","badge":"TBA (PC not announced)"},
      {"title":"Year","badge":"2027"},
      {"title":"Next year","badge":"2028"},
      {"title":"Summer","badge":"Summer 2027"},
      {"title":"Q2","badge":"Q2 2027"},
      {"title":"Soon","date":"2027-01-14"},
      {"title":"April","date":"2027-04-02"},
      {"title":"Late","badge":"Late 2027"},
      {"title":"Also unknown","badge":"TBA"},
      {"title":"March","badge":"March 2027"}
      """,
    )
    assertEquals(
      listOf("Soon", "March", "April", "Q2", "Summer", "Late", "Year", "Next year", "Unknown", "Also unknown"),
      g.items.map { it.title },
    )
  }

  @Test
  fun aGivenOrderOrUndatedGalleryStaysAsWritten() {
    assertEquals(listOf("B", "A"), gallery("""{"title":"B","badge":"2028"},{"title":"A","date":"2027-01-01"}""", ""","order":"given"""").items.map { it.title })
    assertEquals(listOf("Rome", "Oslo"), gallery("""{"title":"Rome","badge":"Italy"},{"title":"Oslo"}""").items.map { it.title })
  }

  @Test
  fun tilesAndDaysCarryDetailsAndHttpsLinksOnly() {
    val d = Dashboard.parse(
      """{"sections":[
        {"type":"gallery","items":[{"title":"Fallout","url":"https://example.com/f","details":"**Season 3**",
          "links":[{"label":"Request","url":"https://requests.example.net/tv/1"},{"label":"Bad","url":"http://x.test"},{"url":"https://www.tmdb.org/tv/2"}]}]},
        {"type":"calendar","events":[{"date":"2027-01-14","title":"Fallout","subtitle":"Prime Video","url":"javascript:alert(1)"}]}
      ]}""",
    )!!
    val more = (d.sections[0] as Dashboard.Gallery).items.single().more
    assertEquals("https://example.com/f", more.url)
    assertEquals("**Season 3**", more.details)
    assertEquals(listOf("Request" to "https://requests.example.net/tv/1", "tmdb.org" to "https://www.tmdb.org/tv/2"), more.links.map { it.label to it.url })
    val day = (d.sections[1] as Dashboard.Calendar).events.single()
    assertEquals("Prime Video", day.subtitle)
    assertTrue(day.more.isEmpty)
  }

  @Test
  fun pinnedCardListsThePreviewOrTheNextDatedThings() {
    val given = Dashboard.parse("""{"preview":["One",{"title":"Two","meta":"Fri"}],"sections":[{"type":"text","markdown":"x"}]}""")!!
    assertEquals(listOf("One" to null, "Two" to "Fri"), PinPreview.lines(given, today).map { it.title to it.meta })

    val auto = Dashboard.parse(
      """{"sections":[
        {"type":"gallery","items":[{"title":"Gone","date":"2027-01-01"},{"title":"Later","date":"2027-06-01"},{"title":"Fuzzy","badge":"2027"}]},
        {"type":"calendar","events":[{"date":"2027-01-14","title":"Soon"},{"date":"2027-02-02","title":"Feb"},{"date":"2027-06-01","title":"later"}]}
      ]}""",
    )!!
    assertEquals(
      listOf("Soon" to "In 4 days", "Feb" to "Feb 2", "Later" to "Jun 1"),
      PinPreview.lines(auto, today, Locale.ENGLISH).map { it.title to it.meta },
    )
    assertTrue(PinPreview.lines(Dashboard.parse("""{"sections":[{"type":"text","markdown":"x"}]}""")!!, today).isEmpty())
  }

  @Test
  fun badgeWords() {
    assertNull(ReleaseOrder.fromWords("Coming soon"))
    assertNull(ReleaseOrder.fromWords("TBD 2027"))
    assertTrue(ReleaseOrder.fromWords("Early 2027")!! < ReleaseOrder.fromWords("Mid 2027")!!)
    assertTrue(ReleaseOrder.fromWords("H2 2027")!! < ReleaseOrder.fromWords("2027")!!)
  }
}
