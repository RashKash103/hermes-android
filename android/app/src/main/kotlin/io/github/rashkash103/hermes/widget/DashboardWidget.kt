package io.github.rashkash103.hermes.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalSize
import androidx.glance.action.Action
import androidx.glance.action.ActionParameters
import androidx.glance.action.clickable
import androidx.glance.appwidget.CircularProgressIndicator
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.components.CircleIconButton
import androidx.glance.appwidget.components.Scaffold
import androidx.glance.appwidget.components.TitleBar
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.lazy.items
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.ContentScale
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxHeight
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import io.github.rashkash103.hermes.MainActivity
import io.github.rashkash103.hermes.R
import io.github.rashkash103.hermes.core.rpc.GatewayJson
import io.github.rashkash103.hermes.data.ArtifactImages
import io.github.rashkash103.hermes.ui.artifacts.Dashboard
import io.github.rashkash103.hermes.ui.artifacts.countdown
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

/** A gallery tile on the widget: a cover, what it is, and a date that counts down. */
@Serializable
data class WidgetTile(val title: String, val subtitle: String = "", val date: String? = null, val badge: String? = null, val image: String? = null)

/** A headline figure. */
@Serializable
data class WidgetStat(val label: String, val value: String, val delta: String? = null)

/** A row from a list, timeline or progress section. */
@Serializable
data class WidgetRow(val title: String, val text: String = "", val meta: String? = null)

/**
 * What one Dashboard widget shows, saved so it draws without the network: the headline figures,
 * covers and rows of the pinned dashboard it was pointed at. Countdowns are worked out when it
 * draws, so they stay right between refreshes. [found] false: the dashboard isn't there (yet).
 */
@Serializable
data class WidgetDashboard(
  val paired: Boolean = false,
  val artifactId: String? = null,
  val title: String = "",
  val found: Boolean = false,
  val stats: List<WidgetStat> = emptyList(),
  val tiles: List<WidgetTile> = emptyList(),
  val rows: List<WidgetRow> = emptyList(),
  val updatedAt: Long = 0,
  val stale: Boolean = false,
  /** Its refresh button was pressed and the answer hasn't come. */
  val busy: Boolean = false,
  /** When what it shows was drawn: its script's last run, or its last revision. Milliseconds. */
  val drawnAt: Long? = null,
  /** Why its script gave nothing newer. */
  val problem: String? = null,
) {
  companion object {
    const val MAX = 8

    /** From what the bridge answered; null: not there. */
    internal fun of(artifactId: String, a: io.github.rashkash103.hermes.core.bridge.StoredArtifact?, oldTitle: String, now: Long): WidgetDashboard =
      of(artifactId, a?.title ?: oldTitle, a?.content?.takeIf { a.kind == "dashboard" }, now)
        .copy(drawnAt = (a?.refreshedAt ?: a?.updatedAt)?.let { (it * 1000).toLong() }, problem = a?.problem)

    /** From a dashboard's JSON; null content: not there. Its first stats, gallery and list-like section. */
    fun of(artifactId: String, title: String, content: String?, now: Long): WidgetDashboard {
      val d = content?.let { Dashboard.parse(it) }
        ?: return WidgetDashboard(paired = true, artifactId = artifactId, title = title, updatedAt = now)
      val sections = d.sections
      val stats = sections.firstNotNullOfOrNull { it as? Dashboard.Stats }?.items.orEmpty().take(4)
        .map { WidgetStat(it.label, it.value, it.delta) }
      val galleries = sections.filterIsInstance<Dashboard.Gallery>()
      // The first gallery that's still to come, when one says so; else the first.
      val gallery = galleries.firstOrNull { it.items.any { t -> t.date != null || t.badge != null } } ?: galleries.firstOrNull()
      val tiles = gallery?.items.orEmpty().take(MAX).map { WidgetTile(it.title, it.subtitle.orEmpty(), it.date?.toString(), it.badge, it.image) }
      val rows = sections.firstNotNullOfOrNull { s ->
        when (s) {
          is Dashboard.ItemList -> s.items.map { WidgetRow(it.title, it.subtitle.orEmpty(), it.meta) }
          is Dashboard.Timeline -> s.items.map { WidgetRow(it.title, it.text.orEmpty(), it.time) }
          is Dashboard.Progress -> s.items.map { WidgetRow(it.label, it.caption.orEmpty(), "${(it.value * 100).toInt().coerceIn(0, 100)}%") }
          else -> null
        }?.takeIf { it.isNotEmpty() }
      }.orEmpty().take(MAX)
      return WidgetDashboard(true, artifactId, d.title ?: title, true, stats, tiles, rows, now)
    }
  }
}

