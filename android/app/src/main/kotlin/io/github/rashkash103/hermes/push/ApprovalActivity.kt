package io.github.rashkash103.hermes.push

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.withStarted
import dagger.hilt.android.AndroidEntryPoint
import io.github.rashkash103.hermes.core.bridge.BridgeApi
import io.github.rashkash103.hermes.core.signing.BiometricGate
import io.github.rashkash103.hermes.core.signing.KeystoreSigner
import io.github.rashkash103.hermes.core.signing.RequestSigner
import io.github.rashkash103.hermes.data.ApprovalOutcome
import io.github.rashkash103.hermes.data.Approvals
import io.github.rashkash103.hermes.data.SettingsStore
import io.github.rashkash103.hermes.data.TranscriptItem
import javax.inject.Inject
import kotlinx.coroutines.launch

/**
 * Allow or deny from a notification. It shows nothing but the biometric prompt, which unlocks
 * the approval key exactly as the card in the thread does, then sends the answer and closes.
 */
@AndroidEntryPoint
class ApprovalActivity : ComponentActivity() {
  @Inject lateinit var settings: SettingsStore
  @Inject lateinit var signer: RequestSigner
  @Inject lateinit var bridge: BridgeApi
  @Inject lateinit var notifier: Notifier

  // Its own gate: the app's belongs to MainActivity.
  private val gate = BiometricGate()

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    gate.attach(this)
    val tag = intent.getStringExtra(EXTRA_TAG)
    val session = intent.getStringExtra(EXTRA_SESSION_ID)
    val promptId = intent.getStringExtra(EXTRA_PROMPT_ID)
    val command = intent.getStringExtra(EXTRA_COMMAND)
    val choice = intent.getStringExtra(EXTRA_CHOICE)
    if (tag == null || session == null || promptId.isNullOrEmpty() || command == null || choice == null) {
      finish()
      return
    }
    val approval = TranscriptItem.Approval(
      key = promptId,
      promptId = promptId,
      generation = intent.getLongExtra(EXTRA_GENERATION, 0),
      command = command,
      description = "",
      choices = intent.getStringArrayExtra(EXTRA_CHOICES)?.toList().orEmpty(),
      open = true,
    )
    val approvals = Approvals(
      credentials = { settings.currentCredentials() },
      newSignature = { (signer as KeystoreSigner).approvalSignature() },
      unlock = gate::unlock,
      send = bridge::respondApproval,
    )
    lifecycleScope.launch {
      withStarted {}
      when (val outcome = approvals.answer(session, approval, choice)) {
        ApprovalOutcome.Sent -> notifier.answered(tag, if (choice == "deny") "Denied" else "Allowed")
        ApprovalOutcome.AlreadySettled -> {
          notifier.clear(tag)
          toast("It was already answered.")
        }
        is ApprovalOutcome.Failed -> toast(outcome.message)
        ApprovalOutcome.Cancelled -> Unit
      }
      finish()
    }
  }

  override fun onDestroy() {
    gate.detach(this)
    super.onDestroy()
  }

  private fun toast(text: String) = Toast.makeText(applicationContext, text, Toast.LENGTH_LONG).show()

  companion object {
    const val EXTRA_TAG = "tag"
    const val EXTRA_SESSION_ID = "session_id"
    const val EXTRA_PROMPT_ID = "prompt_id"
    const val EXTRA_GENERATION = "generation"
    const val EXTRA_COMMAND = "command"
    const val EXTRA_CHOICES = "choices"
    const val EXTRA_CHOICE = "choice"
  }
}
