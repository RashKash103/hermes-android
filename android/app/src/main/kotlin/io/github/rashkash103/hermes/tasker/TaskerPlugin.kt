package io.github.rashkash103.hermes.tasker

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.work.CoroutineWorker
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import io.github.rashkash103.hermes.core.bridge.BridgeApi
import io.github.rashkash103.hermes.core.bridge.BridgeException
import io.github.rashkash103.hermes.data.SettingsStore
import io.github.rashkash103.hermes.data.TaskerAnswers
import io.github.rashkash103.hermes.data.TaskerProtocol
import io.github.rashkash103.hermes.data.TaskerRunner
import io.github.rashkash103.hermes.data.TaskerSigner
import io.github.rashkash103.hermes.ui.theme.HermesTheme
import kotlinx.coroutines.CancellationException

/**
 * This app's two Tasker actions (docs/tasker.md), in the Locale plugin API that Tasker hosts:
 * "Message Hermes" sends a message to a thread, and can wait for the reply (%hermes_reply); "Answer
 * Hermes" ends a task that Hermes ran (phone_tasker_run), sending its result back.
 */
object TaskerPlugin {
  const val KIND = "hermes.kind"
  const val KIND_MESSAGE = "message"
  const val KIND_ANSWER = "answer"
  const val THREAD = "hermes.thread"
  const val TEMPLATE = "hermes.template"
  const val TEXT = "hermes.text"
  const val WAIT = "hermes.wait"
  const val SIG = "hermes.sig"
  const val ID = "hermes.id"
  const val OUTPUT = "hermes.output"

  /** "Message Hermes" sends to the Main thread unless it names another. */
  const val MAIN = "main"

  /** How long Tasker should wait for a reply: Hermes may take minutes. */
  const val WAIT_REPLY_MILLIS = 10 * 60_000

  /** Without waiting for the reply, just for the message to go. */
  const val WAIT_SEND_MILLIS = 60_000

  const val VAR_REPLY = "%hermes_reply"
  const val VAR_STATUS = "%hermes_status"

  /** What a "Message Hermes" signs: everything but the text Tasker fills its variables into. */
  fun signed(thread: String, template: String, wait: Boolean) = arrayOf(KIND_MESSAGE, thread, template, wait.toString())

  @EntryPoint
  @InstallIn(SingletonComponent::class)
  interface Deps {
    fun bridge(): BridgeApi
    fun settings(): SettingsStore
    fun signer(): TaskerSigner
  }

  fun deps(context: Context): Deps = EntryPointAccessors.fromApplication(context.applicationContext, Deps::class.java)
}

/**
 * Where Tasker sets up either action; which one is the activity alias it opened
 * (.tasker.MessageHermes or .tasker.AnswerHermes).
 */
class TaskerEditActivity : ComponentActivity() {
  @OptIn(ExperimentalMaterial3Api::class)
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    val answer = intent.component?.className?.endsWith("AnswerHermes") == true
    val old = intent.getBundleExtra(TaskerProtocol.EXTRA_BUNDLE)
    val deps = TaskerPlugin.deps(this)
    setContent {
      HermesTheme {
        Scaffold(
          topBar = {
            TopAppBar(
              title = { Text(if (answer) "Answer Hermes" else "Message Hermes") },
              navigationIcon = { TextButton(onClick = { setResult(Activity.RESULT_CANCELED); finish() }) { Text("Cancel") } },
            )
          },
        ) { pad ->
          Column(
            Modifier.fillMaxSize().padding(pad).consumeWindowInsets(pad).imePadding().padding(horizontal = 24.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp),
          ) {
            if (answer) AnswerEditor(old, ::done) else MessageEditor(old, deps, ::done)
          }
        }
      }
    }
  }

  private fun done(bundle: Bundle, blurb: String, timeoutMs: Int, relevant: Array<String>?) {
    val result = Intent()
      .putExtra(TaskerProtocol.EXTRA_BUNDLE, bundle)
      .putExtra(TaskerProtocol.EXTRA_BLURB, blurb.take(120))
    if (timeoutMs > 0) result.putExtra(TaskerProtocol.EXTRA_REQUESTED_TIMEOUT, timeoutMs)
    relevant?.let { result.putExtra(TaskerProtocol.EXTRA_RELEVANT_VARIABLES, it) }
    setResult(Activity.RESULT_OK, result)
    finish()
  }
}

