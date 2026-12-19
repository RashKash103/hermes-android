package io.github.rashkash103.hermes.push

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.RemoteInput
import dagger.hilt.android.AndroidEntryPoint
import io.github.rashkash103.hermes.di.AppScope
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** A run's notification actions: a reply to the thread, or Stop. */
@AndroidEntryPoint
class ThreadReceiver : BroadcastReceiver() {
  @Inject lateinit var actions: ThreadActions
  @Inject lateinit var notifier: Notifier
  @Inject @AppScope lateinit var scope: CoroutineScope

  override fun onReceive(context: Context, intent: Intent) {
    val tag = intent.getStringExtra(EXTRA_TAG) ?: return
    val session = intent.getStringExtra(EXTRA_SESSION_ID) ?: return
    val pending = goAsync()
    scope.launch {
      try {
        when (intent.action) {
          ACTION_REPLY -> {
            val text = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(KEY_TEXT)?.toString() ?: return@launch
            when (val r = actions.reply(session, text)) {
              ThreadActions.Outcome.Done -> notifier.replySent(tag, session, text)
              is ThreadActions.Outcome.Failed -> notifier.replyFailed(tag, session, r.why)
            }
          }
          ACTION_STOP -> when (val r = actions.stop(session)) {
            ThreadActions.Outcome.Done -> notifier.notWorking(session)
            is ThreadActions.Outcome.Failed -> notifier.stopFailed(session, r.why)
          }
        }
      } finally {
        pending.finish()
      }
    }
  }

  companion object {
    const val ACTION_REPLY = "io.github.rashkash103.hermes.REPLY"
    const val ACTION_STOP = "io.github.rashkash103.hermes.STOP"
    const val KEY_TEXT = "text"
    const val EXTRA_TAG = "tag"
    const val EXTRA_SESSION_ID = "session_id"
  }
}
