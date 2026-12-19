package io.github.rashkash103.hermes.capture

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import io.github.rashkash103.hermes.core.bridge.BridgeApi
import io.github.rashkash103.hermes.core.bridge.BridgeException
import io.github.rashkash103.hermes.data.Outbox
import io.github.rashkash103.hermes.data.SettingsStore
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException

/**
 * Sends the outbox through the bridge (POST /v1/sessions/{id}/messages), oldest first, whenever the
 * phone is online, the app open or not. Each message carries its own submission id, so a retry
 * after a lost reply is the same message. A refusal (the thread is gone, or the text was refused)
 * stays in the outbox with its reason; anything else is tried again later.
 */
class OutboxWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  @EntryPoint
  @InstallIn(SingletonComponent::class)
  interface Deps {
    fun outbox(): Outbox
    fun bridge(): BridgeApi
    fun settings(): SettingsStore
  }

  override suspend fun doWork(): Result {
    val deps = EntryPointAccessors.fromApplication(applicationContext, Deps::class.java)
    val creds = deps.settings().currentCredentials() ?: return Result.success()
    val outbox = deps.outbox()
    for (item in outbox.waiting()) {
      try {
        deps.bridge().sendMessage(creds, item.sessionId, item.text, submissionId = item.id)
        outbox.sent(item.id)
      } catch (e: CancellationException) {
        throw e
      } catch (e: BridgeException) {
        if (!refusal(e.status)) return Result.retry()
        outbox.refused(item.id, e.message.ifBlank { "The bridge refused it" })
      } catch (e: Exception) {
        return Result.retry()
      }
    }
    return Result.success()
  }

  companion object {
    private const val WORK = "outbox"

    /** 4xx that won't change on a retry; 401/403 (sign-in) and 408/429 are worth waiting out. */
    internal fun refusal(status: Int) = status in 400..499 && status !in setOf(401, 403, 408, 429)

    fun schedule(context: Context) {
      val request = OneTimeWorkRequestBuilder<OutboxWorker>()
        .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
        .build()
      // REPLACE: a new message, or the bridge back, shouldn't wait out a retry's backoff. A send
      // cut short is sent again with the same submission id, which Hermes takes as one message.
      WorkManager.getInstance(context).enqueueUniqueWork(WORK, ExistingWorkPolicy.REPLACE, request)
    }
  }
}
