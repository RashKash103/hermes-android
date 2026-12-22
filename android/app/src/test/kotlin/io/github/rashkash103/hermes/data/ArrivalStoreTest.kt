package io.github.rashkash103.hermes.data

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ArrivalStoreTest {
  @get:Rule val tmp = TemporaryFolder()

  @Test
  fun firesOnceAnHourAndNotWhenOff() = runTest {
    val synced = mutableListOf<Int>()
    val store = ArrivalStore(tmp.newFile("arrivals.json").also { it.delete() }) { synced += it.size }
    val a = store.add(" Home ", 1.0, 2.0, 250, " I'm home ")
    assertEquals("Home" to "I'm home", a.name to a.prompt)
    assertNotNull(store.take(a.id, 1_000))
    assertNull("again within the hour", store.take(a.id, 1_000 + Arrival.COOLDOWN_MS - 1))
    assertNotNull(store.take(a.id, 1_000 + Arrival.COOLDOWN_MS))
    store.setEnabled(a.id, false)
    assertNull(store.take(a.id, 10 * Arrival.COOLDOWN_MS))
    // Firing doesn't set the alerts again; adding and switching off do.
    assertEquals(listOf(1, 1), synced)
  }

  @Test
  fun keptAcrossRestarts() = runTest {
    val file = tmp.newFile("arrivals.json").also { it.delete() }
    val a = ArrivalStore(file).add("Gym", 1.0, 2.0, 100, "Log a workout")
    assertEquals(listOf(a), ArrivalStore(file).items.value)
    ArrivalStore(file).remove(a.id)
    assertEquals(emptyList<Arrival>(), ArrivalStore(file).items.value)
  }
}
