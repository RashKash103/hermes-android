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

/**
 * Refreshes the widget from the bridge's REST endpoints, signed as the app's other calls are:
 * GET /v1/inbox, /v1/memory/pending, /v1/main with its summary, and /v1/sessions/recent. It runs
 * after a push, when the app goes to the background, and every half hour while a widget is placed.
 */
class WidgetRefresh(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  @EntryPoint
  @InstallIn(SingletonComponent::class)
  interface Deps {
    fun bridge(): BridgeApi
    fun settings(): SettingsStore
  }

  override suspend fun doWork(): Result {
    val deps = EntryPointAccessors.fromApplication(applicationContext, Deps::class.java)
    val store = WidgetStore.of(applicationContext)
    val creds = deps.settings().currentCredentials()
    if (creds == null) {
      store.write(WidgetSnapshot())
      HermesWidget().updateAll(applicationContext)
      return Result.success()
    }
    val bridge = deps.bridge()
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
      store.write(store.read().copy(paired = true, stale = true))
      HermesWidget().updateAll(applicationContext)
      return Result.success()
    }
    store.write(snapshot)
    HermesWidget().updateAll(applicationContext)
    return Result.success()
  }

  companion object {
    private const val NOW = "widget-now"
    private const val PERIODIC = "widget-periodic"

    private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    /** Refreshes soon, if a widget is placed. */
    suspend fun now(context: Context) {
      if (placed(context)) enqueue(context)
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

    private suspend fun placed(context: Context) =
      GlanceAppWidgetManager(context).getGlanceIds(HermesWidget::class.java).isNotEmpty()
  }
}
