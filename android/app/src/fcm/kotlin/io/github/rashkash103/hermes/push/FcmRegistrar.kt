package io.github.rashkash103.hermes.push

import android.content.Context
import android.util.Log
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.messaging.FirebaseMessaging
import io.github.rashkash103.hermes.BuildConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Firebase Cloud Messaging, configured from the build (HERMES_FIREBASE_*), not google-services.json.
 * A build without those values gets no push.
 */
class FcmRegistrar(
  private val context: Context,
  private val targets: PushTargets,
  private val scope: CoroutineScope,
) : PushRegistrar {
  override val transport = "fcm"

  private val configured: Boolean
    get() = BuildConfig.FIREBASE_PROJECT_ID.isNotEmpty() && BuildConfig.FIREBASE_APP_ID.isNotEmpty() &&
      BuildConfig.FIREBASE_API_KEY.isNotEmpty() && BuildConfig.FIREBASE_SENDER_ID.isNotEmpty()

  private fun app(): FirebaseApp? {
    if (!configured) return null
    FirebaseApp.getApps(context).firstOrNull()?.let { return it }
    val options = FirebaseOptions.Builder()
      .setProjectId(BuildConfig.FIREBASE_PROJECT_ID)
      .setApplicationId(BuildConfig.FIREBASE_APP_ID)
      .setApiKey(BuildConfig.FIREBASE_API_KEY)
      .setGcmSenderId(BuildConfig.FIREBASE_SENDER_ID)
      .build()
    return FirebaseApp.initializeApp(context, options)
  }

  override fun register() {
    if (app() == null) {
      Log.i(TAG, "this build has no Firebase configuration")
      return
    }
    FirebaseMessaging.getInstance().token.addOnSuccessListener { token -> scope.launch { targets.fcm(token) } }
  }

  override fun unregister() {
    if (app() == null) return
    FirebaseMessaging.getInstance().deleteToken()
  }

  private companion object {
    const val TAG = "HermesPush"
  }
}
