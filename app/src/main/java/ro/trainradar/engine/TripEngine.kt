package ro.trainradar.engine

import ro.trainradar.model.RoutePoint
import ro.trainradar.model.TrainTimetable
import ro.trainradar.model.serviceEpochSec
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

/** One GPS reading. */
data class Fix(
    val lat: Double,
    val lon: Double,
    val speedMps: Float?,
    val accuracyM: Float,
    val timeMs: Long,
)

enum class Phase { WAITING_GPS, BEFORE_DEPARTURE, RUNNING, AT_STATION, ARRIVED, OFF_ROUTE }

data class TripState(
    val phase: Phase,
    /** Distance travelled along the route, metres from origin (estimated from schedule when no GPS). */
    val alongM: Double,
    /** Distance from the GPS fix to the route line, metres (null without GPS). */
    val offRouteM: Double?,
    val speedKmh: Int?,
    /** Delay in seconds; positive = late. Null when it cannot be measured. */
    val delaySec: Int?,
    val nextStopIndex: Int?,
    val nextStopDistM: Double?,
    val nextStopSchedEpoch: Long?,
    val nextStopEstEpoch: Long?,
    val destIndex: Int,
    val destSchedEpoch: Long,
    val destEstEpoch: Long,
    val destDistM: Double,
    /** Interpolated train position on the route, for the map. */
    val routeLat: Double?,
    val routeLon: Double?,
    val lastFixMs: Long?,
    val accuracyM: Float?,
)

/**
 * Works out where on the route the train is, and how late, from GPS fixes and the timetable.
 * Pure Kotlin, so it can be unit-tested on the PC.
 */
