package io.github.rashkash103.hermes.widget

import android.content.Context
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.updateAll
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import io.github.rashkash103.hermes.core.bridge.BridgeApi
import io.github.rashkash103.hermes.data.SettingsStore
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * Refreshes the widget from the bridge's REST endpoints, signed as the app's other calls are:
 * GET /v1/inbox, /v1/memory/pending, /v1/main with its summary, and /v1/sessions/recent for the
 * Hermes widget, and GET /v1/artifacts/{id} for each Dashboard widget. It runs after a push, when
 * the app goes to the background, and every half hour while a widget is placed.
 */
class WidgetRefresh(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  @EntryPoint
  @InstallIn(SingletonComponent::class)
  interface Deps {
    fun bridge(): BridgeApi
    fun settings(): SettingsStore
  }

  override suspend fun doWork(): Result {
    val context = applicationContext
    val deps = EntryPointAccessors.fromApplication(context, Deps::class.java)
    val creds = deps.settings().currentCredentials()
    val threads = placed(context, HermesWidget::class.java)
    val dashboards = placed(context, DashboardWidget::class.java)
    if (!threads && !dashboards) {
      stopPeriodic(context)
      return Result.success()
    }
    val bridge = deps.bridge()
    if (creds == null) {
      WidgetStore.of(context).write(WidgetSnapshot())
      dashboardWidgets(context).forEach { (widget, id) -> DashboardWidgetStore(context).write(widget, WidgetDashboard(artifactId = id)) }
    } else {
      if (threads) refreshThreads(bridge, creds)
      if (dashboards) refreshDashboards(bridge, creds)
    }
    HermesWidget().updateAll(context)
    DashboardWidget().updateAll(context)
    return Result.success()
  }

  private suspend fun refreshThreads(bridge: BridgeApi, creds: io.github.rashkash103.hermes.core.bridge.BridgeCredentials) {
    val store = WidgetStore.of(applicationContext)
    val snapshot = try {
      coroutineScope {
        val prompts = async { bridge.inbox(creds).requests.size }
        val memory = async { runCatching { bridge.memoryPending(creds).size }.getOrDefault(0) }
        val recent = async { bridge.recent(creds, WidgetSnapshot.RECENT + 1) }
        val main = async { bridge.main(creds)?.let { bridge.summary(creds, it.sessionId) } }
        WidgetSnapshot.of(prompts.await(), memory.await(), main.await(), recent.await(), System.currentTimeMillis())
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      store.read().copy(paired = true, stale = true)
    }
    store.write(snapshot)
  }

  /** Each Dashboard widget's dashboard, as the plugin keeps it (GET /v1/artifacts/{id}). */
  private suspend fun refreshDashboards(bridge: BridgeApi, creds: io.github.rashkash103.hermes.core.bridge.BridgeCredentials) {
    val store = DashboardWidgetStore(applicationContext)
    for ((widget, id) in dashboardWidgets(applicationContext)) {
      val old = store.read(widget)
      val snapshot = try {
        val a = bridge.artifact(creds, id)
        WidgetDashboard.of(id, a?.title ?: old?.title.orEmpty(), a?.content?.takeIf { a.kind == "dashboard" }, System.currentTimeMillis())
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        (old ?: WidgetDashboard(paired = true, artifactId = id)).copy(paired = true, stale = true)
      }
      store.write(widget, snapshot)
    }
  }

  companion object {
    private const val NOW = "widget-now"
    private const val PERIODIC = "widget-periodic"

    private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    /** Refreshes soon, if a widget is placed. */
    suspend fun now(context: Context) {
      if (placed(context, HermesWidget::class.java) || placed(context, DashboardWidget::class.java)) enqueue(context)
    }

    internal fun enqueue(context: Context) {
      WorkManager.getInstance(context).enqueueUniqueWork(
        NOW,
        ExistingWorkPolicy.REPLACE,
        OneTimeWorkRequestBuilder<WidgetRefresh>().setConstraints(online).build(),
      )
    }

    /** The half-hourly refresh, while a widget is placed. */
    fun startPeriodic(context: Context) {
      WorkManager.getInstance(context).enqueueUniquePeriodicWork(
        PERIODIC,
        ExistingPeriodicWorkPolicy.KEEP,
        PeriodicWorkRequestBuilder<WidgetRefresh>(30, TimeUnit.MINUTES).setConstraints(online).build(),
      )
    }

    fun stopPeriodic(context: Context) {
      WorkManager.getInstance(context).cancelUniqueWork(PERIODIC)
    }

    /** Each placed Dashboard widget's app widget id and the dashboard it shows (once one is picked). */
    private suspend fun dashboardWidgets(context: Context): List<Pair<Int, String>> {
      val manager = GlanceAppWidgetManager(context)
      val store = DashboardWidgetStore(context)
      return manager.getGlanceIds(DashboardWidget::class.java).mapNotNull { g ->
        val widget = manager.getAppWidgetId(g)
        store.artifactId(widget)?.let { widget to it }
      }
    }

    /** Stops the half-hourly refresh once neither widget is placed. */
    fun stopUnlessPlaced(context: Context) {
      kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).launch {
        if (!placed(context, HermesWidget::class.java) && !placed(context, DashboardWidget::class.java)) stopPeriodic(context)
      }
    }

    private suspend fun placed(context: Context, widget: Class<out androidx.glance.appwidget.GlanceAppWidget>) =
      GlanceAppWidgetManager(context).getGlanceIds(widget).isNotEmpty()
  }
}
