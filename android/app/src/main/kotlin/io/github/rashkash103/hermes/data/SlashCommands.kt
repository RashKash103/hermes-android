package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.obj
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** A slash command the palette offers. */
data class SlashCommand(val name: String, val description: String, val kind: Kind) {
  enum class Kind {
    /** Done by the app itself: /new, /stop, /model. */
    App,

    /** One of Hermes' own commands, run with slash.exec. */
    Hermes,

    /** A skill: Hermes expands it, and the app sends the result as a message. */
    Skill,
  }
}

/**
 * Which slash commands the phone offers. The bridge lets through slash.exec only for the Hermes
 * commands in contract/slash-commands.json and for skills its catalog vouches for (nothing else may
 * share a skill's name: Hermes resolves quick commands first, and one may be an alias of /approve).
 * The app applies the same rule, so it never offers a command the bridge would refuse.
 */
object SlashCommands {
  /** contract/slash-commands.json "commands"; a test keeps the two equal. */
  val HERMES = setOf(
    "billing", "blueprint", "bundles", "busy", "context", "cron", "diff", "fast", "goal", "help",
    "init", "insights", "kanban", "learn", "loop", "memory", "moa", "personality", "plan", "platforms",
    "profile", "reasoning", "refine", "review", "skills", "status", "suggestions", "title", "toolsets",
    "usage", "verbose", "version", "whoami",
  )

  /** contract/slash-commands.json "aliases". */
  val ALIASES = mapOf("bp" to "blueprint", "ctx" to "context", "suggest" to "suggestions", "v" to "version")

  val APP = listOf(
    SlashCommand("new", "Start a new thread", SlashCommand.Kind.App),
    SlashCommand("stop", "Stop the run", SlashCommand.Kind.App),
    SlashCommand("model", "Pick the model for this thread", SlashCommand.Kind.App),
    SlashCommand("btw", "Ask a side question; the thread carries on", SlashCommand.Kind.App),
  )

  /** Hermes' lookup key for a typed name: no slash, lowercase, "_" spelled "-". */
  fun key(name: String) = name.trim().trimStart('/').lowercase().replace('_', '-')

  /** "/name args" split as Hermes reads it, or null when [text] isn't a command. */
  fun parse(text: String): Pair<String, String>? {
    val t = text.trim()
    if (!t.startsWith("/")) return null
    val body = t.trimStart('/')
    val space = body.indexOfFirst { it.isWhitespace() }
    val name = if (space < 0) body else body.substring(0, space)
    if (name.isEmpty()) return null
    return name to (if (space < 0) "" else body.substring(space).trim())
  }

  /** The palette from a commands.catalog result: the app's own, the allowed Hermes commands, skills. */
  fun fromCatalog(result: JsonObject): List<SlashCommand> {
    val descriptions = linkedMapOf<String, String>()
    val listed = mutableListOf<String>()
    (result["pairs"] as? JsonArray)?.forEach { pair ->
      val p = pair as? JsonArray ?: return@forEach
      val name = (p.getOrNull(0) as? JsonPrimitive)?.contentOrNull ?: return@forEach
      listed += name
      descriptions.putIfAbsent(key(name), (p.getOrNull(1) as? JsonPrimitive)?.contentOrNull.orEmpty())
    }
    val skills = result.obj("skills")?.keys?.map(::key)?.toSet().orEmpty()
    val others = buildSet {
      result.obj("canon")?.forEach { (k, v) ->
        add(key(k))
        (v as? JsonPrimitive)?.contentOrNull?.let { add(key(it)) }
      }
      result.obj("commands")?.keys?.forEach { add(key(it)) }
      result.obj("plugin_commands")?.keys?.forEach { add(key(it)) }
      (result["categories"] as? JsonArray)?.forEach { c ->
        ((c as? JsonObject)?.get("pairs") as? JsonArray)?.forEach { pair ->
          ((pair as? JsonArray)?.getOrNull(0) as? JsonPrimitive)?.contentOrNull?.let { add(key(it)) }
        }
      }
      listed.map(::key).filterNot { it in skills }.forEach(::add)
    }
    val hermes = HERMES.sorted().map { SlashCommand(it, descriptions[it] ?: "", SlashCommand.Kind.Hermes) }
    val skillRows = skills.filter { it !in others }.sorted().map {
      SlashCommand(it, descriptions[it] ?: "Skill", SlashCommand.Kind.Skill)
    }
    return APP + hermes + skillRows
  }

  /** What the palette shows for [text]: commands starting with the typed name, while it is a bare name. */
  fun matches(commands: List<SlashCommand>, text: String): List<SlashCommand> {
    if (!text.startsWith("/") || text.any { it.isWhitespace() }) return emptyList()
    val typed = key(text)
    return commands.filter { it.name.startsWith(typed) }.sortedBy { if (it.name == typed) 0 else 1 }
  }

  /** How the app handles [name] (already a key), or null when it can't run from the phone. */
  fun kindOf(commands: List<SlashCommand>, name: String): SlashCommand.Kind? {
    val k = ALIASES[name] ?: name
    return commands.firstOrNull { it.name == k }?.kind ?: if (k in HERMES) SlashCommand.Kind.Hermes else null
  }
}

/** What running a slash command did. */
sealed interface CommandOutcome {
  /** Text to show in the thread, e.g. /status. */
  data class Output(val text: String) : CommandOutcome

  /** Hermes rewrote the command into a message, which was sent ([display] is shown for it). */
  data class Sent(val display: String, val notice: String?) : CommandOutcome

  /** Text for the composer, to edit and send. */
  data class Prefill(val text: String) : CommandOutcome

  data class Failed(val message: String) : CommandOutcome
}
