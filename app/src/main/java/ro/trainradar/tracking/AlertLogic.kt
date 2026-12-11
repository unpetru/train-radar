package ro.trainradar.tracking

import ro.trainradar.engine.Phase
import ro.trainradar.engine.TripState

sealed interface AlertEvent {
    /** Time to get ready: my stop is close. */
    data class WakeUp(val minutesLeft: Int, val distM: Double) : AlertEvent

    /** Delay grew past a new 5-minute step. */
    data class DelayUp(val delayMin: Int, val destEstEpoch: Long) : AlertEvent

    /** Arrived a while ago: stop following to save battery. */
    data object AutoStop : AlertEvent

    /** The change of train got tight, or will probably be missed. */
    data class ConnectionRisk(val marginSec: Long, val risk: ro.trainradar.tracking.ConnectionRisk) : AlertEvent
}

/** What has already been announced during this trip. */
class AlertMemory {
    var alarmFired = false
    var delayLevel = 0
    var arrivedAtMs: Long? = null
    var connLevel: ConnectionRisk = ConnectionRisk.OK
}

/** Pure decision logic for alerts, unit-tested on the PC. */
object AlertLogic {
    const val WAKE_DIST_M = 2_000.0
    const val AUTO_STOP_MS = 10 * 60_000L

    fun evaluate(
        trip: TripState, nowMs: Long, s: AppSettings, m: AlertMemory, connectionMarginSec: Long? = null,
    ): List<AlertEvent> {
        val out = ArrayList<AlertEvent>()
        val nowSec = nowMs / 1000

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

    /** GPS interval: fast near stops, slow on long stretches when battery saver is on. */
    fun gpsIntervalMs(trip: TripState?, batterySaver: Boolean): Long {
        if (!batterySaver || trip == null) return 2_000
        val nearStop = (trip.nextStopDistM ?: 0.0) < 8_000 || trip.destDistM < 12_000
        return when {
            trip.phase != Phase.RUNNING -> 2_000
            nearStop -> 2_000
            else -> 15_000
        }
    }
}
