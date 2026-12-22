package io.github.rashkash103.hermes.data

import io.github.rashkash103.hermes.core.rpc.RpcException
import io.github.rashkash103.hermes.core.rpc.bool
import io.github.rashkash103.hermes.core.rpc.double
import io.github.rashkash103.hermes.core.rpc.objects
import io.github.rashkash103.hermes.core.rpc.string
import io.github.rashkash103.hermes.ui.artifacts.Dashboard
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/** A window of Hermes' spend and volume (plugin.hermes-android.usage). Costs are list-price estimates. */
data class HermesUsage(
  val days: Int,
  val totals: Totals,
  val daily: List<Day>,
  val models: List<Model>,
  val tasks: List<Task>,
  val skills: List<Pair<String, Int>>,
  val tools: List<Pair<String, Int>>,
) {
  data class Totals(
    val input: Double,
    val output: Double,
    val cacheRead: Double,
    val reasoning: Double,
    val cost: Double,
    val sessions: Int,
    val apiCalls: Int,
  ) {
    val tokens get() = input + output + cacheRead + reasoning
  }
  data class Day(val day: LocalDate, val cost: Double, val tokens: Double, val sessions: Int, val apiCalls: Int)
  data class Model(val name: String, val cost: Double, val tokens: Double, val sessions: Int, val apiCalls: Int)
  data class Task(val name: String, val cost: Double, val apiCalls: Int, val models: List<String>)

  /**
   * HermesUsage as a dashboard the app draws natively: the spend with its daily line, the counts, where
   * the tokens went, and what spent it (models, background tasks, skills, tools).
   */
  fun toDashboard(today: LocalDate = LocalDate.now()): Dashboard {
    val sections = mutableListOf<Dashboard.Section>()
    val byDay = daily.associateBy { it.day }
    val span = (0 until days).map { today.minusDays((days - 1 - it).toLong()) }
    val peak = daily.maxByOrNull { it.cost }
    val label = DateTimeFormatter.ofPattern("MMM d", Locale.getDefault())
    sections += Dashboard.Stats(
      null,
      listOfNotNull(
        Dashboard.Stat("Spend", money(totals.cost), null, null, Dashboard.Tone.Neutral, "Last $days days · list-price estimate"),
        Dashboard.Stat("Per day", money(totals.cost / days), null, null, Dashboard.Tone.Neutral, null),
        peak?.takeIf { it.cost > 0 }?.let { Dashboard.Stat("Peak", money(it.cost), null, null, Dashboard.Tone.Neutral, it.day.format(label)) },
        Dashboard.Stat("Sessions", count(totals.sessions.toDouble()), null, null, Dashboard.Tone.Neutral, null),
        Dashboard.Stat("API calls", count(totals.apiCalls.toDouble()), null, null, Dashboard.Tone.Neutral, null),
        totals.sessions.takeIf { it > 0 }?.let { Dashboard.Stat("Per session", money(totals.cost / it), null, null, Dashboard.Tone.Neutral, null) },
        totals.tokens.takeIf { it > 0 }?.let { Dashboard.Stat("Per 1M tokens", money(totals.cost / it * 1e6), null, null, Dashboard.Tone.Neutral, null) },
      ),
    )
    if (daily.isNotEmpty()) {
      sections += Dashboard.Chart(
        "Spend",
        null,
        "area",
        span.map { it.format(label) },
        listOf(Dashboard.Series("Spend", span.map { byDay[it]?.cost ?: 0.0 }, null)),
        " USD",
      )
    }
    if (totals.tokens > 0) {
      sections += Dashboard.Stats("Tokens", listOf(Dashboard.Stat("Tokens", count(totals.tokens), null, null, Dashboard.Tone.Neutral, "Last $days days · ${count(totals.apiCalls.toDouble())} calls")))
      sections += Dashboard.Progress(
        null,
        listOf("Input" to totals.input, "Output" to totals.output, "Cache read" to totals.cacheRead, "Reasoning" to totals.reasoning)
          .map { (name, v) -> Dashboard.Bar(name, v / totals.tokens, count(v), Dashboard.Tone.Neutral) },
      )
    }
    val spent = models.sumOf { it.cost }
    if (models.isNotEmpty()) {
      sections += Dashboard.Progress(
        "Cost by model",
        models.map { m ->
          Dashboard.Bar(m.name, if (spent > 0) m.cost / spent else 0.0, "${money(m.cost)} · ${m.sessions} sessions · ${m.apiCalls} calls", Dashboard.Tone.Neutral)
        },
      )
    }
    val taskCost = tasks.sumOf { it.cost }
    if (tasks.isNotEmpty()) {
      sections += Dashboard.Progress(
        "Background tasks",
        tasks.map { t ->
          Dashboard.Bar(taskName(t.name), if (taskCost > 0) t.cost / taskCost else 0.0, "${money(t.cost)} · ${t.apiCalls} calls · ${t.models.joinToString()}", Dashboard.Tone.Neutral)
        },
      )
    }
    if (skills.isNotEmpty()) {
      val top = skills.maxOf { it.second }.coerceAtLeast(1)
      sections += Dashboard.Progress("Skills", skills.map { (name, n) -> Dashboard.Bar(name, n.toDouble() / top, plural(n, "load"), Dashboard.Tone.Neutral) })
    }
    if (tools.isNotEmpty()) {
      val all = tools.sumOf { it.second }.coerceAtLeast(1)
      sections += Dashboard.Progress("Tools", tools.map { (name, n) -> Dashboard.Bar(name, n.toDouble() / all, plural(n, "call"), Dashboard.Tone.Neutral) })
    }
    return Dashboard("Usage", null, sections)
  }

  companion object {
    fun parse(o: JsonObject): HermesUsage? {
      val t = o["totals"] as? JsonObject ?: return null
      return HermesUsage(
        days = o.double("days")?.toInt() ?: 30,
        totals = Totals(
          t.double("input_tokens") ?: 0.0, t.double("output_tokens") ?: 0.0, t.double("cache_read_tokens") ?: 0.0,
          t.double("reasoning_tokens") ?: 0.0, t.double("estimated_cost") ?: 0.0,
          t.double("sessions")?.toInt() ?: 0, t.double("api_calls")?.toInt() ?: 0,
        ),
        daily = o.objects("daily").mapNotNull { d ->
          val day = d.string("day")?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return@mapNotNull null
          Day(
            day, d.double("estimated_cost") ?: 0.0,
            listOf("input_tokens", "output_tokens", "cache_read_tokens", "reasoning_tokens").sumOf { d.double(it) ?: 0.0 },
            d.double("sessions")?.toInt() ?: 0, d.double("api_calls")?.toInt() ?: 0,
          )
        },
        models = o.objects("models").mapNotNull { m ->
          Model(
            m.string("model") ?: return@mapNotNull null, m.double("estimated_cost") ?: 0.0,
            (m.double("input_tokens") ?: 0.0) + (m.double("output_tokens") ?: 0.0),
            m.double("sessions")?.toInt() ?: 0, m.double("api_calls")?.toInt() ?: 0,
          )
        },
        tasks = o.objects("tasks").mapNotNull { t ->
          Task(
            t.string("task") ?: return@mapNotNull null, t.double("estimated_cost") ?: 0.0, t.double("api_calls")?.toInt() ?: 0,
            (t["models"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull },
          )
        },
        skills = o.objects("skills").mapNotNull { s -> (s.string("skill") ?: return@mapNotNull null) to ((s.double("loads") ?: 0.0) + (s.double("edits") ?: 0.0)).toInt() },
        tools = o.objects("tools").mapNotNull { s -> (s.string("tool") ?: return@mapNotNull null) to (s.double("calls")?.toInt() ?: 0) },
      )
    }

    fun money(v: Double): String = when {
      v == 0.0 -> "$0"
      v < 0.01 -> "<$0.01"
      else -> String.format(Locale.US, "$%.2f", v)
    }

    fun count(v: Double): String = when {
      v >= 1e9 -> String.format(Locale.US, "%.1fB", v / 1e9)
      v >= 1e6 -> String.format(Locale.US, "%.1fM", v / 1e6)
      v >= 1e4 -> String.format(Locale.US, "%.0fK", v / 1e3)
      v >= 1e3 -> String.format(Locale.US, "%.1fK", v / 1e3)
      else -> String.format(Locale.US, "%.0f", v)
    }

    /** "background_review" → "Background review". */
    fun taskName(task: String): String = task.replace('_', ' ').trim().replaceFirstChar { it.uppercase() }.ifEmpty { "Other" }

    private fun plural(n: Int, word: String) = "$n $word" + if (n == 1) "" else "s"
  }
}

/** The built-in memory files' sizes, the memory provider and the skill curator (plugin.hermes-android.memory_status). */
data class MemoryStatus(val memoryBytes: Long, val userBytes: Long, val provider: String, val curator: Curator?) {
  data class Curator(val enabled: Boolean, val paused: Boolean, val intervalHours: Int?, val lastRunAt: String?, val runCount: Int)

  companion object {
    fun parse(o: JsonObject): MemoryStatus {
      val files = o["files"] as? JsonObject
      val c = o["curator"] as? JsonObject
      return MemoryStatus(
        files?.double("memory")?.toLong() ?: 0, files?.double("user")?.toLong() ?: 0, o.string("provider").orEmpty(),
        c?.let { Curator(it.bool("enabled") != false, it.bool("paused") == true, it.double("interval_hours")?.toInt(), it.string("last_run_at"), it.double("run_count")?.toInt() ?: 0) },
      )
    }
  }
}

/** What Hermes has learned: skills it made or used, and memory entries, linked (plugin.hermes-android.learning). */
data class Learning(val nodes: List<Node>, val edges: List<Pair<String, String>>) {
  data class Node(val id: String, val label: String, val memory: Boolean, val category: String, val uses: Int, val source: String, val pinned: Boolean)

  companion object {
    fun parse(o: JsonObject): Learning {
      val nodes = o.objects("nodes").mapNotNull { n ->
        val id = n.string("id") ?: return@mapNotNull null
        Node(id, n.string("label") ?: id, n.string("kind") == "memory", n.string("category").orEmpty(), n.double("use_count")?.toInt() ?: 0, n.string("source").orEmpty(), n.bool("pinned") == true)
      }
      val ids = nodes.mapTo(HashSet()) { it.id }
      val edges = o.objects("edges").mapNotNull { e ->
        val a = e.string("source") ?: return@mapNotNull null
        val b = e.string("target") ?: return@mapNotNull null
        (a to b).takeIf { a in ids && b in ids }
      }
      return Learning(nodes, edges)
    }
  }
}

/** Hermes' SOUL.md, its [sha256] (what an edit replaces), and whether it was too long to send whole. */
data class Soul(val text: String, val sha256: String, val truncated: Boolean) {
  /** The app edits only a soul it has whole, from a plugin that says what it was. */
  val editable get() = !truncated && sha256.isNotEmpty()
}

/** One learned node's text, from learning.detail. */
data class LearnedDetail(val id: String, val memory: Boolean, val content: String)

/** A plugin Hermes has, from plugins.manage's list. */
data class InstalledPlugin(
  val name: String,
  val version: String?,
  val description: String,
  val source: String,
  val enabled: Boolean,
  val status: String,
  /** Hermes' registry key (category/name in a category folder). Names collide across categories; keys don't. */
  val key: String = name,
)

/** An MCP server from mcp.servers.list, with its cached status from mcp.servers.status. */
data class McpServer(val name: String, val transport: String, val target: String?, val enabled: Boolean, val status: String?, val tools: Int?, val needsAuth: Boolean)

/** Reads behind the HermesUsage, Memory & learning, Soul and Plugins screens; the bridge allows only these reads. */
class AdminRepository(private val gateway: Gateway) {
  private suspend fun plugin(name: String, params: JsonObject = JsonObject(emptyMap())): JsonObject {
    val o = gateway.call("plugin.hermes-android.$name", params).jsonObject
    o.string("error")?.let { throw RpcException(-1, it, null) }
    return o
  }

  suspend fun usage(days: Int): HermesUsage = HermesUsage.parse(plugin("usage", buildJsonObject { put("days", days) })) ?: throw RpcException(-1, "Hermes sent no usage", null)

  suspend fun memoryStatus(): MemoryStatus = MemoryStatus.parse(plugin("memory_status"))

  suspend fun learning(): Learning = Learning.parse(plugin("learning"))

  /** One page of Hermes' plugin catalog matching [query] (every word), in [category] if not blank. */
  suspend fun catalog(query: String, category: String, offset: Int, limit: Int = 30): CatalogPage =
    CatalogPage.parse(
      plugin(
        "catalog",
        buildJsonObject {
          if (query.isNotBlank()) put("query", query.trim().take(100))
          if (category.isNotBlank()) put("category", category)
          put("offset", offset)
          put("limit", limit)
        },
      ),
    )

  /** The keys installed plugin [name] asks for, and whether each is set: never a value. */
  /** A catalog plugin's README, fetched by Hermes at the pinned commit. */
  suspend fun catalogReadme(name: String): CatalogReadme = CatalogReadme.parse(plugin("catalog_readme", buildJsonObject { put("name", name) }))

  /** Hermes' own keys the phone may set, and whether each is set: never a value. */
  suspend fun hermesKeys(): List<HermesKey> = plugin("hermes_keys").objects("keys").mapNotNull(HermesKey::parse)

  /** Hermes' voice settings the phone may change, with their values now, and whether its config is managed elsewhere. */
  suspend fun voiceSettings(): Pair<List<VoiceSetting>, Boolean> =
    plugin("voice_settings").let { it.objects("settings").mapNotNull(VoiceSetting::parse) to (it.bool("managed") == true) }

  suspend fun pluginKeys(name: String): List<PluginKey> =
    plugin("plugin_keys", buildJsonObject { put("name", name) }).objects("keys").mapNotNull(PluginKey::parse)

  suspend fun soul(): Soul = plugin("soul").let { Soul(it.string("soul").orEmpty(), it.string("sha256").orEmpty(), it.bool("truncated") == true) }

  suspend fun detail(id: String): LearnedDetail? {
    val o = gateway.call("learning.detail", buildJsonObject { put("id", id) }).jsonObject
    if (o.bool("ok") == false) return null
    return LearnedDetail(id, o.string("kind") == "memory", o.string("content").orEmpty())
  }

  suspend fun plugins(): List<InstalledPlugin> = gateway.call("plugins.manage").jsonObject.objects("plugins").mapNotNull { p ->
    val name = p.string("name") ?: return@mapNotNull null
    val status = p.string("status").orEmpty()
    InstalledPlugin(name, p.string("version"), p.string("description").orEmpty(), p.string("source").orEmpty(), status == "enabled", status, p.string("key") ?: name)
  }.distinctBy { it.key }.sortedWith(compareBy<InstalledPlugin>({ !it.enabled }, { it.name.lowercase() }))

  suspend fun mcpServers(): List<McpServer> {
    val listed = gateway.call("mcp.servers.list").jsonObject.objects("servers")
    val status = runCatching { gateway.call("mcp.servers.status").jsonObject.objects("servers") }.getOrDefault(emptyList())
      .associateBy { it.string("name") }
    return listed.mapNotNull { s ->
      val name = s.string("name") ?: return@mapNotNull null
      val st = status[name]
      McpServer(
        name, s.string("transport") ?: "stdio", s.string("url") ?: s.string("command"), s.bool("enabled") != false,
        st?.string("status"), st?.double("tools")?.toInt(), st?.bool("needs_auth") == true,
      )
    }
  }
}
