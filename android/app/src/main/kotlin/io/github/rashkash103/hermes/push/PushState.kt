package io.github.rashkash103.hermes.push

import android.content.Context

/**
 * Whether the bridge has a push target for this phone. A run's live notification is cleared by
 * the run's push, so without one it isn't shown: it would stay until it timed out.
 */
class PushState(context: Context) : io.github.rashkash103.hermes.core.rpc.BridgeStatusStore {
  private val prefs = context.getSharedPreferences("push", Context.MODE_PRIVATE)

  /** When the bridge last said Hermes went down (a status push); kept so an app opened later knows. */
  override var downSince: Long?
    get() = prefs.getLong(DOWN, 0L).takeIf { it > 0 }
    set(value) = prefs.edit().putLong(DOWN, value ?: 0L).apply()

  var ready: Boolean
    get() = prefs.getBoolean(KEY, false)
    set(value) = prefs.edit().putBoolean(KEY, value).apply()

  private companion object {
    const val KEY = "ready"
    const val DOWN = "down_since"
  }
}