/**
 * Each Dashboard widget's dashboard and saved snapshot, by its app widget id. The picker
 * ([DashboardWidgetConfigure]) chooses the dashboard; [WidgetRefresh] keeps the snapshot current.
 */
class DashboardWidgetStore(private val context: Context) {
  private val prefs = context.getSharedPreferences("dashboard-widgets", Context.MODE_PRIVATE)

  fun artifactId(widget: Int): String? = prefs.getString(widget.toString(), null)

  fun choose(widget: Int, artifactId: String) = prefs.edit().putString(widget.toString(), artifactId).apply()

  fun forget(widget: Int) {
    prefs.edit().remove(widget.toString()).apply()
    file(widget).delete()
  }

  fun read(widget: Int): WidgetDashboard? = try {
    file(widget).takeIf { it.exists() }?.let { GatewayJson.decodeFromString<WidgetDashboard>(it.readText()) }
  } catch (e: Exception) {
    null
  }

  fun write(widget: Int, snapshot: WidgetDashboard) {
    val f = file(widget)
    val tmp = File(f.parentFile, f.name + ".tmp")
    tmp.writeText(GatewayJson.encodeToString(WidgetDashboard.serializer(), snapshot))
    if (!tmp.renameTo(f)) {
      f.writeText(tmp.readText())
      tmp.delete()
    }
    WidgetChanges.bump()
  }

  private fun file(widget: Int) = File(context.filesDir, "widget-dashboard-$widget.json")
}

/**
 * A pinned dashboard on the home screen: its headline figures, its covers counting down (a release
 * tracker, say) and its first list. Covers come from the app's own picture cache, what the
 * dashboard already showed in the app: the widget fetches nothing.
 */
class DashboardWidget : GlanceAppWidget() {
  override val sizeMode = SizeMode.Responsive(setOf(COMPACT, SHORT, MEDIUM))

  override val previewSizeMode = SizeMode.Responsive(setOf(MEDIUM))

  override suspend fun provideGlance(context: Context, id: GlanceId) {
    val widget = GlanceAppWidgetManager(context).getAppWidgetId(id)
    val store = DashboardWidgetStore(context)
    suspend fun load(): Pair<WidgetDashboard, Map<String, Bitmap>> {
      val s = withContext(Dispatchers.IO) { store.read(widget) } ?: WidgetDashboard(artifactId = store.artifactId(widget))
      return s to covers(context, s)
    }
    val first = load()
    provideContent {
      val changes by WidgetChanges.count.collectAsState()
      val shown by produceState(first, changes) { value = load() }
      GlanceTheme { DashboardContent(context, shown.first, shown.second, LocalDate.now()) }
    }
  }

  override suspend fun providePreview(context: Context, widgetCategory: Int) {
    provideContent {
      GlanceTheme { DashboardContent(context, SAMPLE, emptyMap(), SAMPLE_TODAY) }
    }
  }

