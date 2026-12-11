package ro.trainradar.tracking

import ro.trainradar.engine.Phase
import ro.trainradar.engine.TripState
import ro.trainradar.model.TrainTimetable

sealed interface AlertEvent {
    /** Time to get ready: my stop is close. */
    data class WakeUp(val minutesLeft: Int, val distM: Double) : AlertEvent

    /** Delay grew past a new 5-minute step. */
    data class DelayUp(val delayMin: Int, val destEstEpoch: Long) : AlertEvent

    /** Arrived a while ago: stop following to save battery. */
    data object AutoStop : AlertEvent

    /** The change of train got tight, or will probably be missed. */
    data class ConnectionRisk(val marginSec: Long, val risk: ro.trainradar.tracking.ConnectionRisk) : AlertEvent

    /** The train left the stop before mine: tell my contact when I arrive. */
    data class TellContact(val fromIndex: Int) : AlertEvent
}

/** What has already been announced during this trip. */
class AlertMemory {
    var contactSent = false
    var alarmFired = false
    var delayLevel = 0
    var arrivedAtMs: Long? = null
    var connLevel: ConnectionRisk = ConnectionRisk.OK
}

/** Pure decision logic for alerts, unit-tested on the PC. */
object AlertLogic {
    const val WAKE_DIST_M = 2_000.0
    const val AUTO_STOP_MS = 10 * 60_000L

    /** Distance past the station after which the train has surely left it. */
    const val LEFT_STATION_M = 400

    /** The last stop where the train halts before my destination (the "penultimate station"). */
    fun penultimateStop(train: TrainTimetable, destIndex: Int): Int? =
        (destIndex - 1 downTo 0).firstOrNull { train.points[it].stop || it == 0 }

    fun evaluate(
        trip: TripState, nowMs: Long, s: AppSettings, m: AlertMemory, connectionMarginSec: Long? = null,
        /** Index and km mark (metres) of the stop before mine; null to skip the contact message. */
        penultimate: Pair<Int, Int>? = null,
        destKmM: Int? = null,
    ): List<AlertEvent> {
        val out = ArrayList<AlertEvent>()
        val nowSec = nowMs / 1000

        // Tell my contact once, when the train is on its way from the stop before mine.
        if (s.trainAutoSend && s.hasContact && !m.contactSent && penultimate != null &&
            (trip.phase == Phase.RUNNING || trip.phase == Phase.AT_STATION)
        ) {
            val (idx, km) = penultimate
            val left = trip.alongM > km + LEFT_STATION_M
            val beforeDest = destKmM == null || trip.alongM < destKmM - 200
            if (left && beforeDest) {
                m.contactSent = true
                out += AlertEvent.TellContact(idx)
            }
        }

        // Wake-up alarm before my stop.
        if (s.alarmMinutes > 0 && !m.alarmFired && trip.phase != Phase.ARRIVED && trip.phase != Phase.OFF_ROUTE &&
            trip.phase != Phase.BEFORE_DEPARTURE
        ) {
            val left = trip.destEstEpoch - nowSec
            val byTime = left in 0..(s.alarmMinutes * 60L)
            val byDist = trip.offRouteM != null && trip.destDistM <= WAKE_DIST_M
            if (byTime || byDist) {
                m.alarmFired = true
                out += AlertEvent.WakeUp(((left + 59) / 60).toInt().coerceAtLeast(0), trip.destDistM)
            }
        }

        // Delay alerts, only from a measured (GPS) delay.
        val d = trip.delaySec
        if (s.delayAlertMin > 0 && d != null && (trip.phase == Phase.RUNNING || trip.phase == Phase.AT_STATION)) {
            val min = d / 60
            if (min >= s.delayAlertMin) {
                val level = min / 5 * 5
                if (level > m.delayLevel) {
                    m.delayLevel = level
                    out += AlertEvent.DelayUp(min, trip.destEstEpoch)
                }
            } else if (min < s.delayAlertMin - 5) {
                m.delayLevel = 0
            }
        }

        // Change of train: warn once when it gets tight, once more when it is probably lost.
        if (connectionMarginSec != null && trip.phase != Phase.ARRIVED && trip.phase != Phase.WAITING_GPS) {
            val risk = Connections.risk(connectionMarginSec)
            if (risk.ordinal > m.connLevel.ordinal) {
                m.connLevel = risk
                out += AlertEvent.ConnectionRisk(connectionMarginSec, risk)
            } else if (risk == ConnectionRisk.OK && connectionMarginSec > Connections.TIGHT_SEC + 5 * 60) {
                m.connLevel = ConnectionRisk.OK
            }
        }

        // Stop by itself 10 minutes after arriving.
        if (trip.phase == Phase.ARRIVED) {
            val since = m.arrivedAtMs ?: nowMs.also { m.arrivedAtMs = it }
            if (nowMs - since >= AUTO_STOP_MS) out += AlertEvent.AutoStop
        } else {
            m.arrivedAtMs = null
        }
        return out
    }

    /** GPS interval: fast near stops, slow on long stretches (and once arrived) when battery saver is on. */
    fun gpsIntervalMs(trip: TripState?, batterySaver: Boolean): Long {
        if (!batterySaver || trip == null) return 2_000
        val nearStop = (trip.nextStopDistM ?: 0.0) < 8_000 || trip.destDistM < 12_000
        return when {
            // Arrived: only waiting for the automatic stop. Off the line: far from the track, nothing to time.
            trip.phase == Phase.ARRIVED || trip.phase == Phase.OFF_ROUTE -> 15_000
            trip.phase != Phase.RUNNING -> 2_000
            nearStop -> 2_000
            else -> 15_000
        }
    }
}
