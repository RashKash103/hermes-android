package io.github.rashkash103.hermes.ui.artifacts

import io.github.rashkash103.hermes.core.rpc.GatewayJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull

/**
 * A dashboard the show_artifact tool hands over as JSON: a title and sections the app draws as
 * native Material 3 UI. Parsing is forgiving: an unknown or malformed section is skipped, not
 * the whole dashboard.
 */
data class Dashboard(
  val title: String?,
  val subtitle: String?,
  val sections: List<Section>,
  /** What its pinned card lists; null lets the card pick (the next few dated things, or stats). */
  val preview: List<Item>? = null,
) {
  /** Good, bad, warning or neutral: how a value reads, coloured by the theme. */
  enum class Tone { Good, Bad, Warning, Neutral }

  sealed interface Section {
    val title: String?
  }

  data class Stat(val label: String, val value: String, val delta: String?, val trend: String?, val tone: Tone, val caption: String?)
  data class Stats(override val title: String?, val items: List<Stat>) : Section
  data class Series(val name: String, val values: List<Double?>, val tone: Tone?)

  /** A bar, stacked bar, line or area chart over [x], drawn natively. */
  data class Chart(
    override val title: String?,
    val caption: String?,
    val style: String,
    val x: List<String>,
    val series: List<Series>,
    val unit: String?,
  ) : Section
  data class Column(val key: String, val label: String, val format: String, val max: Double?)
  data class Table(override val title: String?, val caption: String?, val columns: List<Column>, val rows: List<List<JsonElement?>>) : Section
  data class Text(override val title: String?, val markdown: String) : Section
  data class Callout(override val title: String?, val text: String, val tone: Tone) : Section
  data class Item(val title: String, val subtitle: String?, val meta: String?, val tone: Tone?)
  data class ItemList(override val title: String?, val items: List<Item>) : Section
  data class Bar(val label: String, val value: Double, val caption: String?, val tone: Tone)
  data class Progress(override val title: String?, val items: List<Bar>) : Section
  data class Event(val time: String?, val title: String, val text: String?, val tone: Tone)
  data class Timeline(override val title: String?, val items: List<Event>) : Section

  /** A link a tile or day carries: https only, shown with its host. */
  data class Link(val label: String, val url: String)

  /** The more a tile or a day can say, in a sheet on a tap: [details] is markdown. */
  data class More(val url: String? = null, val details: String? = null, val links: List<Link> = emptyList()) {
    val isEmpty get() = url == null && details == null && links.isEmpty()
  }

  /** Something with a picture: a release's cover, a place, a product. [date] counts down to it. */
  data class Tile(
    val title: String,
    val subtitle: String?,
    val image: String?,
    val date: java.time.LocalDate?,
    val badge: String?,
    val tone: Tone?,
    val more: More = More(),
  )

  /** Pictures in a row: [shape] is poster (2:3), square or wide (16:9). */
  data class Gallery(override val title: String?, val shape: String, val items: List<Tile>) : Section

  data class Happening(
    val date: java.time.LocalDate,
    val title: String,
    val time: String?,
    val tone: Tone?,
    val subtitle: String? = null,
    val image: String? = null,
    val more: More = More(),
  )

  /** One input of a [Form]: text, longtext, date, number or select (one of [options]). */
  data class Field(val key: String, val label: String, val type: String, val options: List<String>, val required: Boolean, val placeholder: String?)

  /**
   * Input for Hermes: the user fills it in and the app sends it to the dashboard's thread as an
   * ordinary message, built only from what the form shows (its title, the labels, the answers).
   */
  data class Form(override val title: String?, val submit: String, val fields: List<Field>) : Section

  /** A month at a time, days with something on them marked, and what's on the day picked. */
  data class Calendar(override val title: String?, val month: java.time.YearMonth?, val events: List<Happening>) : Section

  companion object {
    const val MAX_SECTIONS = 60
    const val MAX_ROWS = 500

    fun parse(source: String): Dashboard? {
      val root = runCatching { GatewayJson.parseToJsonElement(source) }.getOrNull() as? JsonObject ?: return null
      val sections = (root["sections"] as? JsonArray).orEmpty().take(MAX_SECTIONS).mapNotNull { (it as? JsonObject)?.let(::section) }
      if (sections.isEmpty()) return null
      val preview = (root["preview"] as? JsonArray)?.take(MAX_PREVIEW)?.mapNotNull { p ->
        when (p) {
          is JsonPrimitive -> p.contentOrNull?.takeIf { it.isNotBlank() }?.let { Item(it, null, null, null) }
          is JsonObject -> p.str("title")?.let { Item(it, p.str("subtitle"), p.str("meta"), tone(p.str("tone"))) }
          else -> null
        }
      }?.takeIf { it.isNotEmpty() }
      return Dashboard(root.str("title"), root.str("subtitle"), sections, preview)
    }

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
    private fun JsonObject.num(key: String): Double? = (this[key] as? JsonPrimitive)?.let { it.doubleOrNull ?: it.contentOrNull?.toDoubleOrNull() }
    private fun JsonObject.objs(key: String): List<JsonObject> = (this[key] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }

    fun tone(value: String?): Tone? = when (value?.lowercase()) {
      "good", "success", "positive", "ok" -> Tone.Good
      "bad", "error", "negative", "danger", "critical" -> Tone.Bad
      "warning", "warn", "caution" -> Tone.Warning
      "neutral", "info", "default" -> Tone.Neutral
      else -> null
    }

    /** How a status word reads, for status cells with no tone of their own. */
    fun statusTone(value: String): Tone = when (value.trim().lowercase()) {
      "success", "succeeded", "passed", "pass", "ok", "done", "complete", "completed", "healthy", "up", "green", "merged", "open" -> Tone.Good
      "failure", "failed", "fail", "error", "errored", "broken", "down", "red", "critical", "cancelled", "canceled" -> Tone.Bad
      "warning", "warn", "pending", "running", "queued", "in progress", "in_progress", "degraded", "skipped", "flaky", "yellow" -> Tone.Warning
      else -> Tone.Neutral
    }

    private fun section(o: JsonObject): Section? {
      val title = o.str("title")
      return when (o.str("type")?.lowercase()) {
        "stats", "metrics", "kpis" -> o.objs("items").mapNotNull { s ->
          val label = s.str("label") ?: return@mapNotNull null
          val value = (s["value"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
          val trend = s.str("trend")?.lowercase()
          val tone = tone(s.str("tone")) ?: when (trend) {
            "up" -> if (s["good"] is JsonPrimitive && (s["good"] as JsonPrimitive).booleanOrNull == false) Tone.Bad else Tone.Good
            "down" -> if (s["good"] is JsonPrimitive && (s["good"] as JsonPrimitive).booleanOrNull == true) Tone.Good else Tone.Bad
            else -> Tone.Neutral
          }
          Stat(label, value, s.str("delta"), trend, tone, s.str("caption"))
        }.takeIf { it.isNotEmpty() }?.let { Stats(title, it) }
        "chart" -> chart(o, title)
        "table" -> table(o, title)
        "text", "markdown" -> (o.str("markdown") ?: o.str("text"))?.let { Text(title, it) }
        "callout", "note", "alert" -> (o.str("text") ?: o.str("markdown"))?.let { Callout(title, it, tone(o.str("tone")) ?: Tone.Neutral) }
        "list" -> o.objs("items").mapNotNull { i ->
          i.str("title")?.let { Item(it, i.str("subtitle"), i.str("meta"), tone(i.str("tone"))) }
        }.takeIf { it.isNotEmpty() }?.let { ItemList(title, it) }
        "progress" -> o.objs("items").mapNotNull { b ->
          val label = b.str("label") ?: return@mapNotNull null
          val value = b.num("value") ?: return@mapNotNull null
          val max = b.num("max") ?: if (value > 1) 100.0 else 1.0
          Bar(label, (value / max).coerceIn(0.0, 1.0), b.str("caption"), tone(b.str("tone")) ?: Tone.Neutral)
        }.takeIf { it.isNotEmpty() }?.let { Progress(title, it) }
        "timeline", "activity", "feed" -> o.objs("items").mapNotNull { e ->
          e.str("title")?.let { Event(e.str("time"), it, e.str("text"), tone(e.str("tone")) ?: Tone.Neutral) }
        }.takeIf { it.isNotEmpty() }?.let { Timeline(title, it) }
        "gallery", "covers", "media" -> o.objs("items").take(MAX_ROWS).mapNotNull { t ->
          t.str("title")?.let { Tile(it, t.str("subtitle"), https(t.str("image")), date(t.str("date")), t.str("badge"), tone(t.str("tone")), more(t)) }
        }.takeIf { it.isNotEmpty() }?.let { tiles ->
          // In time order when they're dated, unless the dashboard keeps its own ("order": "given").
          val ordered = if (o.str("order")?.lowercase() == "given") tiles else ReleaseOrder.sort(tiles)
          Gallery(title, o.str("shape")?.lowercase()?.takeIf { it in setOf("poster", "square", "wide") } ?: "poster", ordered)
        }
        "form" -> o.objs("fields").take(MAX_FIELDS).mapIndexedNotNull { i, f ->
          val label = f.str("label") ?: return@mapIndexedNotNull null
          val options = (f["options"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank) }.take(12)
          val type = f.str("type")?.lowercase()?.takeIf { it in fieldTypes } ?: if (options.isNotEmpty()) "select" else "text"
          if (type == "select" && options.isEmpty()) return@mapIndexedNotNull null
          Field(f.str("key") ?: "f$i", label.take(80), type, options, (f["required"] as? JsonPrimitive)?.booleanOrNull == true, f.str("placeholder"))
        }.takeIf { it.isNotEmpty() }?.let { Form(title, o.str("submit")?.take(40) ?: "Send", it) }
        "calendar" -> o.objs("events").take(MAX_ROWS).mapNotNull { e ->
          val d = date(e.str("date")) ?: return@mapNotNull null
          e.str("title")?.let { Happening(d, it, e.str("time"), tone(e.str("tone")), e.str("subtitle"), https(e.str("image")), more(e)) }
        }.takeIf { it.isNotEmpty() }?.let { evs ->
          Calendar(title, o.str("month")?.let { runCatching { java.time.YearMonth.parse(it) }.getOrNull() }, evs.sortedBy { it.date })
        }
        else -> null
      }
    }

    const val MAX_FIELDS = 8
    const val MAX_PREVIEW = 5
    private const val MAX_LINKS = 8

    /** "example.com" from a URL, for a link that names nothing else. */
    fun hostOf(url: String): String = runCatching { java.net.URI(url).host }.getOrNull()?.removePrefix("www.") ?: url

    private fun https(u: String?): String? = u?.trim()?.takeIf { it.startsWith("https://") && it.length <= 2048 }

    /** A tile's or day's url, details and links; anything not https is dropped. */
    private fun more(o: JsonObject): More = More(
      url = https(o.str("url") ?: o.str("link")),
      details = (o.str("details") ?: o.str("description"))?.take(4000),
      links = o.objs("links").take(MAX_LINKS).mapNotNull { l ->
        val url = https(l.str("url")) ?: return@mapNotNull null
        Link(l.str("label")?.take(60) ?: hostOf(url), url)
      },
    )
    private val fieldTypes = setOf("text", "longtext", "date", "number", "select")

    /**
     * The message a filled-in form sends to Hermes. Only what the user saw goes in: the form's and
     * the dashboard's titles, each label and its answer, and the app's own closing line. A model
     * that wrote the dashboard can't hide words in it for the user's tap to send.
     */
    fun formMessage(form: Form, dashboardTitle: String, artifactId: String?, values: Map<String, String>): String = buildString {
      append("Form \"").append(form.title ?: form.submit).append("\" on the dashboard \"").append(dashboardTitle).append("\":\n")
      for (f in form.fields) {
        val v = values[f.key]?.trim().orEmpty()
        if (v.isEmpty()) continue
        append("- ").append(f.label).append(": ").append(v.replace("\n", "\n  ")).append('\n')
      }
      append("Please do what this asks")
      if (artifactId != null) append(", then update the dashboard (artifact id \"").append(artifactId).append("\") so it's current")
      append('.')
    }

    /** A date as YYYY-MM-DD, or the date part of an ISO date-time. */
    internal fun date(s: String?): java.time.LocalDate? = s?.trim()?.take(10)?.let { runCatching { java.time.LocalDate.parse(it) }.getOrNull() }

    const val MAX_POINTS = 400
    private val chartStyles = setOf("bar", "stacked", "line", "area")

    private fun chart(o: JsonObject, title: String?): Chart? {
      val x = (o["x"] as? JsonArray ?: o["labels"] as? JsonArray).orEmpty().take(MAX_POINTS).map { (it as? JsonPrimitive)?.contentOrNull.orEmpty() }
      if (x.isEmpty()) return null
      val series = o.objs("series").take(8).mapIndexedNotNull { i, s ->
        val values = (s["values"] as? JsonArray ?: s["data"] as? JsonArray)?.take(x.size)?.map { (it as? JsonPrimitive)?.let { p -> p.doubleOrNull } }
          ?: return@mapIndexedNotNull null
        if (values.all { it == null }) return@mapIndexedNotNull null
        Series(s.str("name") ?: "Series ${i + 1}", values + List(x.size - values.size) { null }, tone(s.str("tone")))
      }
      if (series.isEmpty()) return null
      val style = (o.str("chart") ?: o.str("style"))?.lowercase()?.takeIf { it in chartStyles } ?: "bar"
      return Chart(title, o.str("caption"), style, x, series, o.str("unit"))
    }

    private fun table(o: JsonObject, title: String?): Table? {
      val columns = (o["columns"] as? JsonArray).orEmpty().mapIndexedNotNull { i, c ->
        when (c) {
          is JsonPrimitive -> c.contentOrNull?.let { Column(it, it, "text", null) }
          is JsonObject -> {
            val key = c.str("key") ?: c.str("label") ?: "c$i"
            Column(key, c.str("label") ?: key, c.str("format")?.lowercase() ?: "text", c.num("max"))
          }
          else -> null
        }
      }
      if (columns.isEmpty()) return null
      val rows = (o["rows"] as? JsonArray).orEmpty().take(MAX_ROWS).mapNotNull { r ->
        when (r) {
          is JsonArray -> columns.indices.map { r.getOrNull(it) }
          is JsonObject -> columns.map { r[it.key] }
          else -> null
        }
      }
      return Table(title, o.str("caption"), columns, rows)
    }
  }
}
