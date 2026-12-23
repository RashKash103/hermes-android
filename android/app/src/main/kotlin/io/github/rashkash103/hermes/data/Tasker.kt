package io.github.rashkash103.hermes.data

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.PatternMatcher
import io.github.rashkash103.hermes.BuildConfig
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** A Tasker task the user lets Hermes run, with what it does in their words (for the model). */
@Serializable
data class TaskerTask(val name: String, val about: String = "")

/**
 * Tasker's own protocol, from its published TaskerIntent.java (running a task by name) and
 * TaskerPlugin.java with the Locale plugin API (this app's plugin actions); docs/tasker.md.
 */
object TaskerProtocol {
  /** Tasker from the Play Store, then the direct download. Debug builds also know the e2e's stand-in. */
  val packages: List<String> = listOf("net.dinglisch.android.taskerm", "net.dinglisch.android.tasker") +
    listOfNotNull(BuildConfig.FAKE_TASKER.ifEmpty { null })

  /**
   * The actions are the same whichever Tasker package is installed: TaskerIntent builds them from
   * "net.dinglisch.android.tasker", never from the Play Store's "…taskerm".
   */
  const val ACTION_TASK = "net.dinglisch.android.tasker.ACTION_TASK"
  const val ACTION_TASK_COMPLETE = "net.dinglisch.android.tasker.ACTION_TASK_COMPLETE"

  /** The permission to run tasks, which both Tasker packages (and the e2e's stand-in) declare. */
  const val RUN_PERMISSION = "net.dinglisch.android.tasker.PERMISSION_RUN_TASKS"

  /** Tasker's prefs, under the same authority for both packages (TaskerIntent's TASKER_PREFS_URI). */
  fun prefsUri(pkg: String): Uri =
    Uri.parse("content://" + (if (pkg == BuildConfig.FAKE_TASKER && pkg.isNotEmpty()) pkg else "net.dinglisch.android.tasker") + "/prefs")

  const val EXTRA_TASK_NAME = "task_name"
  const val EXTRA_TASK_PRIORITY = "task_priority"
  const val EXTRA_VAR_NAMES = "varNames"
  const val EXTRA_VAR_VALUES = "varValues"
  const val EXTRA_SUCCESS = "success"
  const val EXTRA_TASK_OUTPUT = "output"

  // The Locale plugin API, which Tasker hosts.
  const val ACTION_EDIT_SETTING = "com.twofortyfouram.locale.intent.action.EDIT_SETTING"
  const val ACTION_FIRE_SETTING = "com.twofortyfouram.locale.intent.action.FIRE_SETTING"
  const val EXTRA_BUNDLE = "com.twofortyfouram.locale.intent.extra.BUNDLE"
  const val EXTRA_BLURB = "com.twofortyfouram.locale.intent.extra.BLURB"

  // Tasker's additions to it (TaskerPlugin.java).
  const val EXTRA_HOST_CAPABILITIES = "net.dinglisch.android.tasker.extras.HOST_CAPABILITIES"
  const val CAPABILITY_SYNCHRONOUS = 32
  const val KEY_VARIABLE_REPLACE = "net.dinglisch.android.tasker.extras.VARIABLE_REPLACE_KEYS"
  const val EXTRA_RELEVANT_VARIABLES = "net.dinglisch.android.tasker.RELEVANT_VARIABLES"
  const val EXTRA_REQUESTED_TIMEOUT = "net.dinglisch.android.tasker.extras.REQUESTED_TIMEOUT"
  const val EXTRA_COMPLETION_INTENT = "net.dinglisch.android.tasker.extras.COMPLETION_INTENT"
  const val EXTRA_RESULT_CODE = "net.dinglisch.android.tasker.extras.RESULT_CODE"
  const val EXTRA_VARIABLES = "net.dinglisch.android.tasker.extras.VARIABLES"
  const val RESULT_OK = -1
  const val RESULT_FAILED = 2
  const val RESULT_PENDING = 3
  const val VAR_ERROR = "%errmsg"

