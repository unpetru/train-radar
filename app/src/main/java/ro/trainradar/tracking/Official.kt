package ro.trainradar.tracking

import ro.trainradar.data.LiveTrip
import ro.trainradar.data.TransitousParse
import ro.trainradar.model.TrainTimetable

/** Delay announced by the railway itself (real-time feed via Transitous), next to the one measured by GPS. */
data class OfficialDelay(
    /** Delay at the next stop that has data, seconds. */
    val nextDelaySec: Long?,
    /** Delay announced for my destination, seconds. */
    val destDelaySec: Long?,
    /** Announced arrival at my destination, epoch seconds. */
    val destEstEpoch: Long?,
    /** False when the feed only has the timetable (no live data for this train). */
    val realTime: Boolean,
    val fetchedAtMs: Long,
    val destCancelled: Boolean = false,
)

object Official {

    /** For each point of [train], the index of the same stop in [live], or -1. */
    fun mapStops(train: TrainTimetable, live: LiveTrip): IntArray {
        val out = IntArray(train.points.size) { -1 }
        val pts = train.points
        var from = 0
        for ((j, s) in live.stops.withIndex()) {
            // Same name first (signal posts like "Bucureşti Nord Post 5" sit right next to the station),
            // then the nearest stopping point within 500 m.
            // The CFR data sometimes lists a station twice in a row (passing point, then the stop): prefer the stop.
            val byName = (from until pts.size).firstOrNull { Connections.sameStation(pts[it].name, s.name) }?.let { first ->
                var k = first
                while (!pts[k].stop && k + 1 < pts.size && Connections.sameStation(pts[k + 1].name, s.name)) k++
                if (pts[k].stop) k else first
            }
            val i = byName ?: (from until pts.size)
                .filter { pts[it].stop && pts[it].hasCoords }
                .map { it to TransitousParse.haversine(pts[it].lat!! to pts[it].lon!!, s.lat to s.lon) }
                .filter { it.second < 500 }
                .minByOrNull { it.second }?.first
            if (i != null) {
                out[i] = j
                from = i + 1
            }
        }
        return out
    }

    fun compute(train: TrainTimetable, live: LiveTrip, nextStopIndex: Int?, destIndex: Int): OfficialDelay {
        val map = mapStops(train, live)
        val next = (nextStopIndex ?: 0).coerceIn(0, train.points.lastIndex)
        val nextDelay = (next..destIndex).asSequence()
            .mapNotNull { i -> map[i].takeIf { it >= 0 }?.let { live.stops[it].delaySec } }
            .firstOrNull()
        val dest = map.getOrNull(destIndex)?.takeIf { it >= 0 }?.let { live.stops[it] }
        return OfficialDelay(
            nextDelaySec = nextDelay,
            destDelaySec = dest?.delaySec,
            destEstEpoch = dest?.let { it.arr ?: it.dep },
            realTime = live.realTime,
            fetchedAtMs = live.fetchedAtMs,
            destCancelled = dest?.cancelled == true,
        )
    }
}
