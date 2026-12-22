package io.github.rashkash103.hermes.arrival

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import io.github.rashkash103.hermes.data.Arrival

/**
 * The phone's proximity alerts for the arrivals (LocationManager, so no Google services): one per
 * place, firing ArrivalReceiver on the way in. Android drops them on a reboot; BootReceiver sets
 * them again. Without location "all the time" they can't fire with the app closed.
 */
object ArrivalAlerts {
  private const val PREFS = "arrival_alerts"
  private const val KEY_IDS = "ids"

  fun canWatch(context: Context): Boolean =
    context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

  fun canWatchClosed(context: Context): Boolean =
    canWatch(context) && context.checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED

  private fun intent(context: Context, id: String): PendingIntent = PendingIntent.getBroadcast(
    context,
    id.hashCode(),
    Intent(context, ArrivalReceiver::class.java).setAction(ArrivalReceiver.ACTION).putExtra(ArrivalReceiver.EXTRA_ID, id),
    // Mutable: the system adds whether it's entering or leaving.
    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
  )

  /** Sets an alert for each enabled arrival and drops the others'. */
  @SuppressLint("MissingPermission") // checked in canWatch
  fun sync(context: Context, arrivals: List<Arrival>) {
    val manager = context.getSystemService(LocationManager::class.java) ?: return
    val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    val before = prefs.getStringSet(KEY_IDS, emptySet()).orEmpty()
    val watched = if (canWatch(context)) arrivals.filter { it.enabled } else emptyList()
    (before - watched.map { it.id }.toSet()).forEach { manager.removeProximityAlert(intent(context, it)) }
    watched.forEach { a -> manager.addProximityAlert(a.lat, a.lon, a.radiusM.toFloat(), -1, intent(context, a.id)) }
    prefs.edit().putStringSet(KEY_IDS, watched.map { it.id }.toSet()).apply()
  }
}
