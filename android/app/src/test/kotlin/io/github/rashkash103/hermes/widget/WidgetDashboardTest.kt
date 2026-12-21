package io.github.rashkash103.hermes.widget

import io.github.rashkash103.hermes.core.bridge.StateWrite
import io.github.rashkash103.hermes.core.bridge.UserState
import io.github.rashkash103.hermes.data.PinCache
import io.github.rashkash103.hermes.data.PinRepository
import io.github.rashkash103.hermes.data.StateRemote
import io.github.rashkash103.hermes.data.ThreadRepositoryTest
import io.github.rashkash103.hermes.ui.artifacts.Artifact
import io.github.rashkash103.hermes.ui.artifacts.ArtifactKind
import java.time.LocalDate
import java.util.Locale
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetDashboardTest {
  // As hermes-config's release tracker draws it.
  private val releases = """
    {"title": "Releases", "sections": [
      {"type": "gallery", "title": "Just out", "items": [{"title": "Old"}]},
      {"type": "gallery", "title": "Coming up", "items": [
        {"title": "Severance", "subtitle": "TV · Season 3", "date": "2026-12-20", "image": "https://img.example/s.jpg"},
        {"title": "Silksong DLC", "subtitle": "Game · PC", "badge": "2027"}]},
      {"type": "form", "title": "Track a release", "fields": [{"label": "Title"}]}
    ]}
  """.trimIndent()

  @Test
  fun takesTheGalleryThatCountsDown() {
    val s = WidgetDashboard.of("releases", "Releases", releases, 42)
    assertTrue(s.paired && s.found)
    assertEquals(listOf("Severance", "Silksong DLC"), s.tiles.map { it.title })
    assertEquals(WidgetTile("Severance", "TV · Season 3", "2026-12-20", null, "https://img.example/s.jpg"), s.tiles[0])
  }

  @Test
  fun takesFiguresAndAList() {
    val s = WidgetDashboard.of(
      "ci",
      "CI",
      """
      {"title": "Pipeline pulse", "sections": [
        {"type": "stats", "items": [{"label": "Success", "value": "92%", "delta": "+3"}, {"label": "Runs", "value": "48"}]},
        {"type": "chart", "chart": "bar", "x": ["a"], "series": [{"name": "s", "values": [1]}]},
        {"type": "timeline", "items": [{"time": "9:40", "title": "Deploy", "text": "main → prod"}]}
      ]}
      """.trimIndent(),
      0,
    )
    assertEquals("Pipeline pulse", s.title)
    assertEquals(listOf(WidgetStat("Success", "92%", "+3"), WidgetStat("Runs", "48")), s.stats)
    assertEquals(listOf(WidgetRow("Deploy", "main → prod", "9:40")), s.rows)
    assertTrue(s.tiles.isEmpty())
  }

  @Test
  fun notThereYet() {
    val s = WidgetDashboard.of("gone", "Gone", null, 1)
    assertTrue(s.paired)
    assertFalse(s.found)
    assertEquals("Gone", s.title)
  }

  @Test
  fun saysWhenItWasDrawnAndWhyItIsNotNewer() {
    fun stored(refreshed: Double?, problem: String? = null) =
      io.github.rashkash103.hermes.core.bridge.StoredArtifact("releases", "Releases", "dashboard", releases, 1, 100.0, refreshed, problem)
    // A live dashboard's script may run and draw the same thing: that run is what counts.
    assertEquals(200_000L, WidgetDashboard.of("releases", stored(200.0), "", 0).drawnAt)
    assertEquals(100_000L, WidgetDashboard.of("releases", stored(null), "", 0).drawnAt)
    val failed = WidgetDashboard.of("releases", stored(200.0, "no key"), "", 0)
    assertTrue(failed.found && !failed.busy)
    assertEquals("no key", failed.problem)
    val gone = WidgetDashboard.of("releases", null, "Old name", 0)
    assertFalse(gone.found)
    assertEquals("Old name", gone.title)

    val zone = java.time.ZoneOffset.UTC
    val at = java.time.Instant.parse("2026-12-21T10:42:00Z")
    fun label(now: String) = drawnLabel(at.toEpochMilli(), java.time.Instant.parse(now), zone, Locale.UK)
    assertEquals("Updated 10:42", label("2026-12-21T23:00:00Z"))
    assertEquals("Updated Dec 21, 10:42", label("2026-12-22T00:10:00Z"))
    assertEquals(null, drawnLabel(null, at, zone, Locale.UK))
  }

  @Test
  fun labelsCountDownFromTheDayItDraws() {
    val today = LocalDate.of(2026, 12, 20)
    val t = WidgetDashboard.of("releases", "Releases", releases, 0).tiles
    assertEquals("Today", tileLabel(t[0], today, Locale.US))
    assertEquals("Just out", tileLabel(t[0], today.plusDays(3), Locale.US))
    assertEquals("2027", tileLabel(t[1], today, Locale.US))
  }

  @Test
  fun thePickerOffersPinnedDashboardsTheBridgeCanServe() = runBlocking {
    val cache = object : PinCache {
      val files = HashMap<String, String>()
      override suspend fun clear() = files.clear()
      override suspend fun read(name: String) = files[name]
      override suspend fun write(name: String, text: String) { files[name] = text }
      override suspend fun delete(name: String) { files.remove(name) }
    }
    val remote = object : StateRemote {
      var state = JsonObject(emptyMap())
      var revision = 0L
      override suspend fun get() = UserState(revision, state)
      override suspend fun put(revision: Long, state: JsonObject): StateWrite {
        this.revision++
        this.state = state
        return StateWrite.Saved(this.revision)
      }
    }
    val pins = PinRepository({ remote }, ThreadRepositoryTest.FakeGateway(), cache)
    pins.pin("t1", Artifact(ArtifactKind.Dashboard, releases, "Releases", 1, "releases"))
    pins.pin("t1", Artifact(ArtifactKind.Dashboard, releases, "From a reply", 1, null))
    pins.pin("t2", Artifact(ArtifactKind.Markdown, "# notes", "Notes", 1, "notes"))
    // A fresh process: from the cache alone.
    val fresh = PinRepository({ null }, ThreadRepositoryTest.FakeGateway(), cache)
    assertEquals(listOf("releases"), DashboardWidgetConfigure.choicesOf(fresh).map { it.artifactId })
  }
}