  /**
   * A Tasker variable name a plugin may set: %, then lower case, at least three characters, no
   * leading or trailing underscore (TaskerPlugin.variableNameValid).
   */
  fun validVariable(name: String) = Regex("^%[a-z][a-z0-9_]+[a-z0-9]$").matches(name)

  /** Sends Tasker's completion for a synchronous plugin action [fire], with [vars] (Tasker's signalFinish). */
  fun finish(context: Context, fire: Intent, code: Int, vars: Bundle?) {
    val uri = fire.getStringExtra(EXTRA_COMPLETION_INTENT) ?: return
    val done = try {
      Intent.parseUri(uri, Intent.URI_INTENT_SCHEME)
    } catch (_: Exception) {
      return
    }
    done.putExtra(EXTRA_RESULT_CODE, code)
    if (vars != null) done.putExtra(EXTRA_VARIABLES, vars)
    context.sendBroadcast(done)
  }
}

/** Where Tasker stands on this phone, for the settings page and a refused run. */
enum class TaskerStatus { NotInstalled, NoPermission, NotEnabled, NoExternalAccess, Ready }

/**
 * Runs the user's allowed Tasker tasks for Hermes. A task gets its inputs as local variables
 * (%hermes_<name>, all of them as %hermes_inputs JSON) and %hermes_id, which its "Answer Hermes"
 * action (this app's plugin) sends back with the result; a task without one ends the wait when
 * Tasker says it finished.
 */
class TaskerRunner(private val context: Context, private val allowed: suspend () -> List<TaskerTask>) {
  fun installed(): String? = TaskerProtocol.packages.firstOrNull {
    try {
      context.packageManager.getPackageInfo(it, 0)
      true
    } catch (_: PackageManager.NameNotFoundException) {
      false
    }
  }

  fun status(): TaskerStatus {
    val pkg = installed() ?: return TaskerStatus.NotInstalled
    if (context.checkSelfPermission(TaskerProtocol.RUN_PERMISSION) != PackageManager.PERMISSION_GRANTED) return TaskerStatus.NoPermission
    if (pref(pkg, "enabled") == false) return TaskerStatus.NotEnabled
    if (pref(pkg, "ext_access") == false) return TaskerStatus.NoExternalAccess
    return TaskerStatus.Ready
  }

  /** One of Tasker's preferences through its provider; null when it can't be read. */
  private fun pref(pkg: String, column: String): Boolean? = try {
    context.contentResolver.query(TaskerProtocol.prefsUri(pkg), arrayOf(column), null, null, null)?.use { c ->
      if (c.moveToFirst()) c.getString(0) == "true" else null
    }
  } catch (_: Exception) {
    null
  }

  suspend fun tasks(): JsonObject = ToolAnswer.ok(
    buildJsonObject {
      put(
        "tasks",
        kotlinx.serialization.json.JsonArray(
          allowed().map { t -> buildJsonObject { put("name", t.name); put("about", t.about) } },
        ),
      )
    },
  )

