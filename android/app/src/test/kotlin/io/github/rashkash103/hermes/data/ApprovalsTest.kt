package io.github.rashkash103.hermes.data

import java.security.InvalidKeyException
import io.github.rashkash103.hermes.core.bridge.BridgeCredentials
import io.github.rashkash103.hermes.core.bridge.BridgeException
import io.github.rashkash103.hermes.core.rpc.string
import io.github.rashkash103.hermes.core.signing.Unlock
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.long
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ApprovalsTest {
  private val creds = BridgeCredentials("https://bridge.example", "dev_1")
  private val approval = TranscriptItem.Approval("p1", "prompt-1", 7, "rm -rf build", "recursive delete", listOf("once", "deny"), open = true)
  private val keys = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()

  private fun locked() = Signature.getInstance("SHA256withECDSA").apply { initSign(keys.private) }

  private class Sent(val promptId: String, val body: JsonObject, val signature: ByteArray)

  private fun approvals(
    unlock: Unlock? = null,
    newSignature: () -> Signature = ::locked,
    fail: Exception? = null,
    sent: MutableList<Sent> = mutableListOf(),
    titles: MutableList<String> = mutableListOf(),
  ) = Approvals(
    credentials = { creds },
    newSignature = newSignature,
    unlock = { title, _, sig ->
      titles += title
      unlock ?: Unlock.Unlocked(sig)
    },
    send = { _, id, body, sign ->
      fail?.let { throw it }
      sent += Sent(id, body, sign("signed bytes".toByteArray()))
    },
  )

  @Test
  fun anAnswerIsSignedWithTheUnlockedKeyAndCarriesTheCommand() = runTest {
    val sent = mutableListOf<Sent>()
    val titles = mutableListOf<String>()
    assertEquals(ApprovalOutcome.Sent, approvals(sent = sent, titles = titles).answer("s1", approval, "once"))
    val s = sent.single()
    assertEquals("prompt-1", s.promptId)
    assertEquals("s1", s.body.string("session_id"))
    assertEquals(7L, s.body["execution_generation"]!!.jsonPrimitive.long)
    assertEquals("once", s.body.string("choice"))
    assertEquals("rm -rf build", s.body.string("command"))
    assertEquals(listOf("Allow this command once?"), titles)
    val verify = Signature.getInstance("SHA256withECDSA").apply { initVerify(keys.public) }
    verify.update("signed bytes".toByteArray())
    assertTrue(verify.verify(s.signature))
  }

  @Test
  fun aJobCardsAllowCarriesTheKeptJobsAndADenyNone() = runTest {
    val card = approval.copy(
      command = "cron_create", description = "Two jobs", approvalKind = "schedule",
      jobs = listOf(TranscriptItem.ApprovalJob(1, "Morning weather", "daily"), TranscriptItem.ApprovalJob(2, "Release check", "Mondays")),
    )
    val sent = mutableListOf<Sent>()
    val titles = mutableListOf<String>()
    approvals(sent = sent, titles = titles).answer("s1", card, "once", listOf(2))
    approvals(sent = sent, titles = titles).answer("s1", card, "deny", listOf(2))
    approvals(sent = sent).answer("s1", approval, "once", listOf(1))
    assertEquals("[2]", sent[0].body["include"].toString())
    assertNull(sent[1].body["include"])
    // A command card never sends a selection.
    assertNull(sent[2].body["include"])
    assertEquals(listOf("Schedule these jobs?", "Don't schedule these jobs?"), titles)
    assertEquals("Release check", Approvals.subtitle(card, listOf(2)))
  }

  @Test
  fun aJobEditsPromptNamesTheJobAndWhatChangesNotTheTexts() {
    val edit = approval.copy(
      approvalKind = "schedule_edit",
      description = "Change \"Digest\": prompt: ${"a ".repeat(200)}-> ${"b ".repeat(200)}; runs: forever -> 5\nWhy: you said \"fewer\"",
    )
    assertEquals("\"Digest\": prompt, runs", Approvals.subtitle(edit, null))
  }

  @Test
  fun backingOutOfTheFingerprintSendsNothing() = runTest {
    val sent = mutableListOf<Sent>()
    assertEquals(ApprovalOutcome.Cancelled, approvals(unlock = Unlock.Cancelled, sent = sent).answer("s1", approval, "once"))
    assertTrue(sent.isEmpty())
    assertEquals(ApprovalOutcome.Failed("Too many attempts"), approvals(unlock = Unlock.Failed("Too many attempts"), sent = sent).answer("s1", approval, "deny"))
    assertTrue(sent.isEmpty())
  }

  @Test
  fun aNewFingerprintInvalidatesTheKey() = runTest {
    val out = approvals(newSignature = { throw InvalidKeyException("invalidated") }).answer("s1", approval, "once")
    assertTrue((out as ApprovalOutcome.Failed).message.contains("pair again"))
  }

  @Test
  fun bridgeAnswersMapToOutcomes() = runTest {
    assertEquals(
      ApprovalOutcome.AlreadySettled,
      approvals(fail = BridgeException(409, "already_resolved", "x")).answer("s1", approval, "once"),
    )
    assertEquals(
      ApprovalOutcome.Failed("Hermes did not take the answer"),
      approvals(fail = BridgeException(409, "stale_generation", "Hermes did not take the answer")).answer("s1", approval, "once"),
    )
    val offline = approvals(fail = java.io.IOException("offline")).answer("s1", approval, "once") as ApprovalOutcome.Failed
    assertTrue(offline.message.contains("Nothing was approved"))
  }

  @Test
  fun aSudoPasswordIsSentOnlyAfterBiometricsAndASkipNeedsNone() = runTest {
    val sudo = TranscriptItem.ValueRequest("r", "srq-1", TranscriptItem.ValueRequest.Kind.Sudo, command = "apt install cowsay")
    val sent = mutableListOf<Pair<String, JsonObject>>()
    val skipped = mutableListOf<String>()
    val titles = mutableListOf<String>()
    fun answers(unlock: Unlock? = null) = ValueAnswers(
      credentials = { creds },
      newSignature = ::locked,
      unlock = { title, _, sig ->
        titles += title
        unlock ?: Unlock.Unlocked(sig)
      },
      send = { _, id, body, sign ->
        sign("x".toByteArray())
        sent += id to body
      },
      skip = { _, id, _ -> skipped += id },
    )
    assertEquals(ApprovalOutcome.Sent, answers().send("s1", sudo, "hunter2"))
    assertEquals("srq-1", sent.single().first)
    assertEquals("hunter2", sent.single().second.string("value"))
    assertEquals(listOf("Send your sudo password?"), titles)

    // Backing out of the prompt sends nothing.
    assertEquals(ApprovalOutcome.Cancelled, answers(Unlock.Cancelled).send("s1", sudo, "hunter2"))
    assertEquals(1, sent.size)
    assertTrue(answers().send("s1", sudo, "") is ApprovalOutcome.Failed)

    titles.clear()
    assertEquals(ApprovalOutcome.Sent, answers().skip("s1", sudo))
    assertEquals(listOf("srq-1"), skipped)
    assertTrue(titles.isEmpty())
  }
}
