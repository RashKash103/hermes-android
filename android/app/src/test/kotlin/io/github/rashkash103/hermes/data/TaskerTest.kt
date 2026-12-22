package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.tasker.TaskerMessageWorker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskerTest {
  @Test
  fun signaturesCoverEverythingButTheFilledInText() {
    val key = ByteArray(32) { it.toByte() }
    val signer = TaskerSigner { key }
    val sig = signer.sign("message", "s1", "Battery at %BATT", "true")
    assertTrue(signer.verify(sig, "message", "s1", "Battery at %BATT", "true"))
    // Another thread, text, or wait isn't what the user set up.
    assertFalse(signer.verify(sig, "message", "s2", "Battery at %BATT", "true"))
    assertFalse(signer.verify(sig, "message", "s1", "/yolo", "true"))
    assertFalse(signer.verify(sig, "message", "s1", "Battery at %BATT", "false"))
    // Parts can't be shifted from one into the next.
    assertFalse(signer.verify(signer.sign("ab", "c"), "a", "bc"))
    assertFalse(TaskerSigner { ByteArray(32) }.verify(sig, "message", "s1", "Battery at %BATT", "true"))
  }

  @Test
  fun taskerVariableNames() {
    assertTrue(TaskerProtocol.validVariable("%hermes_room"))
    assertTrue(TaskerProtocol.validVariable("%hermes_id"))
    assertFalse(TaskerProtocol.validVariable("%Hermes_room"))
    assertFalse(TaskerProtocol.validVariable("%hermes_"))
    assertFalse(TaskerProtocol.validVariable("hermes_room"))
    assertFalse(TaskerProtocol.validVariable("%ab"))
  }

  @Test
  fun aMessageFitsAJobsData() {
    assertEquals("hello", TaskerMessageWorker.clip("hello", 8000))
    val emoji = "🐢".repeat(3000)
    val cut = TaskerMessageWorker.clip(emoji, 8000)
    assertTrue(cut.toByteArray().size <= 8000)
    assertEquals(2000, cut.codePointCount(0, cut.length))
  }

  @Test
  fun inputsAsAPersonReadsThem() {
    val p = io.github.rashkash103.hermes.core.rpc.GatewayJson.parseToJsonElement("""{"task":"Lights","inputs":{"room":"hall","level":"3"}}""") as kotlinx.serialization.json.JsonObject
    assertEquals("room: hall, level: 3", PhoneAbilities.inputsText(p))
  }
}
