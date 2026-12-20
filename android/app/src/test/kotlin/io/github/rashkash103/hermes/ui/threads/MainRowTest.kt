package io.github.rashkash103.hermes.ui.threads

import io.github.rashkash103.hermes.data.ThreadSummary
import org.junit.Assert.assertEquals
import org.junit.Test

class MainRowTest {
  private fun t(id: String, at: Double?) = ThreadSummary(id, id, "", "", at, false, null)

  @Test
  fun mainGoesWhereItsLastActivityPutsIt() {
    val list = listOf(t("a", 30.0), t("b", 20.0), t("c", 10.0))
    assertEquals(listOf("a", "main", "b", "c"), withMain(list, t("main", 25.0)).map { it.id })
    assertEquals(listOf("main", "a", "b", "c"), withMain(list, t("main", 40.0)).map { it.id })
    assertEquals(listOf("a", "b", "c", "main"), withMain(list, t("main", 5.0)).map { it.id })
    // Never active as far as we know: on top, as the card was. Never twice.
    assertEquals(listOf("main", "a", "b", "c"), withMain(list, t("main", null)).map { it.id })
    assertEquals(listOf("a", "main", "c"), withMain(listOf(t("a", 30.0), t("main", 1.0), t("c", 10.0)), t("main", 25.0)).map { it.id })
  }
}
