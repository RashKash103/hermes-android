package io.github.rashkash103.hermes.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.runtime.Composable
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
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionStartActivity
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
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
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
import java.time.LocalDate
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

/** One release on the widget, from the Releases dashboard's "Coming up" covers. */
@Serializable
data class WidgetRelease(val title: String, val subtitle: String = "", val date: String? = null, val badge: String? = null, val image: String? = null)

/**
 * What the Releases widget shows, saved so it draws without the network. [tracking] false: Hermes
 * keeps no release tracker yet. Countdowns are worked out when it draws, so they stay right
 * between refreshes.
 */
@Serializable
data class ReleasesSnapshot(
  val paired: Boolean = false,
  val tracking: Boolean = false,
  val upcoming: List<WidgetRelease> = emptyList(),
  val updatedAt: Long = 0,
  val stale: Boolean = false,
) {
  companion object {
    const val ARTIFACT_ID = "releases"
    const val MAX = 8

    /** From the dashboard the plugin's releases tool draws; null content: no tracker yet. */
    fun of(content: String?, now: Long): ReleasesSnapshot {
      val dashboard = content?.let { Dashboard.parse(it) } ?: return ReleasesSnapshot(paired = true, updatedAt = now)
      val galleries = dashboard.sections.filterIsInstance<Dashboard.Gallery>()
      val coming = galleries.firstOrNull { it.title == "Coming up" } ?: galleries.firstOrNull()
      return ReleasesSnapshot(
        paired = true,
        tracking = true,
        upcoming = coming?.items.orEmpty().take(MAX).map { WidgetRelease(it.title, it.subtitle.orEmpty(), it.date?.toString(), it.badge, it.image) },
        updatedAt = now,
      )
    }
  }
}

/** The saved snapshot, as one JSON file in the app's own storage. */
class ReleasesStore(private val file: File) {
  fun read(): ReleasesSnapshot = try {
    if (file.exists()) GatewayJson.decodeFromString(file.readText()) else ReleasesSnapshot()
  } catch (e: Exception) {
    ReleasesSnapshot()
  }

  fun write(snapshot: ReleasesSnapshot) {
    val tmp = File(file.parentFile, file.name + ".tmp")
    tmp.writeText(GatewayJson.encodeToString(ReleasesSnapshot.serializer(), snapshot))
    if (!tmp.renameTo(file)) {
      file.writeText(tmp.readText())
      tmp.delete()
    }
  }

  companion object {
    fun of(context: Context) = ReleasesStore(File(context.filesDir, "widget-releases.json"))
  }
}

/**
 * The Releases widget: what's coming out that the user follows, with covers and countdowns, from
 * the release tracker Hermes keeps with the plugin's releases tool. Covers come from the app's own
 * picture cache (what the dashboard already showed): the widget fetches nothing.
 */
class ReleasesWidget : GlanceAppWidget() {
  override val sizeMode = SizeMode.Responsive(setOf(COMPACT, SHORT, MEDIUM))

  override val previewSizeMode = SizeMode.Responsive(setOf(MEDIUM))

  override suspend fun provideGlance(context: Context, id: GlanceId) {
    val snapshot = ReleasesStore.of(context).read()
    val covers = covers(context, snapshot)
    provideContent {
      GlanceTheme { ReleasesContent(context, snapshot, covers, LocalDate.now()) }
    }
  }

  override suspend fun providePreview(context: Context, widgetCategory: Int) {
    provideContent {
      GlanceTheme { ReleasesContent(context, SAMPLE, emptyMap(), SAMPLE_TODAY) }
    }
  }

  companion object {
    val COMPACT = DpSize(180.dp, 56.dp)
    /** Two rows high: the list, without the title bar. */
    val SHORT = DpSize(250.dp, 100.dp)
    val MEDIUM = DpSize(250.dp, 180.dp)
    private const val COVER_PX = 180

    internal val SAMPLE_TODAY: LocalDate = LocalDate.of(2026, 12, 20)
    internal val SAMPLE = ReleasesSnapshot(
      paired = true,
      tracking = true,
      upcoming = listOf(
        WidgetRelease("Severance", "Show · Season 3", "2026-12-20"),
        WidgetRelease("The Winds of Winter", "Book", "2026-12-21"),
        WidgetRelease("Dune: Part Three", "Film · IMAX", "2026-12-29"),
        WidgetRelease("Hollow Knight: Silksong DLC", "Game", badge = "TBA"),
      ),
    )

    /** Each cover the app has already fetched, small: a widget's views have little memory. */
    private suspend fun covers(context: Context, s: ReleasesSnapshot): Map<String, Bitmap> = withContext(Dispatchers.IO) {
      val dir = File(context.cacheDir, "artifact-images")
      s.upcoming.mapNotNull { it.image }.distinct().mapNotNull { url ->
        val file = ArtifactImages.cachedFile(dir, url)
        if (!file.exists()) return@mapNotNull null
        runCatching { ArtifactImages.decode(file.readBytes(), COVER_PX) }.getOrNull()?.let { url to it }
      }.toMap()
    }
  }
}

class ReleasesWidgetReceiver : GlanceAppWidgetReceiver() {
  override val glanceAppWidget: GlanceAppWidget = ReleasesWidget()

