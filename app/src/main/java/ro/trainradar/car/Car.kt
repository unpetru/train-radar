package ro.trainradar.car

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import ro.trainradar.data.TransitousParse
import kotlin.math.max
import kotlin.math.roundToLong

/** A place to drive to (from OpenStreetMap, via Photon). */
@Serializable
data class CarPlace(val name: String, val detail: String, val lat: Double, val lon: Double)

/** A road route from OSRM: points (lat, lon), length and driving time without traffic. */
data class CarRoute(val points: List<Pair<Double, Double>>, val distM: Double, val durSec: Long)

/** The last route, to scale the time left as I move (works offline too). */
data class RouteFix(
    val fromLat: Double, val fromLon: Double,
    val distM: Double, val durSec: Long,
    /** Road distance / straight distance when the route was computed. */
    val detour: Double,
)

/** Pure logic for the car trip, unit-tested on the PC. */
object CarLogic {
    const val ARRIVED_M = 150.0
    /** Without any route: assume roads are 30 % longer than the straight line, at 60 km/h. */
    const val DEFAULT_DETOUR = 1.3
    const val DEFAULT_SPEED_MPS = 60 / 3.6

    fun places(json: JsonElement): List<CarPlace> =
        json.jsonObject["features"]?.jsonArray.orEmpty().mapNotNull { f ->
            val o = f.jsonObject
            val c = o["geometry"]?.jsonObject?.get("coordinates")?.jsonArray ?: return@mapNotNull null
            val p = o["properties"]?.jsonObject ?: JsonObject(emptyMap())
            fun s(k: String) = p[k]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            val street = listOfNotNull(s("street"), s("housenumber")).joinToString(" ").ifBlank { null }
            val name = s("name") ?: street ?: s("city") ?: return@mapNotNull null
            val detail = listOfNotNull(
                street.takeIf { s("name") != null },
                s("city") ?: s("town") ?: s("village") ?: s("county"),
                s("country"),
            ).distinct().joinToString(", ")
            CarPlace(name, detail, c[1].jsonPrimitive.doubleOrNull ?: return@mapNotNull null,
                c[0].jsonPrimitive.doubleOrNull ?: return@mapNotNull null)
        }.distinctBy { "${it.name}|${it.detail}" }

    fun route(json: JsonElement): CarRoute? {
        val o = json.jsonObject
        if (o["code"]?.jsonPrimitive?.contentOrNull != "Ok") return null
        val r = o["routes"]?.jsonArray?.firstOrNull()?.jsonObject ?: return null
        val geom = r["geometry"]?.jsonPrimitive?.contentOrNull ?: return null
        return CarRoute(
            TransitousParse.decodePolyline(geom, 6),
            r["distance"]?.jsonPrimitive?.doubleOrNull ?: return null,
            (r["duration"]?.jsonPrimitive?.doubleOrNull ?: return null).roundToLong(),
        )
    }

    fun fixOf(fromLat: Double, fromLon: Double, dest: CarPlace, r: CarRoute): RouteFix {
        val straight = TransitousParse.haversine(fromLat to fromLon, dest.lat to dest.lon)
        val detour = if (straight > 500) (r.distM / straight).coerceIn(1.0, 3.0) else 1.0
        return RouteFix(fromLat, fromLon, r.distM, r.durSec, detour)
    }

    data class Estimate(val remainingM: Double, val etaEpoch: Long)

    /** Road distance and arrival time from where I am now, scaled from the last route. */
    fun estimate(lat: Double, lon: Double, dest: CarPlace, fix: RouteFix?, nowSec: Long): Estimate {
        val straight = TransitousParse.haversine(lat to lon, dest.lat to dest.lon)
        if (fix == null || fix.distM <= 0) {
            val road = straight * DEFAULT_DETOUR
            return Estimate(road, nowSec + (road / DEFAULT_SPEED_MPS).roundToLong())
        }
        val road = (straight * fix.detour).coerceAtMost(max(fix.distM, straight))
        val sec = fix.durSec * (road / fix.distM)
        return Estimate(road, nowSec + sec.roundToLong())
    }

    /** Send the arrival message now? Once, when the arrival is within [minutes]. */
    fun shouldNotify(etaEpoch: Long, nowSec: Long, minutes: Int, alreadySent: Boolean): Boolean =
        !alreadySent && etaEpoch - nowSec <= minutes * 60L

    fun arrived(lat: Double, lon: Double, dest: CarPlace): Boolean =
        TransitousParse.haversine(lat to lon, dest.lat to dest.lon) <= ARRIVED_M

    const val GPS_FAST_MS = 3_000L
    const val GPS_SLOW_MS = 10_000L

    /**
     * GPS every 3 s while it matters (no route yet, the last 5 km, or the message is due within 5 minutes),
     * otherwise every 10 s: on a long drive that saves a good part of the battery.
     */
    fun gpsIntervalMs(t: CarTrip, nowSec: Long, notifyMin: Int): Long {
        val eta = t.etaEpoch ?: return GPS_FAST_MS
        val left = t.remainingM ?: return GPS_FAST_MS
        if (t.fix == null || t.arrived || left < 5_000) return GPS_FAST_MS
        val untilMessage = eta - nowSec - notifyMin * 60L
        if (t.sent == null && untilMessage < 5 * 60) return GPS_FAST_MS
        return GPS_SLOW_MS
    }

    /** Ask for a new route: none yet (retry every 30 s), then every 5 minutes. */
    fun needsRoute(fix: RouteFix?, routedAtMs: Long, nowMs: Long): Boolean =
        nowMs - routedAtMs > if (fix == null) 30_000 else 5 * 60_000

}
