package io.github.rashkash103.hermes.ui.artifacts

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.rashkash103.hermes.R
import io.github.rashkash103.hermes.ui.artifacts.Dashboard.Tone
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

/** Colours for a [Tone]: the strong one for marks and text, and a container pair for pills. */
internal data class ToneColors(val strong: Color, val container: Color, val onContainer: Color)

@Composable
internal fun toneColors(tone: Tone): ToneColors {
  val c = MaterialTheme.colorScheme
  val dark = c.surface.luminance() < 0.5f
  return when (tone) {
    // The scheme has no success or warning roles: fixed greens and ambers, in step with light and dark.
    Tone.Good -> if (dark) ToneColors(Color(0xFF7DD99A), Color(0xFF1E4D2B), Color(0xFFB9F2C6)) else ToneColors(Color(0xFF2E7D32), Color(0xFFC8F0D0), Color(0xFF0B3D1A))
    Tone.Warning -> if (dark) ToneColors(Color(0xFFF5BD5C), Color(0xFF5A3F00), Color(0xFFFFDDB0)) else ToneColors(Color(0xFF8F5A00), Color(0xFFFFE0B2), Color(0xFF3D2600))
    Tone.Bad -> ToneColors(c.error, c.errorContainer, c.onErrorContainer)
    Tone.Neutral -> ToneColors(c.primary, c.secondaryContainer, c.onSecondaryContainer)
  }
}

@Composable
private fun seriesColors(series: List<Dashboard.Series>): List<Color> {
  val c = MaterialTheme.colorScheme
  val palette = listOf(c.primary, c.tertiary, toneColors(Tone.Good).strong, toneColors(Tone.Warning).strong, c.secondary, c.error, c.outline, c.inversePrimary)
  var next = 0
  return series.map { s -> s.tone?.let { toneColors(it).strong } ?: palette[next++ % palette.size] }
}

/** A number as a dashboard shows it: short, with thousands as k and millions as M. */
internal fun formatNumber(v: Double): String {
  val a = abs(v)
  fun trim(x: Double, digits: Int) = "%.${digits}f".format(java.util.Locale.US, x).trimEnd('0').trimEnd('.')
  return when {
    a >= 1e9 -> trim(v / 1e9, 1) + "B"
    a >= 1e6 -> trim(v / 1e6, 1) + "M"
    a >= 1e4 -> trim(v / 1e3, 1) + "k"
    v == floor(v) -> "%,d".format(java.util.Locale.US, v.toLong())
    a >= 100 -> trim(v, 0)
    a >= 1 -> trim(v, 2)
    else -> trim(v, 3)
  }
}

private val tabular = TextStyle(fontFeatureSettings = "tnum")

/**
 * A dashboard drawn as native Material 3: stat tiles, charts, tables, lists, progress, a timeline
 * and notes, each section on its own tonal surface. The title is in the viewer's top bar.
 */
@Composable
fun DashboardView(
  dashboard: Dashboard,
  modifier: Modifier = Modifier,
  today: java.time.LocalDate = java.time.LocalDate.now(),
  origin: FormOrigin? = null,
  /** Above everything, scrolling with it: a live dashboard's age and filters. */
  header: (@Composable () -> Unit)? = null,
) {
  val tiles = androidx.compose.runtime.remember(dashboard) { dashboard.sections.filterIsInstance<Dashboard.Gallery>().flatMap { it.items } }
  LazyColumn(
    // The viewer draws edge to edge, so a form's keyboard needs room made for it here.
    modifier.fillMaxSize().imePadding().testTag("dashboard"),
    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 32.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    header?.let { h -> item(key = "header") { h() } }
    dashboard.subtitle?.let { s ->
      item { Text(s, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 4.dp)) }
    }
    items(dashboard.sections) { section ->
      androidx.compose.runtime.CompositionLocalProvider(LocalDashboardTiles provides tiles) { DashboardSection(section, today, origin) }
    }
  }
}

