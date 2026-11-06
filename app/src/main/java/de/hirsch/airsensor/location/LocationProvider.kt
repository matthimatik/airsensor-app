package de.hirsch.airsensor.location

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

data class GeoPosition(val latitude: Double, val longitude: Double)

/**
 * Einmalige GPS-Fix-Ermittlung – nur während die App offen ist.
 */
class LocationProvider(context: Context) {

    private val appContext = context.applicationContext

    @SuppressLint("MissingPermission") // Berechtigung prüft der Aufrufer
    @Suppress("DEPRECATION")
    suspend fun currentLocation(timeoutMs: Long = 15_000): GeoPosition? {
        val manager = appContext.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val provider = when {
            manager.isProviderEnabled(LocationManager.GPS_PROVIDER) ->
                LocationManager.GPS_PROVIDER
            manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER) ->
                LocationManager.NETWORK_PROVIDER
            else -> return null
        }

        // Zuletzt bekannter Standort reicht meist sofort (Van-Standort).
        val last = manager.getLastKnownLocation(provider)
        if (last != null && System.currentTimeMillis() - last.time < 10 * 60_000) {
            return GeoPosition(last.latitude, last.longitude)
        }

        return suspendCancellableCoroutine { cont ->
            val listener = object : android.location.LocationListener {
                override fun onLocationChanged(location: Location) {
                    manager.removeUpdates(this)
                    if (cont.isActive) {
                        cont.resume(GeoPosition(location.latitude, location.longitude))
                    }
                }

                override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
                override fun onProviderEnabled(provider: String) = Unit
                override fun onProviderDisabled(provider: String) = Unit
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                manager.getCurrentLocation(
                    provider, null, appContext.mainExecutor
                ) { location ->
                    if (cont.isActive) {
                        cont.resume(
                            location?.let { GeoPosition(it.latitude, it.longitude) }
                        )
                    }
                }
            } else {
                manager.requestSingleUpdate(provider, listener, appContext.mainLooper)
            }
            cont.invokeOnCancellation { manager.removeUpdates(listener) }
        }
    }
}