  suspend fun run(payload: JsonObject): JsonObject {
    val name = (payload["task"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
    val task = allowed().firstOrNull { it.name == name }
      ?: return ToolAnswer.failed("The user hasn't allowed a Tasker task called \"$name\". Call phone_tasker_tasks for the ones they did.")
    val pkg = installed() ?: return ToolAnswer.failed("Tasker isn't installed on the phone.")
    when (status()) {
      TaskerStatus.NoPermission -> return ToolAnswer.failed("The Hermes app doesn't have Tasker's permission to run tasks. The user can allow it in Hermes on this phone > Tasker.")
      TaskerStatus.NotEnabled -> return ToolAnswer.failed("Tasker is switched off on the phone.")
      TaskerStatus.NoExternalAccess -> return ToolAnswer.failed("Tasker's \"Allow External Access\" setting is off, so other apps can't run its tasks. The user can turn it on in Tasker's preferences.")
      else -> {}
    }
    val inputs = (payload["inputs"] as? JsonObject).orEmpty()
      .mapNotNull { (k, v) -> (v as? JsonPrimitive)?.contentOrNull?.let { k to it } }
      .filter { (k, _) -> TaskerProtocol.validVariable("%hermes_$k") }
    val id = newId()
    val answer = CompletableDeferred<Pair<Boolean, String?>>()
    TaskerAnswers.waiting[id] = answer
    // Tasker says when the task ends: one without Answer Hermes ends the wait then, unanswered.
    val ended = object : BroadcastReceiver() {
      override fun onReceive(c: Context, i: Intent) {
        answer.complete(false to i.getStringExtra(TaskerProtocol.EXTRA_TASK_OUTPUT))
      }
    }
    val filter = IntentFilter(TaskerProtocol.ACTION_TASK_COMPLETE).apply {
      addDataScheme("task")
      addDataPath(task.name, PatternMatcher.PATTERN_LITERAL)
    }
    context.registerReceiver(ended, filter, Context.RECEIVER_EXPORTED)
    try {
      val names = arrayListOf("%hermes_id", "%hermes_inputs")
      val values = arrayListOf(id, JsonObject(inputs.associate { (k, v) -> k to JsonPrimitive(v) }).toString())
      inputs.forEach { (k, v) ->
        names += "%hermes_$k"
        values += v
      }
      context.sendBroadcast(
        Intent(TaskerProtocol.ACTION_TASK)
          .setPackage(pkg)
          // Unique, as TaskerIntent makes each one.
          .setData(Uri.parse("id:$id"))
          .putExtra(TaskerProtocol.EXTRA_TASK_NAME, task.name)
          .putExtra(TaskerProtocol.EXTRA_TASK_PRIORITY, 5)
          .putStringArrayListExtra(TaskerProtocol.EXTRA_VAR_NAMES, names)
          .putStringArrayListExtra(TaskerProtocol.EXTRA_VAR_VALUES, values),
      )
      val (finished, output) = withTimeoutOrNull(WAIT_MILLIS) { answer.await() } ?: (false to null)
      return ToolAnswer.ok(
        buildJsonObject {
          put("task", task.name)
          put("finished", finished)
          output?.takeIf { it.isNotBlank() }?.let { put("output", it.take(MAX_OUTPUT)) }
        },
      )
    } finally {
      TaskerAnswers.waiting.remove(id)
      runCatching { context.unregisterReceiver(ended) }
    }
  }

  companion object {
    const val WAIT_MILLIS = 60_000L
    const val MAX_OUTPUT = 4000
    private val random = SecureRandom()

    fun newId(): String = ByteArray(16).also(random::nextBytes).joinToString("") { "%02x".format(it) }
  }
}

/** Tasks waiting on their "Answer Hermes", by the id only that run's task was given. */
object TaskerAnswers {
  val waiting = ConcurrentHashMap<String, CompletableDeferred<Pair<Boolean, String?>>>()

  /** An Answer Hermes fired: true if a run was waiting on [id]. */
  fun answer(id: String, output: String): Boolean = waiting[id]?.complete(true to output) == true
}

/**
 * Signs the "Message Hermes" actions the user sets up in this app, so the plugin receiver, which
 * any app could call, sends only what they made: another app can't forge one without the key.
 */
class TaskerSigner(private val key: () -> ByteArray) {
  fun sign(vararg parts: String): String {
    val mac = Mac.getInstance("HmacSHA256")
    mac.init(SecretKeySpec(key(), "HmacSHA256"))
    parts.forEach { mac.update(it.toByteArray()); mac.update(0) }
    return mac.doFinal().joinToString("") { "%02x".format(it) }
  }

  fun verify(sig: String, vararg parts: String): Boolean = MessageDigest.isEqual(sig.toByteArray(), sign(*parts).toByteArray())
}
