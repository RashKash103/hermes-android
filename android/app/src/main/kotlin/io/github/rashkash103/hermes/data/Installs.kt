package io.github.rashkash103.hermes.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** One change to Hermes' MCP servers or plugins, as POST /v1/hermes/install takes it (contract/installer.md). */
data class InstallRequest(
  val kind: Kind,
  val action: Action,
  val name: String,
  val url: String? = null,
  val command: String? = null,
  val args: List<String> = emptyList(),
  val source: String? = null,
  val ref: String? = null,
  /** An MCP server's API key: sent once, signed, to the bridge, which hands it on encrypted or to Hermes. */
  val key: String? = null,
  /** The variable a command server reads its key from, if it has a name of its own. */
  val keyEnv: String? = null,
  /** A plugin's keys by variable, with adding it or as [Action.KEYS]: sent once, signed, never kept here. */
  val keys: Map<String, String> = emptyMap(),
  /** Hermes' voice settings to change ([Kind.VOICE]): not secret, by dotted key. */
  val settings: Map<String, String> = emptyMap(),
  /** A model endpoint's ([Kind.ENDPOINT]) settings: [url] is its address and [key] its key. */
  val label: String? = null,
  val apiMode: String? = null,
  val models: List<String> = emptyList(),
  val contextLength: Int = 0,
  /** Drops the key an endpoint has; without it, a change that carries no key keeps the old one. */
  val clearKey: Boolean = false,
  /** An endpoint's typed prices, dollars per million tokens ("0.6"): both or neither. */
  val priceInput: String? = null,
  val priceOutput: String? = null,
) {
  override fun toString() =
    "InstallRequest($kind, $action, $name${if (key != null) ", with a key" else ""}${if (keys.isNotEmpty()) ", keys ${keys.keys.sorted()}" else ""})"

  /** With a plugin's [values] (blank ones left out); null when one isn't a variable name or one line. */
  fun withKeys(values: Map<String, String>): InstallRequest? {
    val given = values.mapValues { it.value.trim() }.filterValues { it.isNotEmpty() }
    if (given.size > MAX_KEYS || given.any { (k, v) -> !KEY_NAME.matches(k) || v.length > 4096 || v.any { it == '\n' || it == '\r' } }) return null
    return copy(keys = given)
  }

  enum class Kind(val wire: String) { MCP("mcp"), PLUGIN("plugin"), HERMES("hermes"), VOICE("voice"), ENDPOINT("endpoint") }

  enum class Action(val wire: String) { ADD("add"), REMOVE("remove"), ENABLE("enable"), DISABLE("disable"), KEYS("keys"), SET("set") }

  fun toJson(): JsonObject = buildJsonObject {
    put("kind", kind.wire)
    put("action", action.wire)
    if (kind != Kind.HERMES && kind != Kind.VOICE) put("name", name)
    url?.let { put("url", it) }
    command?.let { put("command", it) }
    if (args.isNotEmpty()) putJsonArray("args") { args.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } }
    source?.let { put("source", it) }
    ref?.let { put("ref", it) }
    key?.let { put("key", it) }
    keyEnv?.let { put("key_env", it) }
    if (keys.isNotEmpty()) put("keys", buildJsonObject { keys.toSortedMap().forEach { (k, v) -> put(k, v) } })
    if (settings.isNotEmpty()) put("settings", buildJsonObject { settings.toSortedMap().forEach { (k, v) -> put(k, v) } })
    label?.let { put("label", it) }
    apiMode?.let { put("api_mode", it) }
    if (models.isNotEmpty()) putJsonArray("models") { models.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } }
    if (contextLength > 0) put("context_length", contextLength)
    if (clearKey) put("clear_key", true)
    if (priceInput != null && priceOutput != null) {
      put("price_input", priceInput)
      put("price_output", priceOutput)
    }
  }

  companion object {
    private val NAME = Regex("^[A-Za-z0-9][A-Za-z0-9_.-]{0,63}$")
    private val KEY_NAME = Regex("^[A-Z][A-Z0-9_]{1,63}$")
    private const val MAX_KEYS = 16

    /** Setting installed plugin [name]'s keys; null when there's nothing to set, or a value isn't one line. */
    fun pluginKeys(name: String, values: Map<String, String>): InstallRequest? =
      InstallRequest(Kind.PLUGIN, Action.KEYS, name).withKeys(values)?.takeIf { it.keys.isNotEmpty() }

    /** Setting Hermes' own keys (those the bridge's list allows); null when there's nothing to set, or a value isn't one line. */
    fun hermesKeys(values: Map<String, String>): InstallRequest? =
      InstallRequest(Kind.HERMES, Action.KEYS, "").withKeys(values)?.takeIf { it.keys.isNotEmpty() }

    /** Changing Hermes' voice settings; null when there's nothing to change. The bridge checks each one. */
    fun voice(settings: Map<String, String>): InstallRequest? =
      settings.takeIf { it.isNotEmpty() && it.size <= 24 }?.let { InstallRequest(Kind.VOICE, Action.SET, "", settings = it) }

    /** Voice settings and the keys of the providers they pick, as one change (InstallerInfo.voiceKeys). */
    fun voice(settings: Map<String, String>, keys: Map<String, String>): InstallRequest? {
      if (keys.isEmpty()) return voice(settings)
      if (settings.size > 24) return null
      return InstallRequest(Kind.VOICE, Action.SET, "", settings = settings).withKeys(keys)?.takeIf { it.keys.size == keys.size }
    }

    fun validName(name: String) = NAME.matches(name)

    /** Removing the phone's model endpoint [name]. */
    fun removeEndpoint(name: String) = InstallRequest(Kind.ENDPOINT, Action.REMOVE, name)

    /**
     * An MCP server from what the user typed: an http(s) URL, or a command line split on spaces
     * (no quoting: a stdio server's arguments are rarely more than paths and flags).
     */
    fun addMcp(name: String, target: String, key: String = "", keyEnv: String = ""): InstallRequest? {
      val t = target.trim()
      if (!validName(name.trim()) || t.isEmpty()) return null
      val k = key.trim().ifEmpty { null }
      if (k != null && (k.length > 4096 || k.any { it == '\n' || it == '\r' })) return null
      if (t.startsWith("https://") || t.startsWith("http://")) {
        return if (t.any { it.isWhitespace() }) null else InstallRequest(Kind.MCP, Action.ADD, name.trim(), url = t, key = k)
      }
      val env = keyEnv.trim().ifEmpty { null }
      if (env != null && (k == null || !Regex("^[A-Z][A-Z0-9_]{0,127}$").matches(env))) return null
      val words = t.split(Regex("\\s+"))
      return InstallRequest(Kind.MCP, Action.ADD, name.trim(), command = words.first(), args = words.drop(1), key = k, keyEnv = env)
    }

    /** A plugin from a git https URL or owner/repo, named after its repository unless [name] is given. */
    fun addPlugin(source: String, ref: String = "", name: String = ""): InstallRequest? {
      val s = source.trim().removeSuffix("/")
      val ok = (s.startsWith("https://") && s.none { it.isWhitespace() }) || Regex("^[A-Za-z0-9][A-Za-z0-9_.-]*/[A-Za-z0-9][A-Za-z0-9_.-]*$").matches(s)
      if (!ok) return null
      val r = ref.trim()
      if (r.isNotEmpty() && !Regex("^[A-Za-z0-9][A-Za-z0-9_./-]{0,127}$").matches(r)) return null
      val n = name.trim().ifEmpty { s.substringAfterLast('/').removeSuffix(".git") }
      if (!validName(n)) return null
      return InstallRequest(Kind.PLUGIN, Action.ADD, n, source = s, ref = r.ifEmpty { null })
    }
  }
}

