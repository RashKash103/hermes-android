package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.bridge.BridgeCredentials
import io.github.rashkash103.hermes.core.bridge.BridgeException
import io.github.rashkash103.hermes.core.rpc.GatewayJson
import io.github.rashkash103.hermes.core.signing.Unlock
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CheckpointsTest {
  private val creds = BridgeCredentials("https://bridge.example", "dev_1")
  private val keys = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
  private val checkpoint = Checkpoint("c05354f5", "2026-12-19T02:23:00Z", "before patch notes/plan.md")
  private val sent = mutableListOf<JsonObject>()
  private var subtitle = ""

  private fun restorer(unlock: Unlock? = null, answer: () -> JsonObject = { GatewayJson.parseToJsonElement("""{"success":true,"history_removed":1}""") as JsonObject }) =
    CheckpointRestorer(
      credentials = { creds },
      newSignature = { Signature.getInstance("SHA256withECDSA").apply { initSign(keys.private) } },
      unlock = { _, sub, sig ->
        subtitle = sub
        unlock ?: Unlock.Unlocked(sig)
      },
      send = { _, _, body, sign ->
        sign("payload".toByteArray())
        sent += body
        answer()
      },
    )

  @Test
  fun restoringNeedsBiometricsAndSaysWhatGoesBack() = runTest {
    assertEquals(RestoreOutcome.Restored(1), restorer().restore("s1", checkpoint))
    assertEquals("c05354f5", (sent.single()["hash"] as kotlinx.serialization.json.JsonPrimitive).content)
    assertTrue(subtitle.startsWith("before patch notes/plan.md"))
    assertTrue("may undo the last turn" in subtitle)
  }

  @Test
  fun cancellingSendsNothing() = runTest {
    assertEquals(RestoreOutcome.Cancelled, restorer(unlock = Unlock.Cancelled).restore("s1", checkpoint))
    assertTrue(sent.isEmpty())
  }

  @Test
  fun aRefusalSaysWhy() = runTest {
    val outcome = restorer(answer = { throw BridgeException(409, "not_restored", "unknown checkpoint") }).restore("s1", checkpoint)
    assertEquals(RestoreOutcome.Failed("unknown checkpoint"), outcome)
  }
}