@Composable
private fun AnswerEditor(old: Bundle?, done: (Bundle, String, Int, Array<String>?) -> Unit) {
  var output by remember { mutableStateOf(old?.getString(TaskerPlugin.OUTPUT).orEmpty()) }
  Text(
    io.github.rashkash103.hermes.ui.device.withTaskerCode(
      "End a task Hermes runs with this. It sends Hermes the result below, with Tasker's variables filled in " +
        "(e.g. %BATT for the battery level). The task gets Hermes' inputs as %hermes_<name>.",
    ),
    color = MaterialTheme.colorScheme.onSurfaceVariant,
  )
  OutlinedTextField(output, { output = it.take(4000) }, Modifier.fillMaxWidth().testTag("tasker-output"), label = { Text("Result") }, minLines = 2, keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(capitalization = androidx.compose.ui.text.input.KeyboardCapitalization.Sentences))
  Button(
    onClick = {
      val b = Bundle().apply {
        putString(TaskerPlugin.KIND, TaskerPlugin.KIND_ANSWER)
        putString(TaskerPlugin.OUTPUT, output)
        // The task's own %hermes_id, filled in by Tasker as it runs.
        putString(TaskerPlugin.ID, "%hermes_id")
        putString(TaskerProtocol.KEY_VARIABLE_REPLACE, "${TaskerPlugin.OUTPUT} ${TaskerPlugin.ID}")
      }
      done(b, "Answer: ${output.ifBlank { "(nothing)" }}", 0, null)
    },
    modifier = Modifier.fillMaxWidth().testTag("tasker-save"),
  ) { Text("Save") }
}

@Composable
private fun MessageEditor(old: Bundle?, deps: TaskerPlugin.Deps, done: (Bundle, String, Int, Array<String>?) -> Unit) {
  var thread by remember { mutableStateOf(old?.getString(TaskerPlugin.THREAD) ?: TaskerPlugin.MAIN) }
  var text by remember { mutableStateOf(old?.getString(TaskerPlugin.TEMPLATE).orEmpty()) }
  var wait by remember { mutableStateOf(old?.getBoolean(TaskerPlugin.WAIT) ?: true) }
  var threads by remember { mutableStateOf(listOf(TaskerPlugin.MAIN to "Main thread")) }
  LaunchedEffect(Unit) {
    val creds = deps.settings().currentCredentials() ?: return@LaunchedEffect
    val recent = runCatching { deps.bridge().recent(creds, 10) }.getOrNull().orEmpty()
    threads = listOf(TaskerPlugin.MAIN to "Main thread") +
      recent.map { it.sessionId to (it.title?.takeIf { t -> t.isNotBlank() } ?: it.preview?.take(40) ?: "Untitled thread") }
  }
  Text(
    "Sends a message to Hermes as you, with Tasker's variables filled in. Hermes' approvals still apply, and commands (/…) can't be sent.",
    color = MaterialTheme.colorScheme.onSurfaceVariant,
  )
  OutlinedTextField(text, { text = it.take(16_000) }, Modifier.fillMaxWidth().testTag("tasker-text"), label = { Text("Message") }, minLines = 3, keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(capitalization = androidx.compose.ui.text.input.KeyboardCapitalization.Sentences))
  Text("Thread", style = MaterialTheme.typography.titleSmall)
  threads.forEach { (id, label) ->
    Row(
      Modifier.fillMaxWidth().selectable(thread == id, role = Role.RadioButton) { thread = id },
      verticalAlignment = Alignment.CenterVertically,
    ) {
      RadioButton(selected = thread == id, onClick = null)
      Text(label, Modifier.padding(start = 12.dp), maxLines = 1)
    }
  }
  Row(verticalAlignment = Alignment.CenterVertically) {
    Column(Modifier.weight(1f)) {
      Text("Wait for the reply")
      Text(io.github.rashkash103.hermes.ui.device.withTaskerCode("Puts it in %hermes_reply for the rest of the task."), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Switch(wait, { wait = it }, Modifier.testTag("tasker-wait"))
  }
  Button(
    enabled = text.isNotBlank(),
    onClick = {
      val b = Bundle().apply {
        putString(TaskerPlugin.KIND, TaskerPlugin.KIND_MESSAGE)
        putString(TaskerPlugin.THREAD, thread)
        putString(TaskerPlugin.TEMPLATE, text)
        putString(TaskerPlugin.TEXT, text)
        putBoolean(TaskerPlugin.WAIT, wait)
        putString(TaskerPlugin.SIG, deps.signer().sign(*TaskerPlugin.signed(thread, text, wait)))
        putString(TaskerProtocol.KEY_VARIABLE_REPLACE, TaskerPlugin.TEXT)
      }
      val label = threads.firstOrNull { it.first == thread }?.second ?: "a thread"
      val relevant = if (wait) {
        arrayOf("${TaskerPlugin.VAR_REPLY}\nHermes' reply\nWhat Hermes answered.", "${TaskerPlugin.VAR_STATUS}\nHow the turn ended\ncomplete, interrupted, error or working.")
      } else {
        null
      }
      done(b, "$label: ${text.take(80)}", if (wait) TaskerPlugin.WAIT_REPLY_MILLIS else TaskerPlugin.WAIT_SEND_MILLIS, relevant)
    },
    modifier = Modifier.fillMaxWidth().testTag("tasker-save"),
  ) { Text("Save") }
}

/**
 * Tasker firing either action. Any app could send this, so a message goes only when its settings
 * carry this app's signature (made in [TaskerEditActivity]), and an answer only to a run waiting on
 * its unguessable id.
 */
class TaskerFireReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    if (intent.action != TaskerProtocol.ACTION_FIRE_SETTING) return
    val b = intent.getBundleExtra(TaskerProtocol.EXTRA_BUNDLE) ?: return
    when (b.getString(TaskerPlugin.KIND)) {
      TaskerPlugin.KIND_ANSWER -> {
        TaskerAnswers.answer(b.getString(TaskerPlugin.ID).orEmpty(), b.getString(TaskerPlugin.OUTPUT).orEmpty())
        if (isOrderedBroadcast) resultCode = TaskerProtocol.RESULT_OK
      }
      TaskerPlugin.KIND_MESSAGE -> {
        val thread = b.getString(TaskerPlugin.THREAD) ?: return
        val template = b.getString(TaskerPlugin.TEMPLATE) ?: return
        val text = b.getString(TaskerPlugin.TEXT) ?: return
        val wait = b.getBoolean(TaskerPlugin.WAIT)
        val sig = b.getString(TaskerPlugin.SIG) ?: return
        if (!TaskerPlugin.deps(context).signer().verify(sig, *TaskerPlugin.signed(thread, template, wait))) {
          if (isOrderedBroadcast) resultCode = TaskerProtocol.RESULT_FAILED
          return
        }
        val completion = intent.getStringExtra(TaskerProtocol.EXTRA_COMPLETION_INTENT)
        val sync = intent.getIntExtra(TaskerProtocol.EXTRA_HOST_CAPABILITIES, 0) and TaskerProtocol.CAPABILITY_SYNCHRONOUS != 0
        if (isOrderedBroadcast && sync && completion != null) resultCode = TaskerProtocol.RESULT_PENDING
        TaskerMessageWorker.enqueue(context, thread, text, wait, completion)
      }
    }
  }
}

