package io.github.rashkash103.hermes.e2e

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import io.github.rashkash103.hermes.di.AppScope
import io.github.rashkash103.hermes.push.PushHandler
import io.github.rashkash103.hermes.push.PushPayload
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * The end-to-end test's push (scripts/e2e.sh): the emulator has no push service, so the test hands
 * the app what the bridge would have pushed, as `adb shell am broadcast` with the payload's JSON.
 * Only the debug and minified builds have it, and only the shell (which holds DUMP) can send it.
 */
class TestPushReceiver : BroadcastReceiver() {
  @EntryPoint
  @InstallIn(SingletonComponent::class)
  interface Deps {
    fun push(): PushHandler

    @AppScope
    fun scope(): CoroutineScope
  }

  override fun onReceive(context: Context, intent: Intent) {
    val payload = intent.getStringExtra("payload")?.let { PushPayload.fromJson(it.toByteArray()) } ?: return
    val deps = EntryPointAccessors.fromApplication(context.applicationContext, Deps::class.java)
    val pending = goAsync()
    deps.scope().launch {
      try {
        deps.push().handle(payload)
      } finally {
        pending.finish()
      }
    }
  }
}
