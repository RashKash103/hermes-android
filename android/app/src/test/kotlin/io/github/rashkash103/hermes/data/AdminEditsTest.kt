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
    var result = InstallResult("applied", "Hermes has weather now.")
    var info: InstallerInfo? = InstallerInfo()
    override suspend fun install(creds: BridgeCredentials, request: InstallRequest, sign: (ByteArray) -> ByteArray): InstallResult {
      record(request.toJson().toString(), sign)
      return result
    }
    override suspend fun installer(creds: BridgeCredentials) = info ?: throw BridgeException(404, "not_found", "")
    override suspend fun audit(creds: BridgeCredentials) = listOf(AuditEntry("2026-12-20T10:00:00Z", "phone", true, "hermes.install.mcp.add", "proposed: Opened PR #3"))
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

  @Test
  fun installsSayWhatTheyDoAndPassOnAProposal() = runTest {
    val remote = Remote()
    val e = edits(remote)
    val add = InstallRequest.addMcp("weather", "https://weather.example/mcp")!!
    assertEquals(EditOutcome.Installed("Hermes has weather now.", null, false), e.install(add, proposes = false))
    assertEquals("""{"kind":"mcp","action":"add","name":"weather","url":"https://weather.example/mcp"}""", remote.sent.single())
    assertEquals("Give Hermes the MCP server weather?" to "https://weather.example/mcp. Hermes can use its tools in every thread.", prompts.last())

    remote.result = InstallResult("proposed", "Opened a pull request.", "https://git.example/config/pull/7")
    val plugin = InstallRequest.addPlugin("someone/recipes", "v1.2.0")!!
    assertEquals(EditOutcome.Installed("Opened a pull request.", "https://git.example/config/pull/7", true), e.install(plugin, proposes = true))
    assertEquals("Install the plugin recipes?" to "From someone/recipes at v1.2.0. A plugin runs its code inside Hermes. This proposes it for review.", prompts.last())
    // Only an https link is offered to open.
    remote.result = InstallResult("proposed", "Proposed.", "javascript:alert(1)")
    assertEquals(EditOutcome.Installed("Proposed.", null, true), e.install(plugin, proposes = true))
    // A refusal says why.
    remote.fail = BridgeException(409, "not_applied", "server 'weather' already exists")
    assertEquals(EditOutcome.Failed("server 'weather' already exists"), e.install(add, proposes = false))
  }

  @Test
  fun anOldBridgeHasNoInstaller() = runTest {
    assertEquals("", edits(Remote().apply { info = null }).installer().installer)
    assertEquals(true, edits(Remote().apply { info = InstallerInfo("plugin:config-repo", true) }).installer().proposes)
  }

  @Test
  fun whatTheUserTypedBecomesARequest() {
    assertEquals(InstallRequest(InstallRequest.Kind.MCP, InstallRequest.Action.ADD, "files", command = "npx", args = listOf("-y", "server-fs", "/notes")),
      InstallRequest.addMcp(" files ", "npx  -y server-fs /notes"))
    assertEquals(null, InstallRequest.addMcp("../x", "https://a.example"))
    assertEquals(null, InstallRequest.addMcp("x", "https://a.example/ b"))
    assertEquals(null, InstallRequest.addMcp("x", "  "))
    assertEquals("recipes", InstallRequest.addPlugin("https://github.com/someone/recipes.git")!!.name)
    assertEquals(null, InstallRequest.addPlugin("-c/x"))
    assertEquals(null, InstallRequest.addPlugin("someone/recipes", "-x"))
    assertEquals(null, InstallRequest.addPlugin("recipes"))
  }

  @Test
  fun aKeyGoesInTheRequestButNeverInThePrompt() = runTest {
    val remote = Remote()
    val add = InstallRequest.addMcp("gh", "npx -y gh-mcp@1.0.0", key = " ghp_secret ", keyEnv = "GITHUB_TOKEN")!!
    edits(remote).install(add, proposes = true)
    assertEquals(
      """{"kind":"mcp","action":"add","name":"gh","command":"npx","args":["-y","gh-mcp@1.0.0"],"key":"ghp_secret","key_env":"GITHUB_TOKEN"}""",
      remote.sent.single(),
    )
    assertEquals(false, prompts.last().second.contains("ghp_secret"))
    assertEquals(true, prompts.last().second.contains("with its key"))
    assertEquals(false, add.toString().contains("ghp_secret"))
    // A variable name only with a key, for a command, and in capitals.
    assertEquals(null, InstallRequest.addMcp("gh", "npx gh-mcp@1", keyEnv = "GITHUB_TOKEN"))
    assertEquals(null, InstallRequest.addMcp("gh", "npx gh-mcp@1", key = "k", keyEnv = "token"))
    assertEquals(null, InstallRequest.addMcp("w", "https://a.example", key = "a\nb"))
    assertEquals(null, InstallRequest.addMcp("w", "https://a.example", key = "k").let { it?.keyEnv })
  }

  @Test
  fun activitySaysWhatHappened() = runTest {
    val e = edits(Remote()).activity().single()
    assertEquals("Added an MCP server", e.title)
    assertEquals("Answered an approval: once", AuditEntry("t", "p", action = "approval.once").title)
    assertEquals("Turned off a plugin", AuditEntry("t", "p", action = "hermes.install.plugin.disable").title)
  }
}
