package ro.trainradar.engine

import ro.trainradar.model.RoutePoint
import kotlin.math.cos
import kotlin.math.hypot

enum class Side { LEFT, RIGHT }

/** A place placed relative to the route: how far along, how far off the track, on which side. */
data class OnRoute(val alongM: Double, val offsetM: Double, val side: Side)

/** Pure geometry on the station-to-station route line. */
object RouteGeo {

    fun locate(points: List<RoutePoint>, lat: Double, lon: Double): OnRoute? {
        val known = points.filter { it.hasCoords }
        if (known.size < 2) return null
        val lat0 = known.map { it.lat!! }.average()
        val mx = 111_320.0 * cos(Math.toRadians(lat0))
        val my = 110_540.0
        val px = lon * mx
        val py = lat * my
        var best: OnRoute? = null
        var bestDist = Double.MAX_VALUE
        for (i in 0 until known.lastIndex) {
            val a = known[i]
            val b = known[i + 1]
            val ax = a.lon!! * mx; val ay = a.lat!! * my
            val dx = b.lon!! * mx - ax; val dy = b.lat!! * my - ay
            val len2 = dx * dx + dy * dy
            if (len2 == 0.0) continue
            val t = (((px - ax) * dx + (py - ay) * dy) / len2).coerceIn(0.0, 1.0)
            val dist = hypot(ax + t * dx - px, ay + t * dy - py)
            if (dist < bestDist) {
                bestDist = dist
                // x = east, y = north; positive cross product = to the left of the direction of travel.
                val cross = dx * (py - ay) - dy * (px - ax)
                best = OnRoute(
                    alongM = a.kmM + t * (b.kmM - a.kmM),
                    offsetM = dist,
                    side = if (cross > 0) Side.LEFT else Side.RIGHT,
                )
            }
        }
        return best
    }
}
