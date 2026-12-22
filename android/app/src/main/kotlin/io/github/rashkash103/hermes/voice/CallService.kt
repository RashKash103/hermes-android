package io.github.rashkash103.hermes.voice

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import dagger.hilt.android.AndroidEntryPoint
import io.github.rashkash103.hermes.MainActivity
import io.github.rashkash103.hermes.R
import javax.inject.Inject

/**
 * Keeps a call's microphone open with the screen off or the app in the background: Android lets
 * an app record there only from a foreground service started while it was in front. Its
 * notification is the call's, with Hang up.
 */
@AndroidEntryPoint
class CallService : Service() {
  @Inject lateinit var calls: CallManager

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    if (intent?.action == ACTION_HANG_UP) {
      calls.hangUp()
      stopSelf()
      return START_NOT_STICKY
    }
    val manager = getSystemService(NotificationManager::class.java)
    manager.createNotificationChannel(
      NotificationChannel(CHANNEL, "Calls", NotificationManager.IMPORTANCE_DEFAULT).apply {
        description = "A voice call with Hermes in progress"
        setSound(null, null)
      },
    )
    val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
    val hangUp = PendingIntent.getService(this, 1, Intent(this, CallService::class.java).setAction(ACTION_HANG_UP), PendingIntent.FLAG_IMMUTABLE)
    val hermes = Person.Builder().setName("Hermes").setImportant(true).build()
    val notification = Notification.Builder(this, CHANNEL)
      .setSmallIcon(R.drawable.ic_turtle)
      .setStyle(Notification.CallStyle.forOngoingCall(hermes, hangUp))
      .setContentIntent(open)
      .setOngoing(true)
      .setCategory(Notification.CATEGORY_CALL)
      .build()
    startForeground(ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
    return START_NOT_STICKY
  }

  override fun onDestroy() {
    stopForeground(STOP_FOREGROUND_REMOVE)
    super.onDestroy()
  }

  companion object {
    private const val CHANNEL = "calls"
    private const val ID = 7001
    private const val ACTION_HANG_UP = "io.github.rashkash103.hermes.HANG_UP"
  }
}
