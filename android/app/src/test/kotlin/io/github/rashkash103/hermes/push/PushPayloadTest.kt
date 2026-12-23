package io.github.rashkash103.hermes.push

import io.github.rashkash103.hermes.Contract
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PushPayloadTest {
  private fun fixture(name: String) = Contract.file("examples/push/$name").readBytes()

  @Test
  fun everyValidFixtureParses() {
    val valid = Contract.file("examples/push/valid").listFiles { f -> f.name.endsWith(".json") }.orEmpty()
    check(valid.isNotEmpty())
    valid.forEach { assertNotNull(it.name, PushPayload.fromJson(it.readBytes())) }
  }

  @Test
  fun aStatusSaysUpOrDown() {
    assertEquals(false, PushPayload.fromJson(fixture("valid/status-down.json"))?.up)
    assertEquals(true, PushPayload.fromJson(fixture("valid/status-up.json"))?.up)
    assertNull(PushPayload.fromJson(fixture("invalid/status-missing-state.json")))
    assertNull(PushPayload.fromJson(fixture("invalid/status-unknown-state.json")))
    // FCM carries the same fields as strings.
    assertEquals(PushPayload.Kind.Status, PushPayload.fromMap(mapOf("v" to "1", "kind" to "status", "id" to "s-1", "state" to "up"))?.kind)
    assertNull(PushPayload.fromMap(mapOf("v" to "1", "kind" to "status", "id" to "s-1")))
  }
}
