package ro.trainradar.tracking

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import ro.trainradar.data.Weather
import ro.trainradar.engine.Fix
import ro.trainradar.engine.Phase
import ro.trainradar.engine.TripEngine
import ro.trainradar.engine.TripState
import ro.trainradar.model.TrainTimetable
import java.time.LocalDate

data class Tracking(
    val train: TrainTimetable,
    val serviceDate: LocalDate,
    val destIndex: Int,
    val trip: TripState,
    val myLat: Double? = null,
    val myLon: Double? = null,
    val weatherHere: Weather? = null,
    val weatherDest: Weather? = null,
    /** True while the background service runs (GPS, notification, alerts). */
    val serviceRunning: Boolean = false,
    /** GPS interval currently used, in seconds. */
    val gpsIntervalSec: Int? = null,
    /** Train I change to at my destination, if any. */
    val connection: Connection? = null,
    /** Delay announced by the railway (Transitous real-time feed), when available. */
    val official: OfficialDelay? = null,
) {
    /** Minutes between my estimated arrival and the connecting train's departure. */
    val connectionMarginSec: Long? get() = connection?.let { it.depEpoch - trip.destEstEpoch }
}

/**
 * The one trip being followed. Shared by the screen and the background service,
 * so the trip keeps going when the screen is off or the app is closed.
 */
object TripTracker {
    private val _state = MutableStateFlow<Tracking?>(null)
    val state: StateFlow<Tracking?> = _state

    private var engine: TripEngine? = null
    private var lastFixMs = 0L
    private var stats = TripStats()

    val isActive: Boolean get() = engine != null

    @Synchronized
    fun begin(train: TrainTimetable, date: LocalDate, destIndex: Int, here: Weather?, dest: Weather?) {
        val cur = _state.value
        if (engine != null && cur != null && cur.train.number == train.number &&
            cur.serviceDate == date && cur.destIndex == destIndex
        ) return
        val e = TripEngine(train, date, destIndex)
        engine = e
        lastFixMs = 0
        stats = TripStats()
        _state.value = Tracking(
            train, date, e.destIndex, e.stateFromClock(System.currentTimeMillis()),
            weatherHere = here, weatherDest = dest, connection = cur?.connection?.takeIf { cur.train.number == train.number },
        )
    }

    /** Stops following; saves the trip in the history if the train actually moved with me. */
    @Synchronized
    fun end(context: Context) {
        val t = _state.value
        if (t != null && stats.distanceM >= 1_000) {
            val pts = t.train.points
            fun nameAt(along: Double?) = pts.minByOrNull { kotlin.math.abs(it.kmM - (along ?: 0.0)) }?.name ?: ""
            runCatching {
                History.add(
                    context,
                    TripRecord(
                        number = t.train.number,
                        title = t.train.title,
                        operatorName = t.train.operatorName,
                        date = t.serviceDate.toString(),
                        from = nameAt(stats.firstAlongM),
                        to = nameAt(stats.lastAlongM),
                        distanceKm = stats.distanceM / 1000.0,
                        maxSpeedKmh = stats.maxSpeedKmh,
                        finalDelaySec = stats.lastDelaySec,
                        avgDelaySec = stats.avgDelaySec,
                        startedAtMs = stats.startedAtMs,
                        endedAtMs = System.currentTimeMillis(),
                    ),
                )
            }
        }
        engine = null
        stats = TripStats()
        _state.value = null
    }

    @Synchronized
    fun onFix(fix: Fix) {
        val e = engine ?: return
        if (fix.accuracyM > 150) return
        lastFixMs = System.currentTimeMillis()
        val trip = e.update(fix)
        if (trip.phase != Phase.OFF_ROUTE) stats.add(trip.alongM, trip.speedKmh, trip.delaySec)
        _state.update { it?.copy(trip = trip, myLat = fix.lat, myLon = fix.lon) }
    }

    /** Keeps the estimate moving while GPS is silent (start-up, tunnels). */
    @Synchronized
    fun tick() {
        val e = engine ?: return
        if (System.currentTimeMillis() - lastFixMs > 30_000) {
            _state.update { it?.copy(trip = e.stateFromClock(System.currentTimeMillis())) }
        }
    }

    fun setWeather(here: Weather? = null, dest: Weather? = null) = _state.update { t ->
        t?.copy(weatherHere = here ?: t.weatherHere, weatherDest = dest ?: t.weatherDest)
    }

    fun setService(running: Boolean, gpsIntervalSec: Int? = null) = _state.update {
        it?.copy(serviceRunning = running, gpsIntervalSec = gpsIntervalSec)
    }

    fun setConnection(c: Connection?) = _state.update { it?.copy(connection = c) }

    fun setOfficial(o: OfficialDelay?) = _state.update { it?.copy(official = o) }
}
