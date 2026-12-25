package io.github.rashkash103.hermes.data

import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ForegroundReporterTest {
  @Test
  fun aFormCoversTheThreadBeneathAndPutsItBack() = runTest {
    val scope = kotlinx.coroutines.CoroutineScope(coroutineContext + kotlinx.coroutines.Job())
    val r = ForegroundReporter({}, scope)
    r.show("thread")
    val done = r.cover("form")
    assertEquals(true, r.isShown("form"))
    done()
    assertEquals(true, r.isShown("thread"))
    // Something shown since stays.
    val again = r.cover("form")
    r.show("other")
    again()
    assertEquals(true, r.isShown("other"))
    scope.cancel()
  }

  @Test
  fun repeatsWhileShownAndClearsOnLeaving() = runTest {
    val sent = mutableListOf<String?>()
    val scope = kotlinx.coroutines.CoroutineScope(coroutineContext + kotlinx.coroutines.Job())
    val r = ForegroundReporter({ sent += it }, scope, every = 60.seconds)
    runCurrent()
    assertEquals(emptyList<String?>(), sent)

    r.show("s1")
    runCurrent()
    advanceTimeBy(61.seconds)
    assertEquals(listOf<String?>("s1", "s1"), sent)

    // Another thread took over: leaving the old one changes nothing.
    r.show("s2")
    r.hide("s1")
    runCurrent()
    assertEquals(listOf<String?>("s1", "s1", "s2"), sent)

    r.hide("s2")
    runCurrent()
    advanceTimeBy(120.seconds)
    assertEquals(listOf<String?>("s1", "s1", "s2", null), sent)
    scope.cancel()
  }
}
