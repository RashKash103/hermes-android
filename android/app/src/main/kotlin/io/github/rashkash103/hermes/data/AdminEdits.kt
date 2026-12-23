package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.bridge.BridgeCredentials
import io.github.rashkash103.hermes.core.bridge.BridgeException
import io.github.rashkash103.hermes.core.signing.Unlock
import java.security.InvalidKeyException
import java.security.Signature
import kotlinx.coroutines.CancellationException

/** The bridge's signed admin edits. BridgeApi is one; each [sign] is the approval key, used once. */
interface AdminRemote {
  suspend fun saveSoul(creds: BridgeCredentials, text: String, base: String, sign: (ByteArray) -> ByteArray)

  /** Rewrites a learned memory entry, or forgets it when [content] is null. */
  suspend fun changeMemory(creds: BridgeCredentials, id: String, content: String?, sign: (ByteArray) -> ByteArray)

  suspend fun pauseCurator(creds: BridgeCredentials, paused: Boolean, sign: (ByteArray) -> ByteArray)

  /** Adds, removes or switches an MCP server or plugin through the bridge's installer. */
  suspend fun install(creds: BridgeCredentials, request: InstallRequest, sign: (ByteArray) -> ByteArray): InstallResult

  /** Which installer the bridge uses. */
  suspend fun installer(creds: BridgeCredentials): InstallerInfo

  /** The bridge's record of what this user's phones approved, changed and installed. */
  suspend fun audit(creds: BridgeCredentials): List<AuditEntry>
}

/** How an edit went. */
sealed interface EditOutcome {
  data object Done : EditOutcome

  /** Done, with what the installer said: applied now, or proposed for review at [url]. */
  data class Installed(val message: String, val url: String?, val proposed: Boolean) : EditOutcome

  /** The user backed out of the biometric prompt: nothing was sent. */
  data object Cancelled : EditOutcome

  /** It changed elsewhere since it was read: reload and try again. */
  data class Stale(val message: String) : EditOutcome

  data class Failed(val message: String) : EditOutcome
}

/**
 * Edits to what Hermes is and knows: its soul, a learned memory entry, the skill curator. Each
 * goes to the bridge signed with the approval key, which biometrics unlock for one use, like
 * remembering what Hermes asked to; the bridge audits it. Skills aren't edited here: they come
 * from config that a deploy would put back.
 */
