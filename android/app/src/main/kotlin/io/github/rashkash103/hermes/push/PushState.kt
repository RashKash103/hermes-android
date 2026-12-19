package io.github.rashkash103.hermes.push

import android.content.Context

/**
 * Whether the bridge has a push target for this phone. A run's live notification is cleared by
 * the run's push, so without one it isn't shown: it would stay until it timed out.
 */
class PushState(context: Context) {
  private val prefs = context.getSharedPreferences("push", Context.MODE_PRIVATE)

  var ready: Boolean
    get() = prefs.getBoolean(KEY, false)
    set(value) = prefs.edit().putBoolean(KEY, value).apply()

  private companion object {
    const val KEY = "ready"
  }
}