@Composable
private fun DashboardSection(section: Dashboard.Section, today: java.time.LocalDate, origin: FormOrigin?) {
  when (section) {
    // Tiles and notes are surfaces of their own.
    is Dashboard.Stats -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
      section.title?.let { SectionTitle(it, Modifier.padding(horizontal = 4.dp)) }
      StatGrid(section.items)
    }
    is Dashboard.Callout -> Callout(section)
    else -> Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.extraLarge, modifier = Modifier.fillMaxWidth()) {
      Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        section.title?.let { SectionTitle(it) }
        when (section) {
          is Dashboard.Chart -> ChartView(section)
          is Dashboard.Table -> TableView(section)
          is Dashboard.Text -> com.mikepenz.markdown.m3.Markdown(
            com.mikepenz.markdown.model.rememberMarkdownState(section.markdown, immediate = true),
            modifier = Modifier.fillMaxWidth(),
          )
          is Dashboard.ItemList -> ItemListView(section)
          is Dashboard.Progress -> ProgressView(section)
          is Dashboard.Timeline -> TimelineView(section)
          is Dashboard.Gallery -> GalleryView(section, today)
          is Dashboard.Calendar -> CalendarView(section, today)
          is Dashboard.Form -> FormView(section, origin)
          else -> Unit
        }
      }
    }
  }
}

@Composable
private fun SectionTitle(text: String, modifier: Modifier = Modifier) {
  Text(text, style = MaterialTheme.typography.titleMedium, modifier = modifier)
}

@Composable
private fun Caption(text: String) {
  Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** Stat tiles two to a row, each row as tall as its tallest tile; one left over spans its row. */
@Composable
internal fun StatGrid(stats: List<Dashboard.Stat>, columns: Int = 2, compact: Boolean = false) {
  Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    stats.chunked(columns).forEach { row ->
      Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        // A last tile on its own takes the whole row rather than leaving half of it empty.
        row.forEach { StatTile(it, compact, Modifier.weight(1f).fillMaxHeight()) }
      }
    }
  }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun StatTile(stat: Dashboard.Stat, compact: Boolean, modifier: Modifier = Modifier) {
  val colors = MaterialTheme.colorScheme
  Surface(
    color = if (compact) colors.surfaceContainerHighest else colors.surfaceContainerHigh,
    shape = RoundedCornerShape(if (compact) 16.dp else 24.dp),
    modifier = modifier.semantics(mergeDescendants = true) {
      contentDescription = listOfNotNull(stat.label, stat.value, stat.delta).joinToString(", ")
    },
  ) {
    Column(Modifier.padding(if (compact) 10.dp else 16.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
      Text(stat.label, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
      Text(
        stat.value,
        style = (if (compact) MaterialTheme.typography.titleLargeEmphasized else MaterialTheme.typography.headlineMediumEmphasized).merge(tabular),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
      if (stat.delta != null || stat.trend != null) {
        val tone = toneColors(stat.tone)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
          val icon = when (stat.trend) {
            "up" -> R.drawable.ic_trending_up
            "down" -> R.drawable.ic_trending_down
            "flat" -> R.drawable.ic_trending_flat
            else -> null
          }
          icon?.let { Icon(painterResource(it), null, Modifier.size(16.dp), tint = if (stat.tone == Tone.Neutral) colors.onSurfaceVariant else tone.strong) }
          stat.delta?.let {
            Text(it, style = MaterialTheme.typography.labelMedium.merge(tabular), color = if (stat.tone == Tone.Neutral) colors.onSurfaceVariant else tone.strong, maxLines = 1)
          }
        }
      }
      if (!compact) stat.caption?.let { Caption(it) }
    }
  }
}

@Composable
private fun Callout(c: Dashboard.Callout) {
  val tone = toneColors(c.tone)
  val icon = when (c.tone) {
    Tone.Good -> R.drawable.ic_check_circle
    Tone.Bad -> R.drawable.ic_error
    Tone.Warning -> R.drawable.ic_warning
    Tone.Neutral -> R.drawable.ic_info
  }
  Surface(color = tone.container, contentColor = tone.onContainer, shape = MaterialTheme.shapes.extraLarge, modifier = Modifier.fillMaxWidth()) {
    Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
      Icon(painterResource(icon), null, Modifier.size(24.dp))
      Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        c.title?.let { Text(it, style = MaterialTheme.typography.titleSmall) }
        Text(c.text, style = MaterialTheme.typography.bodyMedium)
      }
    }
  }
}

