package io.github.rashkash103.hermes.push

import android.Manifest

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import io.github.rashkash103.hermes.MainActivity
import io.github.rashkash103.hermes.R

/** Android notifications for pushes: one per prompt or finished run, tagged so updates replace it. */
class Notifier(private val context: Context) : NoticeBoard {
  private val manager = NotificationManagerCompat.from(context)

  init {
    manager.createNotificationChannelsCompat(
      listOf(
        androidx.core.app.NotificationChannelCompat.Builder(CHANNEL_PROMPTS, NotificationManager.IMPORTANCE_HIGH)
          .setName("Needs you")
          .setDescription("Approvals and questions from Hermes")
          .build(),
        androidx.core.app.NotificationChannelCompat.Builder(CHANNEL_RUNS, NotificationManager.IMPORTANCE_DEFAULT)
          .setName("Finished runs")
          .setDescription("When Hermes finishes or hits an error while the app is closed")
          .build(),
      ),
    )
  }

  override fun prompt(n: PromptNotice) = post(
    n.tag,
    NotificationCompat.Builder(context, CHANNEL_PROMPTS)
      .setContentTitle(n.title)
      .setContentText(n.text)
      .setStyle(NotificationCompat.BigTextStyle().bigText(n.text))
      .setCategory(NotificationCompat.CATEGORY_REMINDER)
      .setPriority(NotificationCompat.PRIORITY_HIGH)
      .setContentIntent(open(n.sessionId, n.tag)),
  )

  override fun runEnded(n: RunNotice) = post(
    n.tag,
    NotificationCompat.Builder(context, CHANNEL_RUNS)
      .setContentTitle(n.title)
      .setContentText(n.text)
      .setCategory(NotificationCompat.CATEGORY_STATUS)
      .setContentIntent(open(n.sessionId, n.tag)),
  )

  override fun clear(tag: String) = manager.cancel(tag, ID)

  private fun post(tag: String, builder: NotificationCompat.Builder) {
    if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
    builder.setSmallIcon(R.drawable.ic_notifications).setAutoCancel(true).setOnlyAlertOnce(true)
    manager.notify(tag, ID, builder.build())
  }

  private fun open(sessionId: String, tag: String): PendingIntent = PendingIntent.getActivity(
    context,
    tag.hashCode(),
    Intent(context, MainActivity::class.java)
      .setAction(ACTION_OPEN_THREAD)
      .putExtra(EXTRA_SESSION_ID, sessionId)
      .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
  )

  companion object {
    const val CHANNEL_PROMPTS = "prompts"
    const val CHANNEL_RUNS = "runs"
    const val ACTION_OPEN_THREAD = "io.github.rashkash103.hermes.OPEN_THREAD"
    const val EXTRA_SESSION_ID = "session_id"
    private const val ID = 1
  }
}

