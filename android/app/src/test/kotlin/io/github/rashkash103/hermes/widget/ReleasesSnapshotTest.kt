package io.github.rashkash103.hermes.widget

import java.time.LocalDate
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReleasesSnapshotTest {
  @get:Rule val tmp = TemporaryFolder()

  // As the plugin's releases tool draws it.
  private val board = """
    {"title": "Releases", "sections": [
      {"type": "gallery", "title": "Just out", "items": [{"title": "Old", "date": "2026-12-10"}]},
      {"type": "gallery", "title": "Coming up", "items": [
        {"title": "Severance", "subtitle": "Show · S3", "date": "2026-12-20", "image": "https://img.example/s.jpg"},
        {"title": "Silksong DLC", "subtitle": "Game", "badge": "TBA"}]},
      {"type": "form", "title": "Track a release", "fields": [{"label": "Title"}]}
    ]}
  """.trimIndent()

  @Test
  fun takesWhatsComingUp() {
    val s = ReleasesSnapshot.of(board, 42)
    assertTrue(s.paired && s.tracking)
    assertEquals(listOf("Severance", "Silksong DLC"), s.upcoming.map { it.title })
    assertEquals(WidgetRelease("Severance", "Show · S3", "2026-12-20", null, "https://img.example/s.jpg"), s.upcoming[0])
    assertEquals(42L, s.updatedAt)
  }

  @Test
  fun noTrackerYet() {
    val s = ReleasesSnapshot.of(null, 1)
    assertTrue(s.paired)
    assertFalse(s.tracking)
  }

  @Test
  fun labelsCountDownFromTheDayItDraws() {
    val today = LocalDate.of(2026, 12, 20)
    val r = ReleasesSnapshot.of(board, 0).upcoming
    assertEquals("Today", releaseLabel(r[0], today, Locale.US))
    assertEquals("Just out", releaseLabel(r[0], today.plusDays(3), Locale.US))
    assertEquals("TBA", releaseLabel(r[1], today, Locale.US))
  }

  @Test
  fun survivesASaveAndABadFile() {
    val store = ReleasesStore(tmp.newFile("r.json"))
    val s = ReleasesSnapshot.of(board, 7)
    store.write(s)
    assertEquals(s, store.read())
    val bad = tmp.newFile("bad.json").apply { writeText("{") }
    assertEquals(ReleasesSnapshot(), ReleasesStore(bad).read())
  }
}