/** Sends a "Message Hermes" through the bridge, waits for the reply if asked, and tells Tasker. */
class TaskerMessageWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork(): Result {
    val thread = inputData.getString(KEY_THREAD) ?: return Result.success()
    val text = inputData.getString(KEY_TEXT) ?: return Result.success()
    val wait = inputData.getBoolean(KEY_WAIT, false)
    val completion = inputData.getString(KEY_COMPLETION)
    val deps = TaskerPlugin.deps(applicationContext)
    fun finish(code: Int, vars: Bundle) {
      if (completion != null) TaskerProtocol.finish(applicationContext, Intent().putExtra(TaskerProtocol.EXTRA_COMPLETION_INTENT, completion), code, vars)
    }
    val creds = deps.settings().currentCredentials()
    if (creds == null) {
      finish(TaskerProtocol.RESULT_FAILED, Bundle().apply { putString(TaskerProtocol.VAR_ERROR, "Hermes isn't paired on this phone.") })
      return Result.success()
    }
    try {
      val session = if (thread == TaskerPlugin.MAIN) {
        deps.bridge().main(creds)?.sessionId ?: throw IllegalStateException("Hermes has no Main thread yet.")
      } else {
        thread
      }
      val submission = "tasker_" + TaskerRunner.newId().take(24)
      var reply = deps.bridge().askThread(creds, session, text, submission, if (wait) WAIT_S else 0)
      val deadline = System.currentTimeMillis() + TaskerPlugin.WAIT_REPLY_MILLIS - 30_000
      while (wait && reply.status == "working" && System.currentTimeMillis() < deadline) {
        reply = deps.bridge().waitReply(creds, session, WAIT_S)
      }
      finish(
        TaskerProtocol.RESULT_OK,
        Bundle().apply {
          if (wait) {
            putString(TaskerPlugin.VAR_REPLY, reply.reply)
            putString(TaskerPlugin.VAR_STATUS, reply.status)
          }
        },
      )
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      val why = (e as? BridgeException)?.message ?: e.message ?: "Couldn't reach Hermes."
      finish(TaskerProtocol.RESULT_FAILED, Bundle().apply { putString(TaskerProtocol.VAR_ERROR, why.take(300)) })
    }
    return Result.success()
  }

  companion object {
    private const val KEY_THREAD = "thread"
    private const val KEY_TEXT = "text"
    private const val KEY_WAIT = "wait"
    private const val KEY_COMPLETION = "completion"

    /** Under the app's 30-second read timeout. */
    private const val WAIT_S = 25

    /** A job's data is at most 10 KB, the completion intent's included. */
    private const val MAX_TEXT_BYTES = 8_000

    /** [s] cut to at most [bytes] bytes of UTF-8, on a character's edge. */
    internal fun clip(s: String, bytes: Int): String {
      if (s.toByteArray().size <= bytes) return s
      var n = 0
      val out = StringBuilder()
      for (cp in s.codePoints()) {
        val w = String(Character.toChars(cp)).toByteArray().size
        if (n + w > bytes) break
        n += w
        out.appendCodePoint(cp)
      }
      return out.toString()
    }

    fun enqueue(context: Context, thread: String, text: String, wait: Boolean, completion: String?) {
      val work = OneTimeWorkRequestBuilder<TaskerMessageWorker>()
        .setInputData(workDataOf(KEY_THREAD to thread, KEY_TEXT to clip(text, MAX_TEXT_BYTES), KEY_WAIT to wait, KEY_COMPLETION to completion))
        .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
        .build()
      WorkManager.getInstance(context).enqueue(work)
    }
  }
}
