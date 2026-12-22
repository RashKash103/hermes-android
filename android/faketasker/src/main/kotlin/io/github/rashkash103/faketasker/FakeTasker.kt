package io.github.rashkash103.faketasker

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.util.Log

private const val TAG = "faketasker"
private const val FIRE = "com.twofortyfouram.locale.intent.action.FIRE_SETTING"
private const val EDIT = "com.twofortyfouram.locale.intent.action.EDIT_SETTING"
private const val EXTRA_BUNDLE = "com.twofortyfouram.locale.intent.extra.BUNDLE"
private const val EXTRA_BLURB = "com.twofortyfouram.locale.intent.extra.BLURB"
private const val REPLACE_KEYS = "net.dinglisch.android.tasker.extras.VARIABLE_REPLACE_KEYS"
private const val HOST_CAPABILITIES = "net.dinglisch.android.tasker.extras.HOST_CAPABILITIES"
private const val COMPLETION = "net.dinglisch.android.tasker.extras.COMPLETION_INTENT"
private const val RESULT_CODE = "net.dinglisch.android.tasker.extras.RESULT_CODE"
private const val VARIABLES = "net.dinglisch.android.tasker.extras.VARIABLES"

/** Tasker's prefs provider: enabled, and other apps may run its tasks. */
class Prefs : ContentProvider() {
  override fun onCreate() = true

  override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, sort: String?): Cursor =
    MatrixCursor(projection ?: arrayOf("enabled")).apply { addRow(Array(projection?.size ?: 1) { "true" }) }

  override fun getType(uri: Uri): String? = null
  override fun insert(uri: Uri, values: ContentValues?): Uri? = null
  override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
  override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0
}

/** Sends every app's plugin receiver [intent] (FIRE_SETTING), as Tasker fires a plugin action. */
private fun fire(context: Context, bundle: Bundle, completion: Intent?) {
  val intent = Intent(FIRE).putExtra(EXTRA_BUNDLE, bundle).putExtra(HOST_CAPABILITIES, 32 or 8 or 16)
  completion?.let { intent.putExtra(COMPLETION, it.toUri(Intent.URI_INTENT_SCHEME)) }
  context.packageManager.queryBroadcastReceivers(Intent(FIRE), 0).forEach { r ->
    context.sendOrderedBroadcast(Intent(intent).setClassName(r.activityInfo.packageName, r.activityInfo.name), null)
  }
}

/**
 * Runs a task by name as Tasker would, as if the task were one "Answer Hermes" action whose result
 * is "<task> ran with <inputs>": the task's local variables filled into the action's bundle.
 */
class RunTask : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val task = intent.getStringExtra("task_name") ?: return
    val names = intent.getStringArrayListExtra("varNames").orEmpty()
    val values = intent.getStringArrayListExtra("varValues").orEmpty()
    val vars = names.zip(values).toMap()
    Log.i(TAG, "running $task with $vars")
    if (task == "Silent") return
    fire(
      context,
      Bundle().apply {
        putString("hermes.kind", "answer")
        putString("hermes.id", vars["%hermes_id"].orEmpty())
        putString("hermes.output", "$task ran with ${vars["%hermes_inputs"]}")
      },
      null,
    )
  }
}

/**
 * The e2e's Tasker UI. `am start -n …/.Host --es edit Message` opens the app's "Message Hermes"
 * setup and keeps what it returns; `--es fire 1 --es with <text>` then fires it, with %fake in its
 * text replaced by <text>, and Done logs the result.
 */
class Host : Activity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    val edit = intent.getStringExtra("edit")
    if (edit != null) {
      val target = packageManager.queryIntentActivities(Intent(EDIT), 0).firstOrNull { it.activityInfo.name.endsWith("$edit" + "Hermes") }
      if (target == null) {
        Log.i(TAG, "no plugin action $edit")
        finish()
        return
      }
      startActivityForResult(Intent(EDIT).setClassName(target.activityInfo.packageName, target.activityInfo.name), 1)
      return
    }
    if (intent.getStringExtra("fire") != null) {
      val saved = load(this)
      if (saved == null) {
        Log.i(TAG, "nothing set up to fire")
      } else {
        val with = intent.getStringExtra("with").orEmpty()
        val b = Bundle(saved)
        saved.getString(REPLACE_KEYS).orEmpty().split(" ").filter { it.isNotEmpty() }.forEach { k ->
          b.getString(k)?.let { b.putString(k, it.replace("%fake", with)) }
        }
        fire(this, b, Intent(this, Done::class.java))
        Log.i(TAG, "fired")
      }
    }
    finish()
  }

  @Deprecated("Activity results, as Tasker gets them")
  override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
    super.onActivityResult(requestCode, resultCode, data)
    if (resultCode == RESULT_OK) {
      data?.getBundleExtra(EXTRA_BUNDLE)?.let { save(this, it) }
      Log.i(TAG, "set up: ${data?.getStringExtra(EXTRA_BLURB)}")
    } else {
      Log.i(TAG, "set up cancelled")
    }
    finish()
  }

  companion object {
    // What the action's setup returned, kept as Tasker keeps it: its strings and switches.
    fun save(context: Context, b: Bundle) {
      val e = context.getSharedPreferences("saved", MODE_PRIVATE).edit().clear()
      b.keySet().forEach { k ->
        @Suppress("DEPRECATION")
        when (val v = b.get(k)) {
          is String -> e.putString("s:$k", v)
          is Boolean -> e.putBoolean("b:$k", v)
        }
      }
      e.commit()
    }

    fun load(context: Context): Bundle? {
      val all = context.getSharedPreferences("saved", MODE_PRIVATE).all
      if (all.isEmpty()) return null
      return Bundle().apply {
        all.forEach { (k, v) ->
          when {
            k.startsWith("s:") -> putString(k.drop(2), v as String)
            k.startsWith("b:") -> putBoolean(k.drop(2), v as Boolean)
          }
        }
      }
    }
  }
}

/** A synchronous plugin action's end, as Tasker hears it: logged for the e2e. */
class Done : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val vars = intent.getBundleExtra(VARIABLES)
    val shown = vars?.keySet()?.sorted()?.joinToString(" ") { "$it=${vars.getString(it)}" }.orEmpty()
    Log.i(TAG, "done ${intent.getIntExtra(RESULT_CODE, 0)} $shown")
  }
}
