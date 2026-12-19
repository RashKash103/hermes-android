package io.github.rashkash103.hermes.push

import android.content.Context
import android.util.Log
import org.unifiedpush.android.connector.UnifiedPush

/**
 * UnifiedPush: uses the distributor already chosen, or the phone's default one (ntfy, for
 * example). With none installed there is no push; Settings says how to get one.
 */
class UnifiedPushRegistrar(private val context: Context) : PushRegistrar {
  override val transport = "unifiedpush"

  override fun register() {
    UnifiedPush.tryUseCurrentOrDefaultDistributor(context) { ok ->
      if (ok) {
        UnifiedPush.register(context, INSTANCE, "Hermes", null)
      } else {
        Log.i(TAG, "no UnifiedPush distributor installed")
      }
    }
  }

  override fun unregister() {
    UnifiedPush.unregister(context, INSTANCE)
  }

  /** Whether a distributor is installed, for Settings. */
  fun available(): Boolean = UnifiedPush.getDistributors(context).isNotEmpty()

  companion object {
    const val INSTANCE = "default"
    private const val TAG = "HermesPush"
  }
}