/** Rounds [max] up to 1, 2, 2.5 or 5 times a power of ten, for gridlines on round numbers. */
internal fun niceCeiling(max: Double): Double {
  if (max <= 0) return 1.0
  val p = 10.0.pow(floor(log10(max)))
  val f = max / p
  val step = listOf(1.0, 2.0, 2.5, 5.0, 10.0).first { it >= f - 1e-9 }
  return step * p
}

/**
 * The top of a chart's axis for values up to [max]: four even gridline steps, each a round number,
 * and whole numbers when the values are ([whole]), so a count never reads 1.25.
 */
internal fun axisTop(max: Double, whole: Boolean): Double {
  if (max <= 0) return 4.0
  val p = 10.0.pow(floor(log10(max / 4)))
  var step = listOf(1.0, 1.5, 2.0, 2.5, 3.0, 4.0, 5.0, 6.0, 8.0, 10.0).first { it * p >= max / 4 - 1e-9 } * p
  if (whole) step = ceil(step).coerceAtLeast(1.0)
  return step * 4
}

/** A bar, stacked bar, line or area chart. Tap or drag across it to read a point's values. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChartView(chart: Dashboard.Chart) {
  val colors = MaterialTheme.colorScheme
  val seriesColors = seriesColors(chart.series)
  val measurer = rememberTextMeasurer()
  val labelStyle = MaterialTheme.typography.labelSmall.copy(color = colors.onSurfaceVariant)
  var selected by remember(chart) { mutableStateOf<Int?>(null) }
  val grow = remember(chart) { Animatable(0f) }
  val spec = MaterialTheme.motionScheme.slowSpatialSpec<Float>()
  LaunchedEffect(chart) { grow.animateTo(1f, spec) }
  val n = chart.x.size
  val stacked = chart.style == "stacked"
  val top = axisTop(
    if (stacked) (0 until n).maxOf { i -> chart.series.sumOf { (it.values[i] ?: 0.0).coerceAtLeast(0.0) } }
    else chart.series.maxOf { s -> s.values.maxOf { it ?: 0.0 } },
    whole = chart.series.all { s -> s.values.all { it == null || it == floor(it) } },
  )

  Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    // What the selected point holds, or the legend.
    val sel = selected
    if (sel != null) {
      Text(
        chart.x[sel] + "  " + chart.series.joinToString("  ·  ") { s -> s.name + " " + (s.values[sel]?.let(::formatNumber) ?: "–") + chart.unit.orEmpty() },
        style = MaterialTheme.typography.labelLarge.merge(tabular),
        maxLines = 2,
      )
    } else if (chart.series.size > 1) {
      FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        chart.series.forEachIndexed { i, s ->
          Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(Modifier.size(10.dp).clip(CircleShape).background(seriesColors[i]))
            Text(s.name, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
          }
        }
      }
    } else {
      Text("Tap a point to read it", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
    }
    Canvas(
      Modifier.fillMaxWidth().height(200.dp).testTag("dashboard-chart")
        .semantics { contentDescription = (chart.title ?: "Chart") + ", ${chart.series.size} series over $n points" }
        .pointerInput(chart) {
          detectTapGestures { o -> selected = pointAt(o.x, size.width.toFloat(), 40.dp.toPx(), n).takeIf { it != selected } }
        }
        .pointerInput(chart) {
          detectHorizontalDragGestures(onDragEnd = {}) { change, _ -> selected = pointAt(change.position.x, size.width.toFloat(), 40.dp.toPx(), n) }
        },
    ) {
      val axisW = 40.dp.toPx()
      val bottomH = 20.dp.toPx()
      val plotW = size.width - axisW
      val plotH = size.height - bottomH
      fun y(v: Double) = (plotH - (v / top * plotH * grow.value)).toFloat()
      // Gridlines and their values.
      for (g in 0..4) {
        val v = top * g / 4
        val gy = plotH - (plotH * g / 4)
        drawLine(colors.outlineVariant, Offset(axisW, gy), Offset(size.width, gy), strokeWidth = 1.dp.toPx())
        val t = measurer.measure(formatNumber(v), labelStyle)
        drawText(t, topLeft = Offset(axisW - t.size.width - 6.dp.toPx(), (gy - t.size.height / 2f).coerceIn(0f, plotH - t.size.height)))
      }
      val band = plotW / n
      sel?.let { drawRoundRect(colors.surfaceContainerHighest, Offset(axisW + band * it, 0f), Size(band, plotH), CornerRadius(6.dp.toPx())) }
      when (chart.style) {
        "line", "area" -> chart.series.forEachIndexed { si, s ->
          val path = Path()
          var started = false
          val pts = ArrayList<Offset>()
          s.values.forEachIndexed { i, v ->
            v ?: return@forEachIndexed
            val p = Offset(axisW + band * (i + 0.5f), y(v))
            pts += p
            if (!started) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y)
            started = true
          }
          if (chart.style == "area" && pts.size > 1) {
            val fill = Path().apply {
              addPath(path)
              lineTo(pts.last().x, plotH)
              lineTo(pts.first().x, plotH)
              close()
            }
            drawPath(fill, seriesColors[si].copy(alpha = 0.18f))
          }
          drawPath(path, seriesColors[si], style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
          if (n <= 40 || sel != null) {
            pts.forEach { p -> drawCircle(seriesColors[si], if (n <= 40) 3.dp.toPx() else 0f, p) }
          }
          sel?.let { i -> s.values[i]?.let { v -> drawCircle(seriesColors[si], 5.dp.toPx(), Offset(axisW + band * (i + 0.5f), y(v))) } }
        }
        else -> {
          val gap = (band * 0.2f).coerceAtMost(8.dp.toPx())
          val inner = band - gap
          val radius = CornerRadius((inner / (if (stacked) 1 else chart.series.size) / 3f).coerceAtMost(6.dp.toPx()))
          for (i in 0 until n) {
            val x0 = axisW + band * i + gap / 2
            if (stacked) {
              // One bar, rounded at the top only, cut into its parts with a hairline between them.
              val last = chart.series.indexOfLast { (it.values[i] ?: 0.0) > 0 }
              var base = 0.0
              chart.series.forEachIndexed { si, s ->
                val v = (s.values[i] ?: 0.0).coerceAtLeast(0.0)
                if (v > 0) {
                  val yTop = y(base + v)
                  val yBottom = y(base) - if (base > 0) 1.5.dp.toPx() else 0f
                  val h = (yBottom - yTop).coerceAtLeast(1f)
                  if (si == last) {
                    val path = Path().apply {
                      addRoundRect(androidx.compose.ui.geometry.RoundRect(androidx.compose.ui.geometry.Rect(Offset(x0, yTop), Size(inner, h)), topLeft = radius, topRight = radius))
                    }
                    drawPath(path, seriesColors[si])
                  } else {
                    drawRect(seriesColors[si], Offset(x0, yTop), Size(inner, h))
                  }
                  base += v
                }
              }
            } else {
              val w = inner / chart.series.size
              chart.series.forEachIndexed { si, s ->
                val v = (s.values[i] ?: return@forEachIndexed).coerceAtLeast(0.0)
                val yTop = y(v)
                drawRoundRect(seriesColors[si], Offset(x0 + w * si, yTop), Size((w - 1.dp.toPx()).coerceAtLeast(1f), plotH - yTop), radius)
              }
            }
          }
        }
      }
      // Up to six x labels, evenly spread.
      val every = ceil(n / 6.0).toInt().coerceAtLeast(1)
      // One that would run into the label before it is left out.
      var end = Float.NEGATIVE_INFINITY
      for (i in 0 until n step every) {
        val t = measurer.measure(chart.x[i], labelStyle, maxLines = 1, overflow = TextOverflow.Ellipsis, constraints = androidx.compose.ui.unit.Constraints(maxWidth = (band * every).toInt().coerceAtLeast(1)))
        val cx = axisW + band * (i + 0.5f)
        val left = (cx - t.size.width / 2f).coerceIn(axisW, size.width - t.size.width)
        if (left < end + 8.dp.toPx()) continue
        drawText(t, topLeft = Offset(left, plotH + 4.dp.toPx()))
        end = left + t.size.width
      }
    }
    chart.caption?.let { Caption(it) }
  }
}

/** The point under [x], on a plot [axisW] in from the left of a [width]-wide chart of [n] points. */
internal fun pointAt(x: Float, width: Float, axisW: Float, n: Int): Int? {
  if (n == 0 || x < axisW || width <= axisW) return null
  return ((x - axisW) / ((width - axisW) / n)).toInt().coerceIn(0, n - 1)
}

