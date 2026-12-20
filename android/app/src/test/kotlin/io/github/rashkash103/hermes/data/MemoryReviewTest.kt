package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.bridge.BridgeCredentials
import io.github.rashkash103.hermes.core.bridge.BridgeException
import io.github.rashkash103.hermes.core.bridge.MemoryOp
import io.github.rashkash103.hermes.core.bridge.MemoryWrite
import io.github.rashkash103.hermes.core.signing.Unlock
import java.security.KeyPairGenerator
import java.security.Signature
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryReviewTest {
  private val creds = BridgeCredentials("https://bridge", "dev_1")
  private val add = MemoryWrite("a1b2c3d4", target = "user", ops = listOf(MemoryOp("add", content = "Flies out of LIS")))
  private val forget = MemoryWrite("b2c3d4e5", ops = listOf(MemoryOp("remove", oldText = "LIS", entry = "Flies out of LIS"), MemoryOp("add", content = "Flies out of OPO")))

  private class Remote(var writes: MutableList<MemoryWrite>) : MemoryRemote {
    val approved = mutableListOf<String>()
    var fail: BridgeException? = null
    override suspend fun memoryPending(creds: BridgeCredentials) = writes.toList()
    override suspend fun approveMemory(creds: BridgeCredentials, id: String, sign: (ByteArray) -> ByteArray): String {
      fail?.let { throw it }
      sign("body".toByteArray())
      approved += id
      writes.removeAll { it.id == id }
      return "Approved 1 memory write(s).\nRemoved entry (re-add anything you still need):\n  $id: Flies out of LIS"
    }
    override suspend fun rejectMemory(creds: BridgeCredentials, id: String) {
      if (writes.none { it.id == id }) throw BridgeException(404, "not_found", "gone")
      writes.removeAll { it.id == id }
    }
  }

  private val keys = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()

  private fun review(remote: Remote, unlock: Unlock? = null) = MemoryReview(
    remote = remote,
    credentials = { creds },
    newSignature = { Signature.getInstance("SHA256withECDSA").apply { initSign(keys.private) } },
    unlock = { _, _, sig -> unlock ?: Unlock.Unlocked(sig) },
    gateway = null,
    scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined),
  )

  @Test
  fun rememberingNeedsBiometricsAndReportsWhatWasLost() = runTest {
    val remote = Remote(mutableListOf(add, forget))
    val r = review(remote)
    r.refresh()
    assertEquals(2, r.state.value.writes.size)
    val outcome = r.remember(forget)
    assertEquals(MemoryOutcome.Remembered("Removed entry (re-add anything you still need):\n  b2c3d4e5: Flies out of LIS"), outcome)
    assertEquals(listOf("a1b2c3d4"), r.state.value.writes.map { it.id })
  }

  @Test
  fun backingOutOfBiometricsSendsNothing() = runTest {
    val remote = Remote(mutableListOf(add))
    val r = review(remote, unlock = Unlock.Cancelled)
    r.refresh()
    assertEquals(MemoryOutcome.Cancelled, r.remember(add))
    assertTrue(remote.approved.isEmpty())
    assertEquals(1, r.state.value.writes.size)
  }

  @Test
  fun aWriteHermesWontApplyStaysWithItsReason() = runTest {
    val remote = Remote(mutableListOf(add)).apply { fail = BridgeException(409, "not_applied", "Memory at 1400/1375 chars.") }
    val r = review(remote)
    r.refresh()
    assertEquals(MemoryOutcome.Failed("Hermes didn't apply it"), r.remember(add))
    assertEquals(1, r.state.value.writes.size)
    assertTrue(r.state.value.busy.isEmpty())
    assertEquals(MemoryProblem(stale = false, reason = "Memory at 1400/1375 chars."), r.state.value.problems[add.id])
  }

  @Test
  fun aStaleWriteIsMarkedUntilItsGone() = runTest {
    val remote = Remote(mutableListOf(add)).apply { fail = BridgeException(409, "stale", "Entry changed since it was staged") }
    val r = review(remote)
    r.refresh()
    assertEquals(MemoryOutcome.Failed("Out of date: discard it"), r.remember(add))
    assertEquals(true, r.state.value.problems[add.id]?.stale)
    // Discarded elsewhere: the next load drops its problem with it.
    remote.writes.clear()
    r.refresh()
    assertTrue(r.state.value.problems.isEmpty())
  }

  @Test
  fun discardingOneAlreadyGoneDropsIt() = runTest {
    val remote = Remote(mutableListOf(add))
    val r = review(remote)
    r.refresh()
    remote.writes.clear()
    assertEquals(MemoryOutcome.Gone, r.discard(add))
    assertTrue(r.state.value.writes.isEmpty())
  }

  @Test
  fun thePromptShowsWhatWouldBeWritten() {
    assertEquals("Flies out of LIS", MemoryReview.subtitle(add))
    assertEquals("Forget: Flies out of LIS (+1 more)", MemoryReview.subtitle(forget))
  }
}
