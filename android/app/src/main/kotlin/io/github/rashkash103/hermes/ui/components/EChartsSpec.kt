package io.github.rashkash103.hermes.ui.components

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * The echarts-in-chat plugin's `::echarts{labels values|series type name title height}` (its
 * desktop/plugin.js parseChartSpec, 274-420), as a Vega-Lite spec the app's chart view draws.
 */
object EChartsSpec {
  private const val MAX_RANGE = 1000
  private const val MAX_LABELS = 2000
  private val TYPES = setOf("bar", "line", "pie")

  data class Series(val name: String, val type: String, val values: List<Double>)

  /** `a..b` integer ranges expand; anything else is kept as written. */
  private fun expand(tokens: List<String>): List<String> = tokens.flatMap { t ->
    val m = Regex("^(-?\\d+)\\.\\.(-?\\d+)$").matchEntire(t)
    if (m == null) {
      listOf(t)
    } else {
      val (a, b) = m.destructured.let { (x, y) -> x.toLong() to y.toLong() }
      require(kotlin.math.abs(b - a) < MAX_RANGE) { "a range of more than $MAX_RANGE points" }
      (if (a <= b) (a..b) else (a downTo b)).map { it.toString() }
    }
  }

  fun labels(raw: String): List<String> {
    val parts = if (raw.contains(',') || raw.contains('，')) raw.split(',', '，') else raw.trim().split(Regex("\\s+"))
    return expand(parts.map { it.trim() }.filter { it.isNotEmpty() }).take(MAX_LABELS)
  }

  fun values(raw: String): List<Double> =
    expand(raw.trim().split(Regex("[,\\s]+")).filter { it.isNotEmpty() }).map { v ->
      v.toDoubleOrNull()?.takeIf { it.isFinite() } ?: throw IllegalArgumentException("\"$v\" isn't a number")
    }

  fun series(attrs: Map<String, String>): List<Series> {
    val type = (attrs["type"]?.trim()?.lowercase()?.ifEmpty { null } ?: "bar")
    require(type in TYPES) { "type must be bar, line or pie" }
    attrs["series"]?.takeIf { it.isNotBlank() }?.let { raw ->
      return raw.split(';').map { it.trim() }.filter { it.isNotEmpty() }.mapIndexed { i, s ->
        val parts = s.split(':')
        val (name, t, data) = when {
          parts.size >= 3 -> Triple(parts[0], parts[1].trim().lowercase().ifEmpty { type }, parts.drop(2).joinToString(":"))
          parts.size == 2 -> Triple(parts[0], type, parts[1])
          else -> Triple("", type, parts[0])
        }
        require(t in TYPES) { "type must be bar, line or pie" }
        Series(name.trim().ifEmpty { "Series ${i + 1}" }, t, values(data))
      }
    }
    val v = attrs["values"]?.takeIf { it.isNotBlank() } ?: throw IllegalArgumentException("no values")
    return listOf(Series(attrs["name"]?.trim()?.ifEmpty { null } ?: "Value", type, values(v)))
  }

  /** The Vega-Lite spec, or a failure saying what's wrong with the directive. */
  fun toVegaLite(attrs: Map<String, String>): Result<String> = runCatching {
    val labels = labels(attrs["labels"] ?: throw IllegalArgumentException("no labels"))
    val all = series(attrs)
    require(all.isNotEmpty()) { "no values" }
    all.forEach { require(it.values.size == labels.size) { "${it.name} has ${it.values.size} values for ${labels.size} labels" } }
    val height = (attrs["height"]?.toIntOrNull() ?: 400).coerceIn(280, 560) - 120
    val pie = all.any { it.type == "pie" }
    val spec: JsonObject = buildJsonObject {
      put("\$schema", "https://vega.github.io/schema/vega-lite/v5.json")
      attrs["title"]?.takeIf { it.isNotBlank() }?.let { put("title", it) }
      put("height", height)
      if (pie) {
        // Pie draws the first series only, as a donut (plugin.js 395, 980-990).
        val s = all.first()
        putJsonObject("data") {
          putJsonArray("values") {
            labels.forEachIndexed { i, l -> add(buildJsonObject { put("label", l); put("value", s.values[i]); put("order", i) }) }
          }
        }
        putJsonObject("mark") { put("type", "arc"); put("innerRadius", height * 0.275); put("tooltip", true) }
        putJsonObject("encoding") {
          putJsonObject("theta") { put("field", "value"); put("type", "quantitative") }
          putJsonObject("color") { put("field", "label"); put("type", "nominal"); putJsonObject("sort") { put("field", "order") }; put("title", null as String?) }
          putJsonObject("order") { put("field", "order") }
        }
      } else {
        putJsonObject("data") {
          putJsonArray("values") {
            all.forEach { s -> labels.forEachIndexed { i, l -> add(buildJsonObject { put("label", l); put("series", s.name); put("kind", s.type); put("value", s.values[i]); put("order", i) }) } }
          }
        }
        putJsonObject("encoding") {
          putJsonObject("x") { put("field", "label"); put("type", "nominal"); put("sort", buildJsonArray { labels.distinct().forEach { add(it) } }); put("title", null as String?) }
          putJsonObject("y") { put("field", "value"); put("type", "quantitative"); put("title", null as String?) }
          putJsonObject("color") {
            put("field", "series"); put("type", "nominal"); put("title", null as String?)
            if (all.size == 1) putJsonObject("legend") { put("disable", true) }
          }
        }
        putJsonArray("layer") {
          if (all.any { it.type == "bar" }) {
            add(
              buildJsonObject {
                putJsonArray("transform") { add(buildJsonObject { put("filter", "datum.kind === 'bar'") }) }
                putJsonObject("mark") { put("type", "bar"); put("tooltip", true); put("cornerRadiusEnd", 4) }
                if (all.count { it.type == "bar" } > 1) putJsonObject("encoding") { putJsonObject("xOffset") { put("field", "series") } }
              },
            )
          }
          if (all.any { it.type == "line" }) {
            add(
              buildJsonObject {
                putJsonArray("transform") { add(buildJsonObject { put("filter", "datum.kind === 'line'") }) }
                putJsonObject("mark") { put("type", "line"); put("point", true); put("tooltip", true) }
              },
            )
          }
        }
      }
    }
    spec.toString()
  }
}
