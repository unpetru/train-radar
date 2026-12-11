package ro.trainradar.car

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.Json
import ro.trainradar.tracking.ContactMessenger

/** Everything the car screen and its notification show. */
data class CarTrip(
    val dest: CarPlace,
    val startedAtMs: Long,
    val route: List<Pair<Double, Double>> = emptyList(),
    val fix: RouteFix? = null,
    val routedAtMs: Long = 0,
    val myLat: Double? = null,
    val myLon: Double? = null,
    val speedKmh: Int? = null,
    val remainingM: Double? = null,
    val etaEpoch: Long? = null,
    val arrived: Boolean = false,
    val arrivedAtMs: Long? = null,
    val sent: ContactMessenger.Result? = null,
    val serviceRunning: Boolean = false,
)

/** The car trip in progress (one at a time), shared by the screen and [CarService]. */
object CarTracker {
    private val _state = MutableStateFlow<CarTrip?>(null)
    val state: StateFlow<CarTrip?> = _state
    val isActive get() = _state.value != null

    fun begin(dest: CarPlace) {
        _state.value = CarTrip(dest, System.currentTimeMillis())
    }

    fun update(f: (CarTrip) -> CarTrip) {
        _state.value?.let { _state.value = f(it) }
    }

    fun end() {
        _state.value = null
    }

    // ---------- saved trip, so the service can pick it up again ----------

    private val json = Json { ignoreUnknownKeys = true }
    private fun prefs(c: Context) = c.getSharedPreferences("car", Context.MODE_PRIVATE)

    fun save(c: Context, dest: CarPlace, startedAtMs: Long) =
        prefs(c).edit().putString("dest", json.encodeToString(CarPlace.serializer(), dest))
            .putLong("started", startedAtMs).remove("sent").apply()

    fun saved(c: Context): Pair<CarPlace, Long>? {
        val p = prefs(c)
        val d = p.getString("dest", null) ?: return null
        val place = runCatching { json.decodeFromString(CarPlace.serializer(), d) }.getOrNull() ?: return null
        return place to p.getLong("started", 0)
    }

    fun markSent(c: Context, r: ContactMessenger.Result) = prefs(c).edit().putString("sent", r.name).apply()

    /** How the contact was told on this trip, or null if not yet (kept across restarts). */
    fun sentResult(c: Context): ContactMessenger.Result? =
        runCatching { prefs(c).getString("sent", null) }.getOrNull()?.let { n -> ContactMessenger.Result.entries.firstOrNull { it.name == n } }

    fun wasSent(c: Context) = sentResult(c) != null
    fun clear(c: Context) = prefs(c).edit().clear().apply()
}