private fun cellText(e: JsonElement?): String? = when (e) {
  is JsonPrimitive -> e.contentOrNull
  is JsonObject -> (e["value"] as? JsonPrimitive)?.contentOrNull ?: (e["text"] as? JsonPrimitive)?.contentOrNull
  else -> null
}

private fun cellNumber(e: JsonElement?): Double? = when (e) {
  is JsonPrimitive -> e.doubleOrNull ?: e.contentOrNull?.trim()?.trimEnd('%')?.replace(",", "")?.toDoubleOrNull()
  is JsonObject -> cellNumber(e["value"])
  else -> null
}

private fun cellTone(e: JsonElement?): Tone? = (e as? JsonObject)?.let { Dashboard.tone((it["tone"] as? JsonPrimitive)?.contentOrNull) }

private fun Dashboard.Column.width(): Dp = when (format) {
  "number", "percent", "delta" -> 76.dp
  "status" -> 112.dp
  "bar" -> 140.dp
  "mono" -> 120.dp
  else -> 168.dp
}

private fun Dashboard.Column.numeric() = format in setOf("number", "percent", "delta", "bar")

/** A table that scrolls sideways when it's wide, with the first rows shown and the rest on request. */
@Composable
private fun TableView(table: Dashboard.Table) {
  val colors = MaterialTheme.colorScheme
  var all by rememberSaveable { mutableStateOf(false) }
  val shown = if (all) table.rows else table.rows.take(12)
  val maxes = remember(table) {
    table.columns.mapIndexed { i, c -> c.max ?: table.rows.maxOfOrNull { cellNumber(it[i]) ?: 0.0 } ?: 1.0 }
  }
  Column(Modifier.testTag("dashboard-table")) {
    Column(Modifier.horizontalScroll(rememberScrollState())) {
      Row(Modifier.padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        table.columns.forEach { c ->
          Text(
            c.label,
            style = MaterialTheme.typography.labelMedium,
            color = colors.onSurfaceVariant,
            // A bar column's header sits over its bars, where it's seen without scrolling.
            textAlign = if (c.numeric() && c.format != "bar") TextAlign.End else TextAlign.Start,
            maxLines = 2,
            modifier = Modifier.width(c.width()),
          )
        }
      }
      shown.forEach { row ->
        HorizontalDivider(color = colors.outlineVariant)
        Row(Modifier.heightIn(min = 40.dp).padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
          table.columns.forEachIndexed { i, c -> Cell(c, row[i], maxes[i], Modifier.width(c.width())) }
        }
      }
    }
    if (table.rows.size > shown.size || all && table.rows.size > 12) {
      TextButton(onClick = { all = !all }) { Text(if (all) "Show fewer" else "Show all ${table.rows.size} rows") }
    }
    table.caption?.let { Caption(it) }
  }
}