  companion object {
    val COMPACT = DpSize(180.dp, 56.dp)
    /** Two rows high: the content, without the title bar. */
    val SHORT = DpSize(250.dp, 100.dp)
    val MEDIUM = DpSize(250.dp, 180.dp)
    private const val COVER_PX = 180

    internal val SAMPLE_TODAY: LocalDate = LocalDate.of(2026, 12, 20)
    internal val SAMPLE = WidgetDashboard(
      paired = true,
      artifactId = "releases",
      title = "Releases",
      found = true,
      tiles = listOf(
        WidgetTile("Severance", "TV · Season 3", "2026-12-20"),
        WidgetTile("The Winds of Winter", "Book", "2026-12-21"),
        WidgetTile("Dune: Part Three", "Movie", "2026-12-29"),
        WidgetTile("Hollow Knight: Silksong DLC", "Game · PC", badge = "2027"),
      ),
    )

    /** Each cover the app has already fetched, small: a widget's views have little memory. */
    private suspend fun covers(context: Context, s: WidgetDashboard): Map<String, Bitmap> = withContext(Dispatchers.IO) {
      val dir = File(context.cacheDir, "artifact-images")
      s.tiles.mapNotNull { it.image }.distinct().mapNotNull { url ->
        val file = ArtifactImages.cachedFile(dir, url)
        if (!file.exists()) return@mapNotNull null
        runCatching { ArtifactImages.decode(file.readBytes(), COVER_PX) }.getOrNull()?.let { url to it }
      }.toMap()
    }
  }
}

class DashboardWidgetReceiver : GlanceAppWidgetReceiver() {
  override val glanceAppWidget: GlanceAppWidget = DashboardWidget()

  override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
    super.onUpdate(context, appWidgetManager, appWidgetIds)
    WidgetRefresh.enqueue(context)
  }

  override fun onEnabled(context: Context) {
    super.onEnabled(context)
    WidgetRefresh.startPeriodic(context)
  }

  override fun onDeleted(context: Context, appWidgetIds: IntArray) {
    super.onDeleted(context, appWidgetIds)
    val store = DashboardWidgetStore(context)
    appWidgetIds.forEach(store::forget)
  }

  override fun onDisabled(context: Context) {
    super.onDisabled(context)
    WidgetRefresh.stopUnlessPlaced(context)
  }
}

/** The refresh button: shows it's at work, then has [WidgetRefresh] run the dashboard's script. */
class RefreshDashboard : ActionCallback {
  override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
    val widget = GlanceAppWidgetManager(context).getAppWidgetId(glanceId)
    val store = DashboardWidgetStore(context)
    withContext(Dispatchers.IO) { store.read(widget)?.let { store.write(widget, it.copy(busy = true)) } }
    WidgetRefresh.press(context, widget)
    DashboardWidget().update(context, glanceId)
  }
}

/** "Updated 10:42", with the day when it wasn't today. Null when that isn't known. */
internal fun drawnLabel(drawnAt: Long?, now: Instant, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String? {
  val at = Instant.ofEpochMilli(drawnAt ?: return null).atZone(zone)
  val time = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale).format(at)
  val day = if (at.toLocalDate() == now.atZone(zone).toLocalDate()) "" else DateTimeFormatter.ofPattern("MMM d", locale).format(at) + ", "
  return "Updated $day$time"
}

/** Opens the app on Threads, where the dashboard is pinned. */
private fun openApp(context: Context): Action =
  actionStartActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

/** "Today", "In 9 days" and so on, or the tile's own badge ("TBA", "2027"). */
internal fun tileLabel(t: WidgetTile, today: LocalDate, locale: Locale = Locale.getDefault()): String? =
  t.badge ?: t.date?.let { Dashboard.date(it) }?.let { countdown(it, today, locale) }

@Composable
private fun DashboardContent(context: Context, s: WidgetDashboard, covers: Map<String, Bitmap>, today: LocalDate) {
  val height = LocalSize.current.height
  if (height < DashboardWidget.SHORT.height) {
    CompactLine(context, s, today)
    return
  }
  val short = height < DashboardWidget.MEDIUM.height
  Scaffold(
    titleBar = if (short) null else ({ TitleBar(startIcon = ImageProvider(R.drawable.ic_dashboard), title = s.title.ifEmpty { "Dashboard" }, actions = { if (s.paired) RefreshButton(s) }) }),
    modifier = GlanceModifier.clickable(openApp(context)),
  ) {
    // No title bar to hold the button there: it goes beside the list, which keeps its height.
    Row(GlanceModifier.fillMaxSize().padding(top = if (short) 12.dp else 0.dp)) {
      Box(GlanceModifier.defaultWeight().fillMaxHeight()) { DashboardList(context, s, covers, today) }
      if (short && s.paired) RefreshButton(s)
    }
  }
}

