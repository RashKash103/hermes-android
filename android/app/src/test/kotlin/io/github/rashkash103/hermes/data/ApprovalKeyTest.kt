package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.bridge.BridgeCredentials
import io.github.rashkash103.hermes.core.signing.Unlock
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ApprovalKeyTest {
  private val creds = BridgeCredentials("https://bridge.example", "dev_1")
  private val keys = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()

  private fun key(unlock: Unlock? = null) = ApprovalKey(
    credentials = { creds },
    newSignature = { Signature.getInstance("SHA256withECDSA").apply { initSign(keys.private) } },
    unlock = { _, _, sig -> unlock ?: Unlock.Unlocked(sig) },
  )

  @Test
  fun theRequestRunsOnlyAfterBiometricsAndIsSignedOnce() = runTest {
    var signatures = 0
    val done = key().use("Invite a phone?", "") { c, sign ->
      assertEquals(creds, c)
      assertTrue(sign("request".toByteArray()).isNotEmpty())
      signatures++
      "invite"
    }
    assertEquals(Signed.Done("invite"), done)
    assertEquals(1, signatures)
  }

  @Test
  fun cancellingSendsNothing() = runTest {
    var ran = false
    assertEquals(Signed.Cancelled, key(Unlock.Cancelled).use("Remove it?", "") { _, _ -> ran = true })
    assertEquals(false, ran)
  }
}
