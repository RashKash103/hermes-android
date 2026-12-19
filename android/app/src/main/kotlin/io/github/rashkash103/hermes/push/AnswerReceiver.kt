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

/** A question's answer from its notification: a typed reply, or one of its choices. */
@AndroidEntryPoint
class AnswerReceiver : BroadcastReceiver() {
  @Inject lateinit var answers: QuestionAnswers
  @Inject lateinit var notifier: Notifier
  @Inject @AppScope lateinit var scope: CoroutineScope

  override fun onReceive(context: Context, intent: Intent) {
    val tag = intent.getStringExtra(EXTRA_TAG) ?: return
    val session = intent.getStringExtra(EXTRA_SESSION_ID) ?: return
    val promptId = intent.getStringExtra(EXTRA_PROMPT_ID) ?: return
    val reply = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(KEY_REPLY)?.toString()
    val text = intent.getStringExtra(EXTRA_ANSWER) ?: reply ?: return
    if (reply != null) notifier.repliedTo(tag)
    val generation = intent.getLongExtra(EXTRA_GENERATION, 0)
    val pending = goAsync()
    scope.launch {
      try {
        when (answers.answer(session, promptId, generation, text)) {
          QuestionAnswers.Outcome.Sent -> notifier.answered(tag, "Answered: ${text.take(PREVIEW)}")
          QuestionAnswers.Outcome.AlreadySettled -> notifier.clear(tag)
          QuestionAnswers.Outcome.Failed -> notifier.answerFailed(tag, "Couldn't send that. Try again")
        }
      } finally {
        pending.finish()
      }
    }
  }

  companion object {
    const val KEY_REPLY = "reply"
    const val EXTRA_ANSWER = "answer"
    const val EXTRA_TAG = "tag"
    const val EXTRA_SESSION_ID = "session_id"
    const val EXTRA_PROMPT_ID = "prompt_id"
    const val EXTRA_GENERATION = "generation"
    private const val PREVIEW = 80
  }
}