/** How the installer took a change: applied now, or proposed for review at [url]. */
@Serializable
data class InstallResult(val status: String, val message: String = "", val url: String? = null)

/** Which installer the bridge uses (GET /v1/hermes/installer). */
@Serializable
data class InstallerInfo(
  val installer: String = "hermes",
  @SerialName("mcp_toggle") val mcpToggle: Boolean = false,
  /** Whether a new server may carry an API key. */
  val keys: Boolean = false,
  /** Whether a voice request may carry Hermes' keys too, so a provider and its key are one change. */
  @SerialName("voice_keys") val voiceKeys: Boolean = false,
  /** Whether the bridge takes model endpoints; an older one doesn't. */
  val endpoints: Boolean = false,
) {
  /** Changes go for review somewhere rather than into Hermes right away. */
  val proposes: Boolean get() = installer.startsWith("plugin:")
}

/** One thing a phone did with its approval key, as the bridge recorded it (GET /v1/audit). */
@Serializable
data class AuditEntry(
  val at: String,
  val device: String,
  @SerialName("this_device") val thisDevice: Boolean = false,
  val action: String,
  val detail: String = "",
) {
  /** What happened, in words. */
  val title: String get() = when {
    action.startsWith("hermes.install.") -> {
      val (kind, verb) = action.removePrefix("hermes.install.").split('.').let { it.getOrElse(0) { "" } to it.getOrElse(1) { "" } }
      val what = if (kind == "mcp") "an MCP server" else "a plugin"
      when (verb) {
        "add" -> "Added $what"
        "remove" -> "Removed $what"
        "enable" -> "Turned on $what"
        "disable" -> "Turned off $what"
        "keys" -> if (kind == "hermes") "Set Hermes' API keys" else "Set a plugin's keys"
        else -> action
      }
    }
    action == "hermes.soul" -> "Changed Hermes' soul"
    action == "hermes.memory.edit" -> "Changed a memory"
    action == "hermes.memory.forget" -> "Made Hermes forget something"
    action == "hermes.curator" -> "Paused or resumed the curator"
    action.startsWith("approval.") -> "Answered an approval: ${action.removePrefix("approval.")}"
    action.endsWith(".answer") -> "Answered Hermes' ${action.removeSuffix(".answer")} request"
    action.startsWith("memory.") -> "Memory to review: ${action.removePrefix("memory.")}"
    action == "rollback.restore" -> "Restored a checkpoint"
    action == "device.invite" -> "Invited a phone"
    action == "device.revoke" -> "Removed a phone"
    else -> action
  }
}

