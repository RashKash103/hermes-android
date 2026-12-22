package io.github.rashkash103.hermes.arrival

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.location.LocationManager
import dagger.hilt.android.AndroidEntryPoint
import io.github.rashkash103.hermes.data.ArrivalStore
import io.github.rashkash103.hermes.data.Outbox
import io.github.rashkash103.hermes.data.SettingsStore
import io.github.rashkash103.hermes.di.AppScope
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Arriving at a place: its prompt goes to the Main thread through the outbox, at most once an hour. */
@AndroidEntryPoint
class ArrivalReceiver : BroadcastReceiver() {
  @Inject lateinit var arrivals: ArrivalStore
  @Inject lateinit var outbox: Outbox
  @Inject lateinit var settings: SettingsStore
  @Inject @AppScope lateinit var scope: CoroutineScope

  override fun onReceive(context: Context, intent: Intent) {
    if (intent.action != ACTION || !intent.getBooleanExtra(LocationManager.KEY_PROXIMITY_ENTERING, false)) return
    val id = intent.getStringExtra(EXTRA_ID) ?: return
    val pending = goAsync()
    scope.launch {
      try {
        val main = settings.mainSessionId.first() ?: return@launch
        val arrival = arrivals.take(id, System.currentTimeMillis()) ?: return@launch
        outbox.add(main, arrival.prompt)
      } finally {
        pending.finish()
      }
    }
  }

  companion object {
    const val ACTION = "io.github.rashkash103.hermes.ARRIVED"
    const val EXTRA_ID = "arrival_id"
  }
}

/** After a reboot or an update, Android has dropped the proximity alerts: set them again. */
@AndroidEntryPoint
class ArrivalBootReceiver : BroadcastReceiver() {
  @Inject lateinit var arrivals: ArrivalStore

  override fun onReceive(context: Context, intent: Intent) {
    if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
      ArrivalAlerts.sync(context, arrivals.items.value)
    }
  }
}