  override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
    super.onUpdate(context, appWidgetManager, appWidgetIds)
    WidgetRefresh.enqueue(context)
  }

  override fun onEnabled(context: Context) {
    super.onEnabled(context)
    WidgetRefresh.startPeriodic(context)
  }

  override fun onDisabled(context: Context) {
    super.onDisabled(context)
    WidgetRefresh.stopUnlessPlaced(context)
  }
}

/** Opens the app on Threads, where the tracker is pinned. */
private fun openApp(context: Context): Action =
  actionStartActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

/** "Today", "In 9 days" and so on, or the tile's own badge ("TBA"). */
internal fun releaseLabel(r: WidgetRelease, today: LocalDate, locale: Locale = Locale.getDefault()): String? =
  r.badge ?: r.date?.let { Dashboard.date(it) }?.let { countdown(it, today, locale) }

@Composable
private fun ReleasesContent(context: Context, s: ReleasesSnapshot, covers: Map<String, Bitmap>, today: LocalDate) {
  val height = LocalSize.current.height
  if (height < ReleasesWidget.SHORT.height) {
    CompactRelease(context, s, today)
    return
  }
  val short = height < ReleasesWidget.MEDIUM.height
  Scaffold(
    titleBar = if (short) null else ({ TitleBar(startIcon = ImageProvider(R.drawable.ic_calendar_month), title = "Releases") }),
    modifier = GlanceModifier.clickable(openApp(context)),
  ) {
    if (short) Spacer(GlanceModifier.height(12.dp))
    when {
      !s.paired -> Note(context, "Open Hermes to pair it with your bridge.")
      !s.tracking -> Note(context, if (s.stale) "Couldn't reach the bridge." else "Ask Hermes to track a release, and it shows here.")
      s.upcoming.isEmpty() -> Note(context, "Nothing coming up.")
      else -> LazyColumn(GlanceModifier.fillMaxSize()) {
        items(s.upcoming, itemId = { (it.title + it.date).hashCode().toLong() }) { r ->
          ReleaseRow(context, r, r.image?.let { covers[it] }, today)
        }
        if (s.stale) item { Note(context, "Couldn't reach the bridge; this may be old.") }
      }
    }
  }
}

@Composable
private fun ReleaseRow(context: Context, r: WidgetRelease, cover: Bitmap?, today: LocalDate) {
  val label = releaseLabel(r, today)
  val out = r.date?.let { Dashboard.date(it) }?.let { !it.isAfter(today) } == true
  Column(GlanceModifier.fillMaxWidth().padding(bottom = 6.dp)) {
    Row(
      GlanceModifier.fillMaxWidth().background(GlanceTheme.colors.surfaceVariant).cornerRadius(16.dp)
        .padding(8.dp).clickable(openApp(context))
        .semantics { contentDescription = listOfNotNull(r.title, r.subtitle.ifEmpty { null }, label).joinToString(", ") },
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Cover(r, cover)
      Spacer(GlanceModifier.width(12.dp))
      Column(GlanceModifier.defaultWeight()) {
        Text(r.title, style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = 14.sp, fontWeight = FontWeight.Medium), maxLines = 2)
        if (r.subtitle.isNotEmpty()) {
          Text(r.subtitle, style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 12.sp), maxLines = 1)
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
          modifier = GlanceModifier.background(if (out) GlanceTheme.colors.primary else GlanceTheme.colors.secondaryContainer)
            .cornerRadius(12.dp).padding(horizontal = 10.dp, vertical = 4.dp),
        )
      }
    }
  }
}

/** The cover, or its title's first letter on a tonal tile until the app has fetched it. */
@Composable
private fun Cover(r: WidgetRelease, cover: Bitmap?) {
  val size = GlanceModifier.size(width = 40.dp, height = 56.dp).cornerRadius(10.dp)
  if (cover != null) {
    Image(ImageProvider(cover), contentDescription = null, contentScale = ContentScale.Crop, modifier = size)
  } else {
    Box(size.background(GlanceTheme.colors.tertiaryContainer), contentAlignment = Alignment.Center) {
      Text(
        r.title.take(1).uppercase(),
        style = TextStyle(color = GlanceTheme.colors.onTertiaryContainer, fontSize = 18.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center),
      )
    }
  }
}

/** A short strip: the next release and how long until it's out. */
@Composable
private fun CompactRelease(context: Context, s: ReleasesSnapshot, today: LocalDate) {
  val next = s.upcoming.firstOrNull()
  Row(
    GlanceModifier.fillMaxSize().background(GlanceTheme.colors.widgetBackground).cornerRadius(28.dp)
      .padding(horizontal = 16.dp).clickable(openApp(context)),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Image(
      ImageProvider(R.drawable.ic_calendar_month),
      contentDescription = null,
      colorFilter = ColorFilter.tint(GlanceTheme.colors.primary),
      modifier = GlanceModifier.size(24.dp),
    )
    Spacer(GlanceModifier.width(10.dp))
    Text(
      when {
        !s.paired -> "Pair Hermes"
        next == null -> "No releases tracked"
        else -> next.title
      },
      style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = 15.sp, fontWeight = FontWeight.Medium),
      maxLines = 1,
      modifier = GlanceModifier.defaultWeight(),
    )
    next?.let { releaseLabel(it, today) }?.let {
      Text(it, style = TextStyle(color = GlanceTheme.colors.primary, fontSize = 13.sp, fontWeight = FontWeight.Medium), maxLines = 1)
    }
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