/** What it shows, or why there's nothing. */
@Composable
private fun DashboardList(context: Context, s: WidgetDashboard, covers: Map<String, Bitmap>, today: LocalDate) {
  when {
    !s.paired -> Note(context, "Open Hermes to pair it with your bridge.")
    !s.found -> Note(context, if (s.stale) "Couldn't reach the bridge." else "This dashboard isn't kept by Hermes' plugin yet.")
    s.stats.isEmpty() && s.tiles.isEmpty() && s.rows.isEmpty() -> Note(context, "Nothing to show here; open it in the app.")
    else -> LazyColumn(GlanceModifier.fillMaxSize()) {
      if (s.stats.isNotEmpty()) item { StatRow(context, s.stats) }
      items(s.tiles, itemId = { ("t" + it.title + it.date).hashCode().toLong() }) { t ->
        TileRow(context, t, t.image?.let { covers[it] }, today)
      }
      items(s.rows, itemId = { ("r" + it.title + it.meta).hashCode().toLong() }) { RowItem(context, it) }
      if (s.stale) item { Note(context, "Couldn't reach the bridge; this may be old.") }
      s.problem?.let { why -> item { Note(context, "Couldn't refresh: $why") } }
      drawnLabel(s.drawnAt, Instant.now())?.let { label ->
        item {
          Text(
            label,
            style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 12.sp),
            maxLines = 1,
            modifier = GlanceModifier.fillMaxWidth().padding(horizontal = 4.dp),
          )
        }
      }
    }
  }
}

@Composable
private fun RefreshButton(s: WidgetDashboard) {
  if (s.busy) {
    Box(GlanceModifier.size(48.dp).semantics { contentDescription = "Refreshing" }, contentAlignment = Alignment.Center) {
      CircularProgressIndicator(GlanceModifier.size(24.dp), color = GlanceTheme.colors.primary)
    }
  } else {
    CircleIconButton(
      imageProvider = ImageProvider(R.drawable.ic_refresh),
      contentDescription = "Refresh",
      onClick = actionRunCallback<RefreshDashboard>(),
      backgroundColor = null,
      contentColor = GlanceTheme.colors.onSurface,
    )
  }
}

@Composable
private fun StatRow(context: Context, stats: List<WidgetStat>) {
  // As many figures as fit without cutting their values short.
  val fit = (LocalSize.current.width.value / 120).toInt().coerceIn(1, stats.size)
  Row(GlanceModifier.fillMaxWidth().padding(bottom = 6.dp).clickable(openApp(context))) {
    stats.take(fit).forEachIndexed { i, st ->
      if (i > 0) Spacer(GlanceModifier.width(6.dp))
      Column(
        GlanceModifier.defaultWeight().background(GlanceTheme.colors.secondaryContainer).cornerRadius(16.dp)
          .padding(horizontal = 12.dp, vertical = 8.dp),
      ) {
        Text(st.label, style = TextStyle(color = GlanceTheme.colors.onSecondaryContainer, fontSize = 12.sp), maxLines = 1)
        Text(st.value, style = TextStyle(color = GlanceTheme.colors.onSecondaryContainer, fontSize = 20.sp, fontWeight = FontWeight.Medium), maxLines = 1)
        st.delta?.let { Text(it, style = TextStyle(color = GlanceTheme.colors.onSecondaryContainer, fontSize = 11.sp), maxLines = 1) }
      }
    }
  }
}

