package io.github.rashkash103.hermes.widget

import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import io.github.rashkash103.hermes.R
import io.github.rashkash103.hermes.data.PinRepository
import io.github.rashkash103.hermes.ui.artifacts.ArtifactKind
import io.github.rashkash103.hermes.ui.theme.HermesTheme
import javax.inject.Inject
import kotlinx.coroutines.launch

/** A pinned dashboard the widget can show: one the plugin keeps, so the bridge can serve it. */
data class DashboardChoice(val artifactId: String, val title: String, val content: String)

/**
 * Picks the pinned dashboard a Dashboard widget shows, when it's placed or reconfigured. It lists
 * the pins this phone has read, from its cache, so it opens without the network.
 */
@AndroidEntryPoint
class DashboardWidgetConfigure : ComponentActivity() {
  @Inject lateinit var pins: PinRepository

  override fun onCreate(savedInstanceState: Bundle?) {
    enableEdgeToEdge()
    super.onCreate(savedInstanceState)
    val widget = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
    // Backing out leaves no widget behind.
    setResult(RESULT_CANCELED, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widget))
    if (widget == AppWidgetManager.INVALID_APPWIDGET_ID) {
      finish()
      return
    }
    val store = DashboardWidgetStore(this)
    setContent {
      HermesTheme {
        var choices by remember { mutableStateOf<List<DashboardChoice>?>(null) }
        LaunchedEffect(Unit) { choices = choicesOf(pins) }
        PickDashboard(choices, chosen = store.artifactId(widget), onPick = { c -> pick(widget, store, c) }, onClose = ::finish)
      }
    }
  }

  private fun pick(widget: Int, store: DashboardWidgetStore, c: DashboardChoice) {
    store.choose(widget, c.artifactId)
    store.write(widget, WidgetDashboard.of(c.artifactId, c.title, c.content, System.currentTimeMillis()))
    lifecycleScope.launch {
      val manager = GlanceAppWidgetManager(this@DashboardWidgetConfigure)
      runCatching { DashboardWidget().update(this@DashboardWidgetConfigure, manager.getGlanceIdBy(widget)) }
      WidgetRefresh.enqueue(this@DashboardWidgetConfigure)
      setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widget))
      finish()
    }
  }

  companion object {
    /** Pinned dashboards with an id: fenced blocks in a reply have none, so the bridge can't serve them. */
    suspend fun choicesOf(pins: PinRepository): List<DashboardChoice> = pins.cached().mapNotNull { p ->
      val a = p.artifact ?: return@mapNotNull null
      val id = a.id ?: return@mapNotNull null
      if (a.kind != ArtifactKind.Dashboard) return@mapNotNull null
      DashboardChoice(id, a.title, a.source)
    }.distinctBy { it.artifactId }
  }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun PickDashboard(choices: List<DashboardChoice>?, chosen: String?, onPick: (DashboardChoice) -> Unit, onClose: () -> Unit) {
  Scaffold(
    topBar = {
      TopAppBar(
        title = { Text("Pick a dashboard") },
        navigationIcon = { IconButton(onClick = onClose) { Icon(painterResource(R.drawable.ic_close), "Close") } },
      )
    },
  ) { padding ->
    when {
      choices == null -> Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) { LoadingIndicator() }
      choices.isEmpty() -> Text(
        "Pin a dashboard in Hermes first: open it and tap the pin. Then it can go on your home screen.",
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(padding).padding(24.dp),
      )
      else -> LazyColumn(
        Modifier.fillMaxSize().testTag("dashboard-choices"),
        contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding() + 16.dp, start = 16.dp, end = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        items(choices, key = { it.artifactId }) { c ->
          val selected = c.artifactId == chosen
          ListItem(
            headlineContent = { Text(c.title) },
            supportingContent = { Text(if (selected) "On this widget now" else "Dashboard") },
            leadingContent = {
              Box(
                Modifier.size(40.dp).clip(MaterialShapes.Cookie9Sided.toShape()).background(MaterialTheme.colorScheme.tertiaryContainer),
                contentAlignment = Alignment.Center,
              ) {
                Icon(painterResource(R.drawable.ic_dashboard), null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onTertiaryContainer)
              }
            },
            colors = ListItemDefaults.colors(
              containerColor = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainer,
            ),
            modifier = Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large).clickable { onPick(c) },
          )
        }
      }
    }
  }
}
