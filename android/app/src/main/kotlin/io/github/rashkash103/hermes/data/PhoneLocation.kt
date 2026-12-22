package io.github.rashkash103.hermes.data

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.os.CancellationSignal
import android.os.SystemClock
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/** Where the phone is now: for arrival routines' places and for Hermes' phone_location. */
class PhoneLocation(private val context: Context) {
  fun allowed(): Boolean = context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
    context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

  /** A fix, with a street address when [address] and Android can tell one. */
  @SuppressLint("MissingPermission") // allowed() first, and a permission taken away meanwhile throws into runCatching
  suspend fun here(address: Boolean = false): Located {
    if (!allowed()) return Located.Failed("The Hermes app doesn't have Android's location permission.")
    val manager = context.getSystemService(LocationManager::class.java) ?: return Located.Failed("This phone has no location service.")
    val provider = listOf(LocationManager.FUSED_PROVIDER, LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
      .firstOrNull { manager.isProviderEnabled(it) } ?: return Located.Failed("Location is off on the phone.")
    // A fix from the last two minutes is where the phone is; otherwise wait for a fresh one.
    val recent = manager.getProviders(true).mapNotNull { runCatching { manager.getLastKnownLocation(it) }.getOrNull() }
      .filter { ageNanos(it) < 120_000_000_000L }
      .minByOrNull { if (it.hasAccuracy()) it.accuracy else Float.MAX_VALUE }
    val found = recent ?: withTimeoutOrNull(30_000) {
      suspendCancellableCoroutine<Location?> { cont ->
        val cancel = CancellationSignal()
        cont.invokeOnCancellation { cancel.cancel() }
        runCatching { manager.getCurrentLocation(provider, cancel, context.mainExecutor) { cont.resumeWith(Result.success(it)) } }
          .onFailure { if (cont.isActive) cont.resumeWith(Result.success(null)) }
      }
    } ?: return Located.Failed("The phone couldn't tell where it is just now.")
    return Located.Found(
      Fix(
        found.latitude, found.longitude, found.accuracy.takeIf { found.hasAccuracy() }?.toInt(), ageNanos(found) / 1_000_000_000L,
        if (address) addressOf(found) else null,
      ),
    )
  }

  private fun ageNanos(l: Location) = (SystemClock.elapsedRealtimeNanos() - l.elapsedRealtimeNanos).coerceAtLeast(0)

  private suspend fun addressOf(l: Location): String? {
    if (!Geocoder.isPresent()) return null
    return withTimeoutOrNull(5_000) {
      suspendCancellableCoroutine { cont ->
        runCatching {
          Geocoder(context).getFromLocation(
            l.latitude, l.longitude, 1,
            object : Geocoder.GeocodeListener {
              override fun onGeocode(addresses: MutableList<android.location.Address>) {
                if (cont.isActive) cont.resumeWith(Result.success(addresses.firstOrNull()?.getAddressLine(0)))
              }

              override fun onError(errorMessage: String?) {
                if (cont.isActive) cont.resumeWith(Result.success(null))
              }
            },
          )
        }.onFailure { if (cont.isActive) cont.resumeWith(Result.success(null)) }
      }
    }
  }
}
