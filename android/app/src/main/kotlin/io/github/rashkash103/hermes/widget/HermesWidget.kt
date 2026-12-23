package io.github.rashkash103.hermes.widget

import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import androidx.compose.runtime.produceState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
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
import androidx.glance.appwidget.components.CircleIconButton
import androidx.glance.appwidget.components.Scaffold
import androidx.glance.appwidget.components.TitleBar
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.lazy.items
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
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
import androidx.glance.text.TextStyle
import io.github.rashkash103.hermes.MainActivity
import io.github.rashkash103.hermes.R
import io.github.rashkash103.hermes.capture.NewThreadTile
import io.github.rashkash103.hermes.push.Notifier

/**
 * The home-screen widget: what needs the user, the Main thread's last reply, the newest threads,
 * and buttons for a new thread and for dictating one. It draws the saved [WidgetSnapshot];
 * [WidgetRefresh] keeps that current.
 */
class HermesWidget : GlanceAppWidget() {
  override val sizeMode = SizeMode.Responsive(setOf(COMPACT, MEDIUM))

  override val previewSizeMode = SizeMode.Responsive(setOf(MEDIUM))

  override suspend fun provideGlance(context: Context, id: GlanceId) {
    val store = WidgetStore.of(context)
    val first = store.read()
    provideContent {
      val changes by WidgetChanges.count.collectAsState()
      val snapshot by produceState(first, changes) { value = withContext(Dispatchers.IO) { store.read() } }
      GlanceTheme { WidgetContent(context, snapshot) }
    }
  }

  /** The widget picker's preview: sample content, not the user's. */
  override suspend fun providePreview(context: Context, widgetCategory: Int) {
    provideContent {
      GlanceTheme { WidgetContent(context, SAMPLE) }
    }
  }

  companion object {
    private const val PREVIEW_KEY = "preview_version_hermes_dashboard"
    val COMPACT = DpSize(180.dp, 56.dp)
    val MEDIUM = DpSize(250.dp, 150.dp)

    internal val SAMPLE = WidgetSnapshot(
      paired = true,
      needsYou = 1,
      main = WidgetThread("main", "Main", "Rain from 3pm. Two meetings, the first at 10."),
      recent = listOf(
        WidgetThread("a", "Clean up the build cache", "Freed 14 GB on the build box.", running = true),
        WidgetThread("b", "Flight to Lisbon", "Added the 9:40 flight to your calendar."),
      ),
    )

    /**
     * Gives the widget picker the generated preview, once per app version (Android rate-limits
     * it). Older launchers keep the static one.
     */
    suspend fun offerPreview(context: Context) {
      val prefs = context.getSharedPreferences("widget", Context.MODE_PRIVATE)
      val version = context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode
      // Keyed by the widgets offered too, so a new widget gets its preview without a version bump.
      if (prefs.getLong(PREVIEW_KEY, -1) == version) return
      val manager = androidx.glance.appwidget.GlanceAppWidgetManager(context)
      val ok = listOf(HermesWidgetReceiver::class, DashboardWidgetReceiver::class).all { receiver ->
        runCatching { manager.setWidgetPreviews(receiver) }.getOrNull() == androidx.glance.appwidget.GlanceAppWidgetManager.SET_WIDGET_PREVIEWS_RESULT_SUCCESS
      }
      if (ok) prefs.edit().putLong(PREVIEW_KEY, version).apply()
    }
  }
}