@Composable
private fun TileRow(context: Context, t: WidgetTile, cover: Bitmap?, today: LocalDate) {
  val label = tileLabel(t, today)
  val out = t.date?.let { Dashboard.date(it) }?.let { !it.isAfter(today) } == true
  Column(GlanceModifier.fillMaxWidth().padding(bottom = 6.dp)) {
    Row(
      GlanceModifier.fillMaxWidth().background(GlanceTheme.colors.surfaceVariant).cornerRadius(16.dp)
        .padding(8.dp).clickable(openApp(context))
        .semantics { contentDescription = listOfNotNull(t.title, t.subtitle.ifEmpty { null }, label).joinToString(", ") },
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Cover(t, cover)
      Spacer(GlanceModifier.width(12.dp))
      Column(GlanceModifier.defaultWeight()) {
        Text(t.title, style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = 14.sp, fontWeight = FontWeight.Medium), maxLines = 2)
        if (t.subtitle.isNotEmpty()) {
          Text(t.subtitle, style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 12.sp), maxLines = 1)
        }
      }
      if (label != null) {
        Spacer(GlanceModifier.width(8.dp))
        Text(
          label,
          style = TextStyle(
            color = if (out) GlanceTheme.colors.onPrimary else GlanceTheme.colors.onSecondaryContainer,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
          ),
          maxLines = 1,
          modifier = GlanceModifier.background(if (out) GlanceTheme.colors.primary else GlanceTheme.colors.secondaryContainer)
            .cornerRadius(12.dp).padding(horizontal = 10.dp, vertical = 4.dp),
        )
      }
    }
  }
}

/** The cover, or the title's first letter on a tonal tile until the app has fetched it. */
@Composable
private fun Cover(t: WidgetTile, cover: Bitmap?) {
  val size = GlanceModifier.size(width = 40.dp, height = 56.dp).cornerRadius(10.dp)
  if (cover != null) {
    Image(ImageProvider(cover), contentDescription = null, contentScale = ContentScale.Crop, modifier = size)
  } else {
    Box(size.background(GlanceTheme.colors.tertiaryContainer), contentAlignment = Alignment.Center) {
      Text(
        t.title.take(1).uppercase(),
        style = TextStyle(color = GlanceTheme.colors.onTertiaryContainer, fontSize = 18.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center),
      )
    }
  }
}

@Composable
private fun RowItem(context: Context, r: WidgetRow) {
  Column(GlanceModifier.fillMaxWidth().padding(bottom = 4.dp)) {
    Column(
      GlanceModifier.fillMaxWidth().background(GlanceTheme.colors.surfaceVariant).cornerRadius(16.dp)
        .padding(horizontal = 16.dp, vertical = 10.dp).clickable(openApp(context)),
    ) {
      Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(r.title, style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = 14.sp, fontWeight = FontWeight.Medium), maxLines = 1, modifier = GlanceModifier.defaultWeight())
        r.meta?.let { Spacer(GlanceModifier.width(8.dp)) }
        r.meta?.let { Text(it, style = TextStyle(color = GlanceTheme.colors.primary, fontSize = 12.sp, fontWeight = FontWeight.Medium), maxLines = 1) }
      }
      if (r.text.isNotEmpty()) Text(r.text, style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 13.sp), maxLines = 1)
    }
  }
}

/** A short strip: the next tile and its countdown, else the first figure, else the title. */
@Composable
private fun CompactLine(context: Context, s: WidgetDashboard, today: LocalDate) {
  val next = s.tiles.firstOrNull()
  val stat = s.stats.firstOrNull()
  Row(
    GlanceModifier.fillMaxSize().background(GlanceTheme.colors.widgetBackground).cornerRadius(28.dp)
      .padding(horizontal = 16.dp).clickable(openApp(context)),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Image(
      ImageProvider(R.drawable.ic_dashboard),
      contentDescription = null,
      colorFilter = ColorFilter.tint(GlanceTheme.colors.primary),
      modifier = GlanceModifier.size(24.dp),
    )
    Spacer(GlanceModifier.width(10.dp))
    Text(
      when {
        !s.paired -> "Pair Hermes"
        next != null -> next.title
        stat != null -> stat.label
        else -> s.title.ifEmpty { "Dashboard" }
      },
      style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = 15.sp, fontWeight = FontWeight.Medium),
      maxLines = 1,
      modifier = GlanceModifier.defaultWeight(),
    )
    (next?.let { tileLabel(it, today) } ?: stat?.value)?.let {
      Text(it, style = TextStyle(color = GlanceTheme.colors.primary, fontSize = 13.sp, fontWeight = FontWeight.Medium), maxLines = 1)
    }
    if (s.paired) RefreshButton(s)
  }
}

@Composable
private fun Note(context: Context, text: String) {
  Text(
    text,
    style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 14.sp),
    modifier = GlanceModifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp).clickable(openApp(context)),
  )
}