@Serializable
internal data class AuditBody(val entries: List<AuditEntry> = emptyList())

/** One of Hermes' own keys the phone may set, as Hermes has it now: never its value. */
data class HermesKey(
  val name: String,
  /** voice, models or tools. */
  val group: String,
  val set: Boolean,
  /** The set value's [KeyFingerprint], to match against what was typed. */
  val fingerprint: String?,
) {
  companion object {
    fun parse(o: JsonObject): HermesKey? {
      val name = (o["name"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.takeIf { Regex("^[A-Z][A-Z0-9_]{1,63}$").matches(it) } ?: return null
      val p = { k: String -> (o[k] as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content }
      return HermesKey(name, p("group") ?: "tools", (o["set"] as? kotlinx.serialization.json.JsonPrimitive)?.content == "true", p("fingerprint")?.takeIf { KeyFingerprint.valid(it) })
    }
  }
}

/**
 * A key's fingerprint, safe to show: the first 32 bits of its SHA-256 as `abcd-ef01`, as the bridge
 * computes it (contract/installer.md). Shown before a key is sent, so it can be matched to the one a
 * pull request carries without either showing the key.
 */
object KeyFingerprint {
  fun of(value: String): String {
    val d = java.security.MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
    val hex = d.take(4).joinToString("") { "%02x".format(it) }
    return hex.take(4) + "-" + hex.drop(4)
  }

  fun valid(s: String) = Regex("^[0-9a-f]{4}-[0-9a-f]{4}$").matches(s)
}
