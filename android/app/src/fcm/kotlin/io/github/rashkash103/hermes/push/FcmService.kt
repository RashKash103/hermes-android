package io.github.rashkash103.hermes.push

import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import dagger.hilt.android.AndroidEntryPoint
import io.github.rashkash103.hermes.di.AppScope
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Receives FCM data messages, which carry the bridge's ID-only payload as string fields. */
@AndroidEntryPoint
class FcmService : FirebaseMessagingService() {
  @Inject lateinit var targets: PushTargets
  @Inject lateinit var handler: PushHandler
  @Inject @AppScope lateinit var scope: CoroutineScope

  override fun onNewToken(token: String) {
    scope.launch { targets.fcm(token) }
  }

  override fun onMessageReceived(message: RemoteMessage) {
    val payload = PushPayload.fromMap(message.data) ?: return
    scope.launch { handler.handle(payload) }
  }
}