@Composable
private fun Cell(c: Dashboard.Column, e: JsonElement?, max: Double, modifier: Modifier) {
  val colors = MaterialTheme.colorScheme
  val text = cellText(e)
  if (text == null) {
    Text("–", color = colors.onSurfaceVariant, textAlign = if (c.numeric()) TextAlign.End else TextAlign.Start, modifier = modifier)
    return
  }
  val body = MaterialTheme.typography.bodyMedium
  when (c.format) {
    "status" -> Box(modifier) {
      val tone = toneColors(cellTone(e) ?: Dashboard.statusTone(text))
      Surface(color = tone.container, contentColor = tone.onContainer, shape = CircleShape) {
        Text(text, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp))
      }
    }
    "bar" -> Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      val v = cellNumber(e) ?: 0.0
      val tone = cellTone(e)?.let { toneColors(it).strong } ?: colors.primary
      Box(Modifier.weight(1f).height(8.dp).clip(CircleShape).background(colors.surfaceContainerHighest)) {
        Box(Modifier.fillMaxWidth((v / max.coerceAtLeast(1e-9)).toFloat().coerceIn(0f, 1f)).fillMaxHeight().clip(CircleShape).background(tone))
      }
      Text(cellNumber(e)?.let(::formatNumber) ?: text, style = body.merge(tabular), textAlign = TextAlign.End, maxLines = 1, modifier = Modifier.width(44.dp))
    }
    "number", "percent" -> Text(
      (cellNumber(e)?.let(::formatNumber) ?: text) + if (c.format == "percent" && !text.endsWith("%")) "%" else "",
      style = body.merge(tabular),
      color = cellTone(e)?.let { toneColors(it).strong } ?: Color.Unspecified,
      textAlign = TextAlign.End,
      maxLines = 1,
      modifier = modifier,
    )
    "delta" -> {
      val v = cellNumber(e)
      val tone = cellTone(e) ?: when {
        v == null || v == 0.0 -> Tone.Neutral
        v > 0 -> Tone.Good
        else -> Tone.Bad
      }
      Text(
        v?.let { (if (it > 0) "+" else "") + formatNumber(it) } ?: text,
        style = body.merge(tabular),
        color = if (tone == Tone.Neutral) colors.onSurfaceVariant else toneColors(tone).strong,
        textAlign = TextAlign.End,
        maxLines = 1,
        modifier = modifier,
      )
    }
    "mono" -> Text(text, style = body.copy(fontFamily = FontFamily.Monospace), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = modifier)
    else -> Text(text, style = body, color = cellTone(e)?.let { toneColors(it).strong } ?: Color.Unspecified, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = modifier)
  }
}

