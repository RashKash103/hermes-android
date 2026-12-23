package io.github.rashkash103.hermes.update

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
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
import io.github.rashkash103.hermes.MainActivity
import io.github.rashkash103.hermes.R
import io.github.rashkash103.hermes.data.SettingsStore
import io.github.rashkash103.hermes.push.PushState
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first

/** The notifications about updates and Hermes' reach, and the work that posts them. */
object UpdateNotices {
  const val CHANNEL_UPDATES = "updates"
  const val CHANNEL_STATUS = "hermes_status"
  private const val ID_UPDATE = 0x0bd8
  private const val ID_DOWN = 0x0d0e
  private const val CHECK = "app-update-check"
  private const val DOWN = "hermes-down-alert"

  /** How long Hermes is out of reach before a notification says so. */
  const val DOWN_ALERT_MINUTES = 10L

  fun channels(context: Context) {
    NotificationManagerCompat.from(context).createNotificationChannelsCompat(
      listOf(
        NotificationChannelCompat.Builder(CHANNEL_UPDATES, NotificationManager.IMPORTANCE_LOW)
          .setName("App updates")
          .setDescription("A new release of this app on GitHub")
          .build(),
        NotificationChannelCompat.Builder(CHANNEL_STATUS, NotificationManager.IMPORTANCE_DEFAULT)
          .setName("Hermes out of reach")
          .setDescription("When Hermes has been down a while, and when it's back")
          .build(),
      ),
    )
  }

  /** The daily look at GitHub, while the user wants it. */
  fun scheduleCheck(context: Context, on: Boolean) {
    val work = WorkManager.getInstance(context)
    if (!on) {
      work.cancelUniqueWork(CHECK)
      return
    }
    val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
    work.enqueueUniquePeriodicWork(
      CHECK,
      ExistingPeriodicWorkPolicy.KEEP,
      PeriodicWorkRequestBuilder<UpdateCheckWorker>(1, TimeUnit.DAYS).setConstraints(online).build(),
    )
  }

  /** The bridge said Hermes went down: a notification if it's still down in a while. Up cancels it. */
  fun hermesSaid(context: Context, up: Boolean) {
    val work = WorkManager.getInstance(context)
    if (up) {
      work.cancelUniqueWork(DOWN)
      NotificationManagerCompat.from(context).cancel(ID_DOWN)
    } else {
      work.enqueueUniqueWork(
        DOWN,
        ExistingWorkPolicy.KEEP,
        OneTimeWorkRequestBuilder<DownAlertWorker>().setInitialDelay(DOWN_ALERT_MINUTES, TimeUnit.MINUTES).build(),
      )
    }
  }

  private fun open(context: Context): PendingIntent = PendingIntent.getActivity(
    context,
    0,
    android.content.Intent(context, MainActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
    PendingIntent.FLAG_IMMUTABLE,
  )

  internal fun notifyRelease(context: Context, version: String) {
    if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return
    val n = NotificationCompat.Builder(context, CHANNEL_UPDATES)
      .setSmallIcon(R.drawable.ic_turtle)
      .setContentTitle("Hermes $version is out")
      .setContentText("Open the app to update.")
      .setContentIntent(open(context))
      .setAutoCancel(true)
      .build()
    runCatching { NotificationManagerCompat.from(context).notify(ID_UPDATE, n) }
  }

  internal fun notifyDown(context: Context, since: Long) {
    if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return
    val n = NotificationCompat.Builder(context, CHANNEL_STATUS)
      .setSmallIcon(R.drawable.ic_turtle)
      .setContentTitle("Hermes has been down for a while")
      .setContentText("Your bridge said so ${DOWN_ALERT_MINUTES} minutes ago and hasn't said it's back.")
      .setWhen(since)
      .setShowWhen(true)
      .setContentIntent(open(context))
      .setAutoCancel(true)
      .build()
    runCatching { NotificationManagerCompat.from(context).notify(ID_DOWN, n) }
  }
}

/** Once a day: a newer release on GitHub gets one notification. */
class UpdateCheckWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  @EntryPoint
  @InstallIn(SingletonComponent::class)
  interface Deps {
    fun updates(): UpdateCenter
    fun updateSettings(): SettingsStore
  }

  override suspend fun doWork(): Result {
    val deps = EntryPointAccessors.fromApplication(applicationContext, Deps::class.java)
    val release = try {
      deps.updates().checkApp()
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      return Result.success() // tomorrow, then
    } ?: return Result.success()
    val version = release.version.toString()
    if (deps.updateSettings().notifiedRelease() == version || deps.updateSettings().dismissedRelease.first() == version) return Result.success()
    deps.updateSettings().setNotifiedRelease(version)
    UpdateNotices.notifyRelease(applicationContext, version)
    return Result.success()
  }
}

/** Ten minutes after the bridge said Hermes went down: if it hasn't said it's back, a notification. */
class DownAlertWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  @EntryPoint
  @InstallIn(SingletonComponent::class)
  interface Deps {
    fun updateSettings(): SettingsStore
    fun pushState(): PushState
  }

  override suspend fun doWork(): Result {
    val deps = EntryPointAccessors.fromApplication(applicationContext, Deps::class.java)
    val since = deps.pushState().downSince ?: return Result.success()
    if (!deps.updateSettings().downAlerts.first()) return Result.success()
    UpdateNotices.notifyDown(applicationContext, since)
    return Result.success()
  }
}
