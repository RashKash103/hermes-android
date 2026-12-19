package io.github.rashkash103.hermes.widget

import io.github.rashkash103.hermes.core.bridge.RecentThread
import io.github.rashkash103.hermes.core.bridge.ThreadSummary
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WidgetSnapshotTest {
  @get:Rule val tmp = TemporaryFolder()

  @Test
  fun mainLeadsAndIsNotRepeatedInRecent() {
    val s = WidgetSnapshot.of(
      prompts = 2,
      memory = 1,
      main = ThreadSummary("m", "Main chat", "Rain from\n3pm.   Two meetings."),
      recent = listOf(
        RecentThread("m", "Main chat"),
        RecentThread("a", "  ", "Pruned  the\tcache", running = true),
        RecentThread("b", "Flights", null),
      ),
      now = 42,
    )
    assertEquals(3, s.needsYou)
    assertEquals(WidgetThread("m", "Main", "Rain from 3pm. Two meetings."), s.main)
    assertEquals(
      listOf(WidgetThread("a", "New thread", "Pruned the cache", running = true), WidgetThread("b", "Flights")),
      s.recent,
    )
    assertTrue(s.paired)
    assertEquals(42, s.updatedAt)
  }

  @Test
  fun atMostFiveRecent() {
    val s = WidgetSnapshot.of(0, 0, null, (1..8).map { RecentThread("t$it", "T$it") }, 0)
    assertEquals(listOf("t1", "t2", "t3", "t4", "t5"), s.recent.map { it.sessionId })
  }

  @Test
  fun theStoreKeepsItAndSurvivesABadFile() {
    val file = File(tmp.root, "widget.json")
    val store = WidgetStore(file)
    assertFalse(store.read().paired)
    val s = WidgetSnapshot.of(1, 0, null, listOf(RecentThread("a", "A", "hi")), 7)
    store.write(s)
    assertEquals(s, store.read())
    file.writeText("{not json")
    assertEquals(WidgetSnapshot(), store.read())
  }

  @Test
  fun needsYouReadsNaturally() {
    assertEquals("1 thing needs you", needsYouText(1))
    assertEquals("3 things need you", needsYouText(3))
  }
}
