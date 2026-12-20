package io.github.rashkash103.hermes.ui

import androidx.navigation3.runtime.NavKey
import org.junit.Assert.assertEquals
import org.junit.Test

class TabsTest {
  private val stacks: Map<Tab, List<NavKey>> = mapOf(
    Tab.Threads to listOf(ThreadsKey, ThreadKey("t1"), MemoryKey),
    Tab.Routines to listOf(JobsKey, RoutineKey("a1", "Morning brief", "daily")),
    Tab.Library to listOf(LibraryKey),
    Tab.Settings to listOf(SettingsKey, MemoryKey),
  )

  @Test
  fun threadsShowsItsOwnStack() {
    assertEquals(stacks[Tab.Threads], shownStack(Tab.Threads, stacks))
  }

  @Test
  fun anotherTabSitsOnTopOfThreadsSoBackEndsThere() {
    assertEquals(
      listOf(ThreadsKey, ThreadKey("t1"), MemoryKey, JobsKey, RoutineKey("a1", "Morning brief", "daily")),
      shownStack(Tab.Routines, stacks),
    )
  }

  @Test
  fun aScreenOpenInBothShowsOnceOnTheTab() {
    // NavDisplay needs each key once: Memory moves up to Settings.
    assertEquals(listOf(ThreadsKey, ThreadKey("t1"), SettingsKey, MemoryKey), shownStack(Tab.Settings, stacks))
  }
}
