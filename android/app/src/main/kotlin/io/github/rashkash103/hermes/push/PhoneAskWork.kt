package io.github.rashkash103.hermes.push

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import io.github.rashkash103.hermes.MainActivity
import io.github.rashkash103.hermes.R
import io.github.rashkash103.hermes.core.bridge.BridgeApi
import io.github.rashkash103.hermes.core.bridge.BridgeException
import io.github.rashkash103.hermes.data.Ability
import io.github.rashkash103.hermes.data.DeviceMode
import io.github.rashkash103.hermes.data.PhoneAbilities
import io.github.rashkash103.hermes.data.PhoneTools
import io.github.rashkash103.hermes.data.SettingsStore
import io.github.rashkash103.hermes.data.ToolAnswer
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/**
 * A routine's ask of this phone, with no app showing its thread (docs/device.md, "Phone tools"):
 * the push carries only the ask's id. This reads the ask from the bridge, and answers it at once for
 * an ability set to Don't ask, refuses it for one that's Off, and otherwise shows a notification
 * whose Allow (which needs the phone unlocked) or Don't allow comes back here as [decision].
 */
class PhoneAskWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  @EntryPoint
  @InstallIn(SingletonComponent::class)
  interface Deps {
    fun bridge(): BridgeApi
    fun settings(): SettingsStore
    fun abilities(): PhoneAbilities
  }

  override suspend fun doWork(): Result {
    val id = inputData.getString(KEY_ID) ?: return Result.success()
    val decision = inputData.getString(KEY_DECISION)
    val deps = EntryPointAccessors.fromApplication(applicationContext, Deps::class.java)
    val creds = deps.settings().currentCredentials() ?: return Result.success()
    return try {
      val ask = deps.bridge().phoneAsk(creds, id)
      if (ask == null) {
        clear(applicationContext, id)
        return Result.success()
      }
      val ability = Ability.of(ask.str("name"))
      val payload = ask["payload"] as? JsonObject ?: JsonObject(emptyMap())
      val answer = when {
        ability == null -> ToolAnswer.failed("This version of the Hermes app can't do that.")
        !ability.background -> ToolAnswer.failed("That needs the user in the Hermes app: ask them to open it on this thread.")
        decision == DENY -> ToolAnswer.failed(PhoneTools.refusedText(ability))
        decision == ALLOW -> deps.abilities().run(ability, payload, background = true)
        else -> when (deps.settings().abilityMode(ability.setting).first()) {
          DeviceMode.Off -> ToolAnswer.failed(PhoneTools.offText(ability))
          DeviceMode.Always -> deps.abilities().run(ability, payload, background = true)
          DeviceMode.Ask -> if (!ability.asks) deps.abilities().run(ability, payload, background = true) else {
            notifyAsk(applicationContext, id, ability, payload, (ask["expires_in_s"] as? JsonPrimitive)?.longOrNull ?: 600)
            null
          }
        }
      }
      if (answer != null) {
        clear(applicationContext, id)
        deps.bridge().answerPhoneAsk(creds, id, answer)
      }
      Result.success()
    } catch (e: CancellationException) {
      throw e
    } catch (e: BridgeException) {
      if (e.status in 400..499) Result.success() else Result.retry()
    } catch (e: Exception) {
      if (runAttemptCount < 3) Result.retry() else Result.success()
    }
  }

  companion object {
    private const val KEY_ID = "id"
    private const val KEY_DECISION = "decision"
    const val ALLOW = "allow"
    const val DENY = "deny"

    /** Handles a routine's ask [id] now, or the user's [decision] on it. */
    fun enqueue(context: Context, id: String, decision: String? = null) {
      val work = OneTimeWorkRequestBuilder<PhoneAskWorker>()
        .setInputData(workDataOf(KEY_ID to id, KEY_DECISION to decision))
        .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
        .setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.SECONDS)
        .build()
      WorkManager.getInstance(context).enqueueUniqueWork("phone-ask:$id", ExistingWorkPolicy.REPLACE, work)
    }

    private fun tag(id: String) = "phone:$id"

    fun clear(context: Context, id: String) = context.getSystemService(NotificationManager::class.java).cancel(tag(id), 0)

    /** What the notification says Hermes wants. */
    fun headline(a: Ability, p: JsonObject): String = when (a) {
      Ability.Location -> "Hermes wants to know where you are"
      Ability.Alarm -> "Hermes wants to set an alarm for %02d:%02d".format(p.int("hour") ?: 0, p.int("minute") ?: 0)
      Ability.CalendarEvents -> "Hermes wants to read your calendar"
      Ability.AddCalendarEvent -> "Hermes wants to add “${p.str("title").orEmpty().take(60)}” to your calendar"
      Ability.Photo -> "Hermes wants a photo"
      Ability.TaskerTasks -> "Hermes wants your Tasker tasks"
      Ability.TaskerRun -> "Hermes wants to run “${p.str("task").orEmpty().take(60)}” in Tasker"
    }

    private fun notifyAsk(context: Context, id: String, a: Ability, p: JsonObject, expiresS: Long) {
      val nm = context.getSystemService(NotificationManager::class.java)
      nm.createNotificationChannel(NotificationChannel(PhoneAbilities.CHANNEL_ASKS, "Hermes asking this phone", NotificationManager.IMPORTANCE_HIGH))
      fun action(decision: String, code: Int) = PendingIntent.getBroadcast(
        context, id.hashCode() * 2 + code,
        Intent(context, PhoneAskReceiver::class.java).putExtra(KEY_ID, id).putExtra(KEY_DECISION, decision),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
      )
      val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
      val why = p.str("why").orEmpty().take(200)
      val detail = when (a) {
        Ability.Alarm -> p.str("label").orEmpty()
        Ability.AddCalendarEvent -> "${p.str("start").orEmpty().replace('T', ' ')} – ${p.str("end").orEmpty().replace('T', ' ')}"
        Ability.CalendarEvents -> "${p.str("start").orEmpty().take(10)} to ${p.str("end").orEmpty().take(10)}"
        Ability.TaskerRun -> PhoneAbilities.inputsText(p)
        else -> ""
      }
      val text = listOf(why, detail).filter { it.isNotBlank() }.joinToString("\n").ifBlank { "For a routine" }
      val allow = NotificationCompat.Action.Builder(0, "Allow", action(ALLOW, 0)).setAuthenticationRequired(true).build()
      val deny = NotificationCompat.Action.Builder(0, "Don't allow", action(DENY, 1)).build()
      nm.notify(
        tag(id), 0,
        NotificationCompat.Builder(context, PhoneAbilities.CHANNEL_ASKS)
          .setSmallIcon(R.drawable.ic_turtle)
          .setContentTitle(headline(a, p))
          .setContentText(text)
          .setStyle(NotificationCompat.BigTextStyle().bigText(text))
          .setCategory(NotificationCompat.CATEGORY_REMINDER)
          .setContentIntent(open)
          .addAction(allow)
          .addAction(deny)
          .setTimeoutAfter(expiresS * 1000)
          .build(),
      )
    }

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
    private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull
  }
}

/** Allow or Don't allow on a routine's ask's notification. */
class PhoneAskReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val id = intent.getStringExtra("id") ?: return
    val decision = intent.getStringExtra("decision")?.takeIf { it == PhoneAskWorker.ALLOW || it == PhoneAskWorker.DENY } ?: return
    PhoneAskWorker.clear(context, id)
    PhoneAskWorker.enqueue(context, id, decision)
  }
}