class TripEngine(
    val train: TrainTimetable,
    val serviceDate: LocalDate,
    destIndex: Int = train.points.lastIndex,
) {
    val destIndex: Int = destIndex.coerceIn(1, train.points.lastIndex)
    private val pts: List<RoutePoint> = train.points
    private val lat0 = pts.mapNotNull { it.lat }.average().takeIf { !it.isNaN() } ?: 45.0
    private val mPerDegLon = 111_320.0 * cos(Math.toRadians(lat0))
    private val mPerDegLat = 110_540.0

    private var lastAlong: Double? = null
    private var lastFix: Fix? = null
    private var smoothDelay: Double? = null

    fun epoch(sec: Int): Long = serviceEpochSec(serviceDate, sec)

    // ---------- geometry ----------

    private data class Projection(val alongM: Double, val distM: Double, val seg: Int, val t: Double)

    private fun project(lat: Double, lon: Double): Projection? {
        val x = lon * mPerDegLon
        val y = lat * mPerDegLat
        var best: Projection? = null
        var bestScore = Double.MAX_VALUE
        val prevAlong = lastAlong
        for (i in 0 until pts.lastIndex) {
            val a = pts[i]
            val b = pts[i + 1]
            if (!a.hasCoords || !b.hasCoords) continue
            val ax = a.lon!! * mPerDegLon
            val ay = a.lat!! * mPerDegLat
            val bx = b.lon!! * mPerDegLon
            val by = b.lat!! * mPerDegLat
            val dx = bx - ax
            val dy = by - ay
            val len2 = dx * dx + dy * dy
            val t = if (len2 == 0.0) 0.0 else (((x - ax) * dx + (y - ay) * dy) / len2).coerceIn(0.0, 1.0)
            val dist = hypot(ax + t * dx - x, ay + t * dy - y)
            val along = a.kmM + t * (b.kmM - a.kmM)
            // Prefer candidates close to the previous position: routes can pass the same place twice.
            val jump = if (prevAlong == null) 0.0 else max(0.0, abs(along - prevAlong) - 15_000.0)
            val score = dist + jump * 0.5
            if (score < bestScore) {
                bestScore = score
                best = Projection(along, dist, i, t)
            }
        }
        return best
    }

    /** Point on the route at a given distance, for drawing the train on the map. */
    fun positionAt(alongM: Double): Pair<Double, Double>? {
        val i = segmentAt(alongM)
        val a = pts[i]
        val b = pts[(i + 1).coerceAtMost(pts.lastIndex)]
        if (!a.hasCoords || !b.hasCoords) return null
        val span = (b.kmM - a.kmM).toDouble()
        val t = if (span <= 0) 0.0 else ((alongM - a.kmM) / span).coerceIn(0.0, 1.0)
        return (a.lat!! + (b.lat!! - a.lat) * t) to (a.lon!! + (b.lon!! - a.lon) * t)
    }

    private fun segmentAt(alongM: Double): Int {
        for (i in 0 until pts.lastIndex) if (alongM < pts[i + 1].kmM) return i
        return (pts.lastIndex - 1).coerceAtLeast(0)
    }

    // ---------- schedule ----------

    /** Scheduled time (service seconds) at which the train should be at [alongM], ignoring dwell. */
    fun scheduledSecAt(alongM: Double): Double {
        if (alongM <= 0) return pts.first().dep.toDouble()
        if (alongM >= pts.last().kmM) return pts.last().arr.toDouble()
        val i = segmentAt(alongM)
        val a = pts[i]
        val b = pts[i + 1]
        val span = (b.kmM - a.kmM).toDouble()
        val t = if (span <= 0) 1.0 else (alongM - a.kmM) / span
        return a.dep + t * (b.arr - a.dep)
    }

    /** Where the train should be at [nowSec] if it ran exactly on time. */
    fun scheduledAlongAt(nowSec: Double): Double {
        if (nowSec <= pts.first().dep) return 0.0
        for (i in 0 until pts.lastIndex) {
            val a = pts[i]
            val b = pts[i + 1]
            if (nowSec <= a.dep) return a.kmM.toDouble()
            if (nowSec < b.arr) {
                val t = (nowSec - a.dep) / (b.arr - a.dep).coerceAtLeast(1)
                return a.kmM + t * (b.kmM - a.kmM)
            }
        }
        return pts.last().kmM.toDouble()
    }

    private fun nowServiceSec(nowMs: Long): Double = (nowMs / 1000.0) - epoch(0)

    // ---------- updates ----------

    /**
     * State from the clock only (no GPS yet, or lost in a tunnel): the train is assumed to keep
     * the last measured delay, and never to move backwards from where GPS last saw it.
     */
    fun stateFromClock(nowMs: Long): TripState {
        val now = nowServiceSec(nowMs)
        return build(
            phase = if (now < pts.first().dep) Phase.BEFORE_DEPARTURE else Phase.WAITING_GPS,
            along = clockAlong(now), offRoute = null, speed = null, delay = smoothDelay?.roundToInt(),
            nowMs = nowMs, fix = null,
        )
    }

    /** Best guess without a usable fix: the schedule shifted by the last delay, never behind the last GPS position. */
    private fun clockAlong(now: Double): Double {
        val late = max(0.0, smoothDelay ?: 0.0)
        return max(scheduledAlongAt(now - late), lastAlong ?: 0.0)
    }

    fun update(fix: Fix): TripState {
        val now = nowServiceSec(fix.timeMs)
        val speedMps = fix.speedMps?.toDouble() ?: lastFix?.let { prev ->
            val dt = (fix.timeMs - prev.timeMs) / 1000.0
            if (dt <= 0) null else hypot(
                (fix.lon - prev.lon) * mPerDegLon, (fix.lat - prev.lat) * mPerDegLat,
            ) / dt
        }
        lastFix = fix
        val speedKmh = speedMps?.let { (it * 3.6).roundToInt() }

        val proj = project(fix.lat, fix.lon)
            ?: return stateFromClock(fix.timeMs).copy(speedKmh = speedKmh)

        if (proj.distM > OFF_ROUTE_M) {
            return build(
                Phase.OFF_ROUTE, clockAlong(now), proj.distM, speedKmh, smoothDelay?.roundToInt(),
                fix.timeMs, fix,
            )
        }

        var along = proj.alongM
        lastAlong?.let { prev -> if (along < prev && prev - along < 1_500) along = prev } // GPS jitter
        lastAlong = along

        val slow = (speedMps ?: 0.0) < 2.5
        val stationIdx = pts.indices.firstOrNull { pts[it].stop && abs(pts[it].kmM - along) < STATION_RADIUS_M }
        val origin = pts.first()

        val rawDelay: Double
        val phase: Phase
        when {
            along >= pts[destIndex].kmM - STATION_RADIUS_M && slow -> {
                phase = Phase.ARRIVED
                rawDelay = now - pts[destIndex].arr
            }
            stationIdx != null && slow -> {
                val p = pts[stationIdx]
                phase = if (stationIdx == 0 && now < origin.dep) Phase.BEFORE_DEPARTURE else Phase.AT_STATION
                // Standing in a station: on time until the scheduled departure, late after it.
                rawDelay = now - now.coerceIn(p.arr.toDouble(), p.dep.toDouble())
            }
            else -> {
                phase = Phase.RUNNING
                rawDelay = now - scheduledSecAt(along)
            }
        }

        val prev = smoothDelay
        smoothDelay = if (prev == null || abs(rawDelay - prev) > 900) rawDelay else prev + (rawDelay - prev) * 0.25
        return build(phase, along, proj.distM, speedKmh, smoothDelay!!.roundToInt(), fix.timeMs, fix)
    }

    private fun build(
        phase: Phase,
        along: Double,
        offRoute: Double?,
        speed: Int?,
        delay: Int?,
        nowMs: Long,
        fix: Fix?,
    ): TripState {
        // Trains that are early wait in stations, so only lateness moves estimates.
        val late = max(0, delay ?: 0)
        val dest = pts[destIndex]
        val nextIdx = (1..destIndex).firstOrNull { pts[it].stop && pts[it].kmM > along + STATION_RADIUS_M }
        val pos = positionAt(along)
        return TripState(
            phase = phase,
            alongM = along,
            offRouteM = offRoute,
            speedKmh = speed,
            delaySec = delay,
            nextStopIndex = nextIdx,
            nextStopDistM = nextIdx?.let { pts[it].kmM - along },
            nextStopSchedEpoch = nextIdx?.let { epoch(pts[it].arr) },
            nextStopEstEpoch = nextIdx?.let { epoch(pts[it].arr) + late },
            destIndex = destIndex,
            destSchedEpoch = epoch(dest.arr),
            destEstEpoch = epoch(dest.arr) + late,
            destDistM = (dest.kmM - along).coerceAtLeast(0.0),
            routeLat = pos?.first,
            routeLon = pos?.second,
            lastFixMs = fix?.timeMs,
            accuracyM = fix?.accuracyM,
        )
    }

    companion object {
        const val OFF_ROUTE_M = 3_000.0
        const val STATION_RADIUS_M = 400.0

        /**
         * Which day did this run leave its origin? Picks today or yesterday (overnight trains),
         * whichever has the train on the road now, honouring the running calendar.
         */
        fun pickServiceDate(train: TrainTimetable, nowMs: Long, today: LocalDate): LocalDate {
            val candidates = listOf(today, today.minusDays(1), today.plusDays(1))
            val nowSec = nowMs / 1000
            fun window(d: LocalDate): LongRange {
                val start = serviceEpochSec(d, train.origin.dep) - 3 * 3600
                val end = serviceEpochSec(d, train.terminus.arr) + 4 * 3600
                return start..end
            }
            candidates.firstOrNull { train.runsOn(it) && nowSec in window(it) }?.let { return it }
            candidates.firstOrNull { nowSec in window(it) }?.let { return it }
            return today
        }
    }
}