class HermesWidgetReceiver : GlanceAppWidgetReceiver() {
  override val glanceAppWidget: GlanceAppWidget = HermesWidget()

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

/** Opens the app on its thread list, which leads with what needs the user. */
private fun openApp(context: Context): Action =
  actionStartActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

private fun openThread(context: Context, sessionId: String): Action = actionStartActivity(
  Intent(context, MainActivity::class.java)
    .setAction(Notifier.ACTION_OPEN_THREAD)
    .putExtra(Notifier.EXTRA_SESSION_ID, sessionId)
    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
)

@Composable
private fun WidgetContent(context: Context, s: WidgetSnapshot) {
  val size = LocalSize.current
  if (size.height < HermesWidget.MEDIUM.height) {
    Compact(context, s)
    return
  }
  Scaffold(
    titleBar = {
      TitleBar(
        startIcon = ImageProvider(R.drawable.ic_chat_bubble),
        title = "Hermes",
        actions = { Actions(context) },
      )
    },
    modifier = GlanceModifier.clickable(openApp(context)),
  ) {
    if (!s.paired) {
      Message(context, "Open Hermes to pair it with your bridge.")
      return@Scaffold
    }
    LazyColumn(GlanceModifier.fillMaxSize()) {
      if (s.needsYou > 0) item { NeedsYou(context, s.needsYou) }
      s.main?.let { main -> item { MainCard(context, main) } }
      items(s.recent, itemId = { it.sessionId.hashCode().toLong() }) { RecentRow(context, it) }
      if (s.stale) item { Note("Couldn't reach the bridge; this may be old.") }
      if (s.main == null && s.recent.isEmpty() && s.needsYou == 0 && !s.stale) item { Note("No threads yet.") }
    }
  }
}

@Composable
private fun Actions(context: Context) {
  CircleIconButton(
    imageProvider = ImageProvider(R.drawable.ic_mic),
    contentDescription = "Dictate a new thread",
    onClick = actionStartActivity(NewThreadTile.voiceThreadIntent(context)),
    backgroundColor = null,
    contentColor = GlanceTheme.colors.onSurface,
  )
  CircleIconButton(
    imageProvider = ImageProvider(R.drawable.ic_auto_delete),
    contentDescription = "New temporary thread",
    onClick = actionStartActivity(NewThreadTile.temporaryThreadIntent(context)),
    backgroundColor = null,
    contentColor = GlanceTheme.colors.onSurface,
  )
  CircleIconButton(
    imageProvider = ImageProvider(R.drawable.ic_add),
    contentDescription = "New thread",
    onClick = actionStartActivity(NewThreadTile.newThreadIntent(context)),
    backgroundColor = GlanceTheme.colors.primary,
    contentColor = GlanceTheme.colors.onPrimary,
  )
  Spacer(GlanceModifier.width(8.dp))
}

/** A short strip: what needs the user, and the buttons. */
@Composable
private fun Compact(context: Context, s: WidgetSnapshot) {
  Row(
    GlanceModifier.fillMaxSize().background(GlanceTheme.colors.widgetBackground).cornerRadius(28.dp)
      .padding(horizontal = 12.dp).clickable(openApp(context)),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Image(
      ImageProvider(if (s.needsYou > 0) R.drawable.ic_notifications else R.drawable.ic_chat_bubble),
      contentDescription = null,
      colorFilter = ColorFilter.tint(if (s.needsYou > 0) GlanceTheme.colors.tertiary else GlanceTheme.colors.primary),
      modifier = GlanceModifier.size(24.dp),
    )
    Spacer(GlanceModifier.width(8.dp))
    Text(
      if (!s.paired) "Pair Hermes" else if (s.needsYou > 0) needsYouText(s.needsYou) else "Hermes",
      style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = 16.sp, fontWeight = FontWeight.Medium),
      maxLines = 1,
      modifier = GlanceModifier.defaultWeight(),
    )
    Actions(context)
  }
}

internal fun needsYouText(n: Int) = if (n == 1) "1 thing needs you" else "$n things need you"

@Composable
private fun NeedsYou(context: Context, n: Int) {
  Column(GlanceModifier.fillMaxWidth().padding(bottom = 8.dp)) {
    Row(
      GlanceModifier.fillMaxWidth().background(GlanceTheme.colors.tertiaryContainer).cornerRadius(20.dp)
        .padding(horizontal = 16.dp, vertical = 12.dp).clickable(openApp(context)),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Image(
        ImageProvider(R.drawable.ic_notifications),
        contentDescription = null,
        colorFilter = ColorFilter.tint(GlanceTheme.colors.onTertiaryContainer),
        modifier = GlanceModifier.size(20.dp),
      )
      Spacer(GlanceModifier.width(12.dp))
      Text(
        needsYouText(n),
        style = TextStyle(color = GlanceTheme.colors.onTertiaryContainer, fontSize = 15.sp, fontWeight = FontWeight.Medium),
      )
    }
  }
}

@Composable
private fun MainCard(context: Context, t: WidgetThread) {
  Column(GlanceModifier.fillMaxWidth().padding(bottom = 8.dp)) {
    Column(
      GlanceModifier.fillMaxWidth().background(GlanceTheme.colors.primaryContainer).cornerRadius(20.dp)
        .padding(horizontal = 16.dp, vertical = 12.dp).clickable(openThread(context, t.sessionId))
        .semantics { contentDescription = "Main: ${t.preview}" },
    ) {
      Text("Main", style = TextStyle(color = GlanceTheme.colors.onPrimaryContainer, fontSize = 13.sp, fontWeight = FontWeight.Bold))
      Spacer(GlanceModifier.height(2.dp))
      Text(
        t.preview.ifEmpty { "No reply yet." },
        style = TextStyle(color = GlanceTheme.colors.onPrimaryContainer, fontSize = 14.sp),
        maxLines = 3,
      )
    }
  }
}

@Composable
private fun RecentRow(context: Context, t: WidgetThread) {
  Column(GlanceModifier.fillMaxWidth().padding(bottom = 4.dp)) {
    Column(
      GlanceModifier.fillMaxWidth().background(GlanceTheme.colors.surfaceVariant).cornerRadius(16.dp)
        .padding(horizontal = 16.dp, vertical = 10.dp).clickable(openThread(context, t.sessionId)),
    ) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
          t.title,
          style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = 14.sp, fontWeight = FontWeight.Medium),
          maxLines = 1,
          modifier = GlanceModifier.defaultWeight(),
        )
        if (t.running) {
          Text("Working", style = TextStyle(color = GlanceTheme.colors.primary, fontSize = 12.sp, fontWeight = FontWeight.Medium))
        }
      }
      if (t.preview.isNotEmpty()) {
        Text(t.preview, style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 13.sp), maxLines = 1)
      }
    }
  }
}

@Composable
private fun Note(text: String) {
  Text(
    text,
    style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 13.sp),
    modifier = GlanceModifier.padding(horizontal = 4.dp, vertical = 8.dp),
  )
}

@Composable
private fun Message(context: Context, text: String) {
  Text(
    text,
    style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = 15.sp),
    modifier = GlanceModifier.fillMaxSize().padding(8.dp).clickable(openApp(context)),
  )
}
