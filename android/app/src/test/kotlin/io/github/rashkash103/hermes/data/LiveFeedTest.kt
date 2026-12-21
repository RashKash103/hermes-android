package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.GatewayJson
import io.github.rashkash103.hermes.ui.artifacts.Artifact
import io.github.rashkash103.hermes.ui.artifacts.ArtifactKind
import io.github.rashkash103.hermes.ui.artifacts.LiveFeed
import io.github.rashkash103.hermes.ui.artifacts.age
import java.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class LiveFeedTest {
  private val gw = ThreadRepositoryTest.FakeGateway()
  private var now = 0L
  private val given = Artifact(ArtifactKind.Dashboard, "old", "Air", 1, "air")
  private val feed = LiveFeed("air", given, LiveArtifacts(gw), clock = { now })

  private val refreshes get() = gw.calls.filter { it.first == LiveArtifacts.REFRESH_METHOD }.map { it.second }

  private fun record(content: String, version: Int = 1) =
    """{"id": "air", "title": "Air", "kind": "dashboard", "content": "$content", "version": $version, "refreshed_at": 5.0,
      "refresh": {"every": 300, "inputs": [
        {"key": "city", "label": "City", "type": "select", "options": ["Oslo", "Lisbon"], "default": "Oslo"},
        {"key": "since", "label": "Since", "type": "date"}, {"key": "x", "type": "script"}]}}"""

  private fun json(text: String) = GatewayJson.parseToJsonElement(text)

  private fun answer(kept: String = record("kept")) {
    gw.handlers[LiveArtifacts.METHOD] = { json(kept) }
    gw.handlers[LiveArtifacts.REFRESH_METHOD] = { p ->
      val city = ((p["inputs"] as? JsonObject)?.get("city") as? JsonPrimitive)?.contentOrNull
      json("""{"artifact": ${record(city?.let { "for $it" } ?: "fresh", 2)}}""")
    }
  }

  @Test
  fun openingItRunsItsScriptAndThenOnlyWhenDue() = runBlocking {
    answer()
    feed.tick()
    assertEquals("fresh", feed.shown.source)
    // It asks by id alone, with nothing about a script.
    assertEquals(setOf("id"), refreshes.single().keys)
    now = 299_000
    feed.tick()
    assertEquals(1, refreshes.size)
    now = 300_000
    feed.tick()
    assertEquals(2, refreshes.size)
    assertFalse(feed.busy)
  }

  @Test
  fun anOrdinaryArtifactIsOnlyRead() = runBlocking {
    gw.handlers[LiveArtifacts.METHOD] = { json("""{"id": "air", "title": "Air", "kind": "dashboard", "content": "newer", "version": 2}""") }
    feed.tick()
    feed.run(null)
    assertEquals("newer", feed.shown.source)
    assertEquals(0, refreshes.size)
  }

  @Test
  fun aFilterChangesWhatIsShownNotWhatIsKept() = runBlocking {
    answer()
    feed.tick()
    feed.run(mapOf("city" to "Lisbon"))
    assertEquals("for Lisbon", feed.shown.source)
    assertEquals("fresh", feed.kept.source)
    assertEquals(mapOf("city" to "Lisbon", "since" to ""), feed.filters)
    // Reading the kept copy leaves the filtered view alone, and it's rerun with its filters when due.
    feed.tick()
    assertEquals("for Lisbon", feed.shown.source)
    now = 300_000
    feed.tick()
    assertEquals("for Lisbon", feed.shown.source)
    // Back to the defaults, however they're put.
    feed.run(mapOf("city" to "Oslo"))
    assertEquals("fresh", feed.shown.source)
    assertNull(feed.filters)
    assertFalse("inputs" in refreshes.last())
  }

  @Test
  fun aFailureKeepsWhatWasThereAndSaysWhy() = runBlocking {
    answer()
    feed.tick()
    feed.run(mapOf("city" to "Lisbon"))
    gw.handlers[LiveArtifacts.REFRESH_METHOD] = { json("""{"problem": "Its script failed (1)"}""") }
    feed.run(emptyMap())
    // Still the filter that what's on screen was drawn for.
    assertEquals("for Lisbon", feed.shown.source)
    assertEquals("Lisbon", feed.filters!!["city"])
    assertEquals("Its script failed (1)", feed.problem)
    gw.handlers[LiveArtifacts.REFRESH_METHOD] = { throw IllegalStateException("closed") }
    feed.run(null)
    assertEquals("Couldn't reach Hermes", feed.problem)
    answer()
    feed.run(null)
    assertNull(feed.problem)
  }

  @Test
  fun anUnknownFilterTypeIsLeftOut() {
    val spec = LiveSpec.parse(json(record("x")) as JsonObject)!!
    assertEquals(listOf("city", "since"), spec.filters.map { it.field.key })
    assertNull(LiveSpec.parse(json("""{"id": "a"}""") as JsonObject))
  }

  @Test
  fun ages() {
    val t = Instant.parse("2026-12-21T12:00:00Z")
    fun at(ago: Long) = age(t.epochSecond.toDouble() - ago, t)
    assertEquals(listOf("Updated just now", "Updated 5m ago", "Updated 3h ago", null), listOf(at(20), at(300), at(3 * 3600), age(null, t)))
  }
}