class AdminEdits(
  private val remote: AdminRemote,
  private val credentials: suspend () -> BridgeCredentials?,
  private val newSignature: () -> Signature,
  private val unlock: suspend (title: String, subtitle: String, signature: Signature) -> Unlock,
) {
  suspend fun saveSoul(text: String, base: String): EditOutcome =
    signed("Change Hermes' soul?", "It applies to new threads.") { creds, sign -> remote.saveSoul(creds, text, base, sign); EditOutcome.Done }

  suspend fun editMemory(id: String, content: String): EditOutcome =
    signed("Change what Hermes remembers?", content.take(SUBTITLE)) { creds, sign -> remote.changeMemory(creds, id, content, sign); EditOutcome.Done }

  suspend fun forgetMemory(id: String, content: String): EditOutcome =
    signed("Make Hermes forget this?", content.take(SUBTITLE)) { creds, sign -> remote.changeMemory(creds, id, null, sign); EditOutcome.Done }

  suspend fun pauseCurator(paused: Boolean): EditOutcome =
    if (paused) {
      signed("Pause the skill curator?", "Hermes stops tidying the skills it learned until you resume it.") { c, s -> remote.pauseCurator(c, true, s); EditOutcome.Done }
    } else {
      signed("Resume the skill curator?", "Hermes goes back to tidying the skills it learned.") { c, s -> remote.pauseCurator(c, false, s); EditOutcome.Done }
    }

  /**
   * Has the installer make [request]. [proposes] is whether it proposes changes for review rather
   * than making them, which the prompt says, so the user knows what they're confirming.
   */
  suspend fun install(request: InstallRequest, proposes: Boolean): EditOutcome {
    val (title, detail) = describe(request)
    val subtitle = if (proposes) "$detail This proposes it for review." else detail
    return signed(title, subtitle.take(SUBTITLE)) { creds, sign ->
      val r = remote.install(creds, request, sign)
      EditOutcome.Installed(r.message, r.url?.takeIf { it.startsWith("https://") }, r.status == "proposed")
    }
  }

  /** Which installer the bridge uses; Hermes itself when the bridge is too old to say. */
  suspend fun installer(): InstallerInfo {
    val creds = credentials() ?: return InstallerInfo()
    return try {
      remote.installer(creds)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      InstallerInfo(installer = "")
    }
  }

  /** The bridge's record of what was approved, changed and installed from these phones. */
  suspend fun activity(): List<AuditEntry> {
    val creds = credentials() ?: throw IllegalStateException("This phone isn't paired")
    return try {
      remote.audit(creds)
    } catch (e: BridgeException) {
      throw IllegalStateException(if (e.status == 404) "Update the bridge to see activity here." else e.message)
    }
  }

  private fun describe(r: InstallRequest): Pair<String, String> {
    val mcp = r.kind == InstallRequest.Kind.MCP
    return when (r.action) {
      InstallRequest.Action.ADD -> if (mcp) {
        "Give Hermes the MCP server ${r.name}?" to "${r.url ?: (listOfNotNull(r.command) + r.args).joinToString(" ")}" +
          (if (r.key != null) ", with its key" else "") + ". Hermes can use its tools in every thread."
      } else {
        "Install the plugin ${r.name}?" to "From ${r.source}${r.ref?.let { " at $it" } ?: ""}" +
          (if (r.keys.isNotEmpty()) ", with ${r.keys.keys.sorted().joinToString(", ")}" else "") + ". A plugin runs its code inside Hermes."
      }
      InstallRequest.Action.REMOVE -> "Remove ${r.name}?" to if (mcp) "Hermes stops using its tools." else "Hermes uninstalls the plugin."
      InstallRequest.Action.ENABLE -> "Turn on ${r.name}?" to "Hermes loads it again."
      InstallRequest.Action.DISABLE -> "Turn off ${r.name}?" to "Hermes stops loading it, until you turn it back on."
      InstallRequest.Action.SET -> "Change Hermes' voice settings?" to
        (r.settings.toSortedMap().entries.map { (k, v) -> "${VoiceSetting.short(k)}: $v" } +
          r.keys.keys.sorted().map { "$it (${KeyFingerprint.of(r.keys.getValue(it))})" }).joinToString(", ") + "."
      InstallRequest.Action.KEYS -> if (r.kind == InstallRequest.Kind.HERMES) {
        "Set Hermes' API keys?" to r.keys.keys.sorted().joinToString(", ") { "$it (${KeyFingerprint.of(r.keys.getValue(it))})" } + "."
      } else {
        "Set ${r.name}'s keys?" to "${r.keys.keys.sorted().joinToString(", ")}, for the plugin to read."
      }
    }
  }

  private suspend fun signed(
    title: String,
    subtitle: String,
    send: suspend (BridgeCredentials, (ByteArray) -> ByteArray) -> EditOutcome,
  ): EditOutcome {
    val creds = credentials() ?: return EditOutcome.Failed("This phone isn't paired")
    val signature = try {
      newSignature()
    } catch (e: InvalidKeyException) {
      return EditOutcome.Failed(
        "Your biometrics changed, so this phone's approval key stopped working. Unpair and pair again to approve from it.",
      )
    } catch (e: Exception) {
      return EditOutcome.Failed("The approval key isn't available: ${e.message}")
    }
    val unlocked = when (val u = unlock(title, subtitle, signature)) {
      is Unlock.Unlocked -> u.signature
      Unlock.Cancelled -> return EditOutcome.Cancelled
      is Unlock.Failed -> return EditOutcome.Failed(u.message)
    }
    return try {
      send(creds) { data ->
        unlocked.update(data)
        unlocked.sign()
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: BridgeException) {
      when {
        e.status == 409 && e.error == "stale" -> EditOutcome.Stale(e.message.ifBlank { "It changed since you opened it." })
        e.status == 409 -> EditOutcome.Failed(e.message.ifBlank { "Hermes didn't apply it." })
        else -> EditOutcome.Failed(e.message)
      }
    } catch (e: Exception) {
      EditOutcome.Failed("Couldn't reach the bridge. Nothing changed.")
    }
  }

  private companion object {
    const val SUBTITLE = 200
  }
}
