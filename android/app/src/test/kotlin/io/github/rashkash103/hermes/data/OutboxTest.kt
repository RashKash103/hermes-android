package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.capture.OutboxWorker
import java.nio.file.Files
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OutboxTest {
  private val dir = Files.createTempDirectory("outbox").toFile()

  @Test
  fun messagesSurviveTheAppClosing() = runTest {
    var scheduled = 0
    val file = dir.resolve("outbox.json")
    val box = Outbox(file) { scheduled++ }
    val a = box.add("s1", "Book the 9:40", now = 1)
    box.add("s2", "and a taxi", now = 2)
    assertEquals(2, scheduled)
    val again = Outbox(file)
    assertEquals(listOf("Book the 9:40", "and a taxi"), again.items.value.map { it.text })
    again.sent(a.id)
    assertEquals(listOf("and a taxi"), Outbox(file).items.value.map { it.text })
  }

  @Test
  fun aRefusedMessageWaitsForTheUser() = runTest {
    var scheduled = 0
    val box = Outbox(dir.resolve("o.json")) { scheduled++ }
    val a = box.add("s1", "hi")
    box.refused(a.id, "no such thread")
    assertTrue(box.waiting().isEmpty())
    assertEquals("no such thread", box.items.value.single().error)
    box.retry(a.id)
    assertEquals(listOf(a.id), box.waiting().map { it.id })
    assertEquals(2, scheduled)
    box.drop(a.id)
    assertTrue(box.items.value.isEmpty())
  }

  @Test
  fun idsAreValidSubmissionIds() = runTest {
    val id = Outbox(null).add("s1", "x").id
    assertTrue(Regex("^[A-Za-z0-9_-]{8,64}$").matches(id))
  }

  @Test
  fun aBrokenFileStartsEmpty() {
    val file = dir.resolve("bad.json").apply { writeText("{not json") }
    assertTrue(Outbox(file).items.value.isEmpty())
  }

  @Test
  fun onlyLastingRefusalsStopRetrying() {
    assertTrue(OutboxWorker.refusal(404))
    assertTrue(OutboxWorker.refusal(409))
    assertTrue(OutboxWorker.refusal(400))
    for (s in listOf(401, 403, 408, 429, 500, 502, 503)) assertFalse("$s", OutboxWorker.refusal(s))
  }

  @Test
  fun theBridgeLimitIsInBytes() {
    assertTrue(Outbox.fits("a".repeat(Outbox.MAX_BYTES)))
    assertFalse(Outbox.fits("é".repeat(Outbox.MAX_BYTES / 2 + 1)))
  }
}
