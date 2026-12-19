package io.github.rashkash103.hermes.push

import android.util.Log
import dagger.hilt.android.AndroidEntryPoint
import io.github.rashkash103.hermes.di.AppScope
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.unifiedpush.android.connector.FailedReason
import org.unifiedpush.android.connector.PushService
import org.unifiedpush.android.connector.data.PushEndpoint
import org.unifiedpush.android.connector.data.PushMessage

/** Receives UnifiedPush events from the connector. */
@AndroidEntryPoint
class UnifiedPushService : PushService() {
  @Inject lateinit var targets: PushTargets
  @Inject lateinit var handler: PushHandler
  @Inject @AppScope lateinit var scope: CoroutineScope

  override fun onNewEndpoint(endpoint: PushEndpoint, instance: String) {
    val keys = endpoint.pubKeySet
    scope.launch { targets.unifiedPush(endpoint.url, keys?.pubKey, keys?.auth) }
  }

  override fun onMessage(message: PushMessage, instance: String) {
    // The bridge encrypts for this registration's keys, so anything else did not come from it.
    if (!message.decrypted) {
      Log.w(TAG, "dropped a push that was not encrypted for this phone")
      return
    }
    val payload = PushPayload.fromJson(message.content) ?: return
    scope.launch { handler.handle(payload) }
  }

  override fun onRegistrationFailed(reason: FailedReason, instance: String) {
    Log.w(TAG, "UnifiedPush registration failed: $reason")
  }

  override fun onUnregistered(instance: String) {
    scope.launch { targets.none() }
  }

  private companion object {
    const val TAG = "HermesPush"
  }
}
