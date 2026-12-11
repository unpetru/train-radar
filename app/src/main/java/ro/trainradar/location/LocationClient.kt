package ro.trainradar.location

import android.annotation.SuppressLint
import android.content.Context
import android.os.Looper
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import ro.trainradar.engine.Fix

/** GPS fixes. GPS needs no mobile signal, so this keeps working offline. */
class LocationClient(context: Context) {
    private val fused = LocationServices.getFusedLocationProviderClient(context)

    /** [intervalMs]: 2 s near stations, longer in battery-saver mode on long open stretches. */
    @SuppressLint("MissingPermission")
    fun fixes(intervalMs: Long = 2_000): Flow<Fix> = callbackFlow {
        val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, intervalMs)
            .setMinUpdateIntervalMillis((intervalMs / 2).coerceAtLeast(1_000))
            .build()
        val callback = object : LocationCallback() {
            override fun onLocationResult(result: LocationResult) {
                for (l in result.locations) {
                    trySend(
                        Fix(
                            lat = l.latitude,
                            lon = l.longitude,
                            speedMps = if (l.hasSpeed()) l.speed else null,
                            accuracyM = if (l.hasAccuracy()) l.accuracy else 999f,
                            timeMs = l.time,
                        )
                    )
                }
            }
        }
        fused.requestLocationUpdates(request, callback, Looper.getMainLooper())
        awaitClose { fused.removeLocationUpdates(callback) }
    }
}