@Composable
private fun ToneDot(tone: Tone?, modifier: Modifier = Modifier) {
  Box(modifier.size(10.dp).clip(CircleShape).background(tone?.let { toneColors(it).strong } ?: MaterialTheme.colorScheme.outline))
}

@Composable
private fun ItemListView(list: Dashboard.ItemList) {
  Column {
    list.items.forEachIndexed { i, item ->
      if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
      Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        ToneDot(item.tone)
        Column(Modifier.weight(1f)) {
          Text(item.title, style = MaterialTheme.typography.bodyLarge)
          item.subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        item.meta?.let { Text(it, style = MaterialTheme.typography.labelMedium.merge(tabular), color = MaterialTheme.colorScheme.onSurfaceVariant) }
      }
    }
  }
}

@Composable
private fun ProgressView(p: Dashboard.Progress) {
  Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
    p.items.forEach { b ->
      val tone = toneColors(b.tone)
      Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row {
          Text(b.label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
          Text(b.caption ?: "${(b.value * 100).toInt()}%", style = MaterialTheme.typography.labelLarge.merge(tabular), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        LinearProgressIndicator(
          progress = { b.value.toFloat() },
          color = if (b.tone == Tone.Neutral) MaterialTheme.colorScheme.primary else tone.strong,
          trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
          modifier = Modifier.fillMaxWidth().height(8.dp),
        )
      }
    }
  }
}

@Composable
private fun TimelineView(t: Dashboard.Timeline) {
  val line = MaterialTheme.colorScheme.outlineVariant
  Column {
    t.items.forEachIndexed { i, e ->
      Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.width(12.dp).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
          Spacer(Modifier.height(6.dp))
          ToneDot(e.tone.takeIf { it != Tone.Neutral } ?: Tone.Neutral)
          if (i < t.items.lastIndex) Box(Modifier.width(2.dp).weight(1f).background(line))
        }
        Column(Modifier.weight(1f).padding(bottom = 14.dp)) {
          e.time?.let { Text(it, style = MaterialTheme.typography.labelSmall.merge(tabular), color = MaterialTheme.colorScheme.onSurfaceVariant) }
          Text(e.title, style = MaterialTheme.typography.titleSmall)
          e.text?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
      }
    }
  }
}
