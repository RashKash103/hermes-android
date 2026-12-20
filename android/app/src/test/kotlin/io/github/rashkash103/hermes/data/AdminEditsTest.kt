package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.bridge.BridgeCredentials
import io.github.rashkash103.hermes.core.bridge.BridgeException
import io.github.rashkash103.hermes.core.signing.Unlock
import java.io.IOException
import java.security.KeyPairGenerator
import java.security.Signature
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AdminEditsTest {
  private val creds = BridgeCredentials("https://bridge", "dev_1")
  private val keys = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()

  private class Remote : AdminRemote {
    val sent = mutableListOf<String>()
    var fail: Exception? = null
    var signatures = 0

    private fun record(what: String, sign: (ByteArray) -> ByteArray) {
      fail?.let { throw it }
      sign(what.toByteArray())
      signatures++
      sent += what
    }

    override suspend fun saveSoul(creds: BridgeCredentials, text: String, base: String, sign: (ByteArray) -> ByteArray) = record("soul $base: $text", sign)
    override suspend fun changeMemory(creds: BridgeCredentials, id: String, content: String?, sign: (ByteArray) -> ByteArray) =
      record(if (content == null) "forget $id" else "edit $id: $content", sign)
    override suspend fun pauseCurator(creds: BridgeCredentials, paused: Boolean, sign: (ByteArray) -> ByteArray) = record("curator paused=$paused", sign)
  }

  private val prompts = mutableListOf<Pair<String, String>>()

  private fun edits(remote: Remote, unlock: Unlock? = null, paired: Boolean = true) = AdminEdits(
    remote = remote,
    credentials = { creds.takeIf { paired } },
    newSignature = { Signature.getInstance("SHA256withECDSA").apply { initSign(keys.private) } },
    unlock = { title, subtitle, sig ->
      prompts += title to subtitle
      unlock ?: Unlock.Unlocked(sig)
    },
  )

  @Test
  fun eachEditAsksForBiometricsAndSignsOnce() = runTest {
    val remote = Remote()
    val e = edits(remote)
    assertEquals(EditOutcome.Done, e.saveSoul("Be brief.", "abc"))
    assertEquals(EditOutcome.Done, e.editMemory("memory:memory:0:ff", "Flies out of OPO"))
    assertEquals(EditOutcome.Done, e.forgetMemory("memory:profile:1:ee", "Likes trains"))
    assertEquals(EditOutcome.Done, e.pauseCurator(true))
    assertEquals(
      listOf("soul abc: Be brief.", "edit memory:memory:0:ff: Flies out of OPO", "forget memory:profile:1:ee", "curator paused=true"),
      remote.sent,
    )
    assertEquals(4, remote.signatures)
    // The prompt says what changes: the memory's own text, not its id.
    assertEquals("Make Hermes forget this?" to "Likes trains", prompts[2])
  }

  @Test
  fun backingOutSendsNothing() = runTest {
    val remote = Remote()
    assertEquals(EditOutcome.Cancelled, edits(remote, unlock = Unlock.Cancelled).saveSoul("x", "abc"))
    assertTrue(remote.sent.isEmpty())
  }

  @Test
  fun aSoulChangedElsewhereIsStaleAndOtherRefusalsSayWhy() = runTest {
    val remote = Remote().apply { fail = BridgeException(409, "stale", "The soul changed since you opened it.") }
    assertEquals(EditOutcome.Stale("The soul changed since you opened it."), edits(remote).saveSoul("x", "abc"))
    remote.fail = BridgeException(409, "not_applied", "Replacement would put memory at 1,400/1,375 chars.")
    assertEquals(EditOutcome.Failed("Replacement would put memory at 1,400/1,375 chars."), edits(remote).editMemory("memory:memory:0:ff", "long"))
    remote.fail = BridgeException(403, "approval_key_required", "sign it with the approval key")
    assertEquals(EditOutcome.Failed("sign it with the approval key"), edits(remote).pauseCurator(false))
    remote.fail = IOException("offline")
    assertEquals(EditOutcome.Failed("Couldn't reach the bridge. Nothing changed."), edits(remote).pauseCurator(false))
  }

  @Test
  fun anUnpairedPhoneDoesntAsk() = runTest {
    assertEquals(EditOutcome.Failed("This phone isn't paired"), edits(Remote(), paired = false).saveSoul("x", "abc"))
    assertTrue(prompts.isEmpty())
  }
}
