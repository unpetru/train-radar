package ro.trainradar.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import ro.trainradar.model.RO_ZONE
import ro.trainradar.model.RoutePoint
import ro.trainradar.model.TrainTimetable
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** A station found by name (Transitous geocoder). */
data class IntlStation(val id: String, val name: String, val country: String?, val lat: Double, val lon: Double)

/** One train leaving a station. Times are epoch seconds. */
data class IntlDeparture(
    val tripId: String,
    val title: String,
    val towards: String,
    val operatorName: String?,
    val schedDep: Long,
    val dep: Long,
    val realTime: Boolean,
    val cancelled: Boolean,
) {
    val delaySec: Long get() = dep - schedDep
}

/** Live (real-time) times of one stop of a trip. Epoch seconds. */
@Serializable
data class LiveStop(
    val name: String,
    val lat: Double,
    val lon: Double,
    val schedArr: Long?,
    val schedDep: Long?,
    val arr: Long?,
    val dep: Long?,
    val cancelled: Boolean = false,
) {
    /** Delay announced for this stop (arrival preferred), null when unknown. */
    val delaySec: Long?
        get() {
            val a = if (arr != null && schedArr != null) arr - schedArr else null
            val d = if (dep != null && schedDep != null) dep - schedDep else null
            return a ?: d
        }
}

@Serializable
data class LiveTrip(val tripId: String, val realTime: Boolean, val stops: List<LiveStop>, val fetchedAtMs: Long)

/**
 * Turns Transitous (MOTIS 2 API) JSON into the app's own model.
 * Pure functions, no Android: unit-tested in TransitousParseTest.
 */
object TransitousParse {

    private fun JsonElement?.str(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun JsonElement?.dbl(): Double? = (this as? JsonPrimitive)?.doubleOrNull
    private fun JsonElement?.bool(): Boolean = (this as? JsonPrimitive)?.booleanOrNull == true

    fun time(s: String?): Long? = s?.let {
        runCatching { Instant.parse(it).epochSecond }.getOrNull()
            ?: runCatching { OffsetDateTime.parse(it).toEpochSecond() }.getOrNull()
    }

    fun isoUtc(epochSec: Long): String = DateTimeFormatter.ISO_INSTANT.format(Instant.ofEpochSecond(epochSec))

    // ---------- geocode ----------

    fun stations(json: JsonElement): List<IntlStation> = json.jsonArray.mapNotNull { e ->
        val o = e.jsonObject
        if (o["type"].str() != "STOP") return@mapNotNull null
        IntlStation(
            id = o["id"].str() ?: return@mapNotNull null,
            name = o["name"].str() ?: return@mapNotNull null,
            country = o["country"].str(),
            lat = o["lat"].dbl() ?: return@mapNotNull null,
            lon = o["lon"].dbl() ?: return@mapNotNull null,
        )
    }

    // ---------- departures ----------

    /** Train number without leading zeros ("EN" + "000462" → "462"), or null. */
    fun numberOf(o: JsonObject): String? =
        listOf("tripShortName", "displayName", "routeShortName").firstNotNullOfOrNull { k ->
            o[k].str()?.let { Regex("\\d+").findAll(it).lastOrNull()?.value?.trimStart('0')?.ifEmpty { null } }
        }

    /** "EuroNight 462", also when the feed gives the category and the number separately. */
    private fun titleOf(o: JsonObject): String {
        val display = o["displayName"].str() ?: o["routeShortName"].str() ?: ""
        val number = numberOf(o)
        return when {
            display.isBlank() -> number ?: "Tren"
            number != null && !display.contains(Regex("\\d")) -> "$display $number"
            else -> display
        }
    }

    /**
     * Departures, one per train: the same train often comes from several feeds (e.g. the Austrian and the
     * Hungarian one); the one with real-time data wins, then the one with the longer name.
     */
    fun departures(json: JsonElement): List<IntlDeparture> {
        val all = (json.jsonObject["stopTimes"] as? JsonArray).orEmpty().mapNotNull { e ->
            val o = e.jsonObject
            val place = o["place"]?.jsonObject ?: return@mapNotNull null
            val sched = time(place["scheduledDeparture"].str()) ?: return@mapNotNull null
            val dep = IntlDeparture(
                tripId = o["tripId"].str() ?: return@mapNotNull null,
                title = titleOf(o),
                towards = o["headsign"].str() ?: o["tripTo"]?.jsonObject?.get("name").str() ?: "",
                operatorName = o["agencyName"].str(),
                schedDep = sched,
                dep = time(place["departure"].str()) ?: sched,
                realTime = o["realTime"].bool(),
                cancelled = o["cancelled"].bool() || o["tripCancelled"].bool(),
            )
            Triple(sched, numberOf(o) ?: dep.tripId, dep)
        }
        return all.groupBy { it.first to it.second }.values
            .map { same -> same.map { it.third }.maxWith(compareBy({ it.realTime }, { it.title.length })) }
            .sortedBy { it.schedDep }
    }

    /** Finds a train by its number among stop times ("IR 1836", "1836", "IC 1836 Brașov"…). */
    fun tripIdForNumber(json: JsonElement, number: String): String? {
        val matches = (json.jsonObject["stopTimes"] as? JsonArray).orEmpty().map { it.jsonObject }.filter { o ->
            listOf("tripShortName", "displayName", "routeShortName").any { k ->
                o[k].str()?.let { name -> Regex("\\d+").findAll(name).any { it.value.trimStart('0') == number.trimStart('0') } } == true
            }
        }
        // Prefer the feed with real-time data.
        return (matches.firstOrNull { it["realTime"].bool() } ?: matches.firstOrNull())?.get("tripId").str()
    }

    // ---------- one trip ----------

    private fun legsOf(json: JsonElement): List<JsonObject> =
        (json.jsonObject["legs"] as? JsonArray).orEmpty().map { it.jsonObject }.filter { it["mode"].str() != "WALK" }

    /** All stops of the trip, in order, without the duplicates at the joints between legs. */
    private fun placesOf(legs: List<JsonObject>): List<JsonObject> {
        val out = ArrayList<JsonObject>()
        for (leg in legs) {
            val seq = buildList {
                leg["from"]?.jsonObject?.let(::add)
                (leg["intermediateStops"] as? JsonArray)?.forEach { add(it.jsonObject) }
                leg["to"]?.jsonObject?.let(::add)
            }
            for (p in seq) {
                val last = out.lastOrNull()
                if (last != null && last["name"].str() == p["name"].str()) {
                    // Same stop where two legs join: keep arrival of the first, departure of the second.
                    out[out.lastIndex] = JsonObject(last + p.filterKeys { it.contains("eparture", ignoreCase = true) })
                } else out += p
            }
        }
        return out
    }

    fun live(json: JsonElement, tripId: String, nowMs: Long): LiveTrip {
        val legs = legsOf(json)
        val stops = placesOf(legs).mapNotNull { p ->
            LiveStop(
                name = p["name"].str() ?: return@mapNotNull null,
                lat = p["lat"].dbl() ?: return@mapNotNull null,
                lon = p["lon"].dbl() ?: return@mapNotNull null,
                schedArr = time(p["scheduledArrival"].str()),
                schedDep = time(p["scheduledDeparture"].str()),
                arr = time(p["arrival"].str()),
                dep = time(p["departure"].str()),
                cancelled = p["cancelled"].bool(),
            )
        }
        return LiveTrip(tripId, legs.any { it["realTime"].bool() }, stops, nowMs)
    }

    /**
     * Builds a timetable the trip engine can follow. Times are the *scheduled* ones (the engine works
     * out the delay); distances come from the track geometry when Transitous sends it.
     */
    fun train(json: JsonElement, tripId: String): TrainTimetable {
        val legs = legsOf(json)
        require(legs.isNotEmpty()) { "Cursa nu are traseu." }
        val leg = legs.first()
        val places = placesOf(legs)
        require(places.size >= 2) { "Cursa are prea puține stații." }

        val firstDep = time(places.first()["scheduledDeparture"].str()) ?: time(places.first()["departure"].str())
            ?: error("Cursa nu are oră de plecare.")
        val serviceDate = Instant.ofEpochSecond(firstDep).atZone(RO_ZONE).toLocalDate()

        val coords = places.map { (it["lat"].dbl() ?: 0.0) to (it["lon"].dbl() ?: 0.0) }
        val km = alongTrack(coords, legs)

        val points = places.mapIndexed { i, p ->
            val sa = time(p["scheduledArrival"].str()) ?: time(p["arrival"].str())
            val sd = time(p["scheduledDeparture"].str()) ?: time(p["departure"].str())
            val arr = sa ?: sd!!
            val dep = sd ?: sa!!
            RoutePoint(
                code = (p["stopId"].str() ?: p["name"].str() ?: "$i").hashCode(),
                name = p["name"].str() ?: "?",
                kmM = km[i],
                arr = secOfServiceDay(serviceDate, arr),
                dep = secOfServiceDay(serviceDate, dep),
                stop = true,
                lat = p["lat"].dbl(),
                lon = p["lon"].dbl(),
            )
        }

        val display = leg["displayName"].str() ?: leg["routeShortName"].str() ?: ""
        val number = numberOf(leg) ?: display.ifBlank { "?" }
        val category = display.replace(Regex("\\b0*$number\\b"), "").trim()
            .ifBlank { leg["category"]?.jsonObject?.get("name").str() ?: "Tren" }
        val ymd = serviceDate.format(DateTimeFormatter.BASIC_ISO_DATE)
        return TrainTimetable(
            number = number,
            category = category,
            operatorName = leg["agencyName"].str() ?: "Transitous",
            validFrom = ymd,
            validTo = ymd,
            points = points,
            calendars = emptyList(),
            tripId = tripId,
        )
    }

    /** Seconds from service-day midnight (Romanian time), consistent with [ro.trainradar.model.serviceTime]. */
    fun secOfServiceDay(serviceDate: LocalDate, epochSec: Long): Int {
        val z = Instant.ofEpochSecond(epochSec).atZone(RO_ZONE)
        val days = ChronoUnit.DAYS.between(serviceDate, z.toLocalDate())
        return (days * 86400 + z.toLocalTime().toSecondOfDay()).toInt()
    }

    /** Cumulative metres of each stop along the trip's geometry (straight lines × 1.1 when there is none). */
    private fun alongTrack(stops: List<Pair<Double, Double>>, legs: List<JsonObject>): List<Int> {
        val line = legs.flatMap { leg ->
            val g = leg["legGeometry"] as? JsonObject ?: return@flatMap emptyList()
            val pts = g["points"].str() ?: return@flatMap emptyList()
            decodePolyline(pts, (g["precision"] as? JsonPrimitive)?.intOrNull ?: 6)
        }
        if (line.size < 2) {
            var acc = 0.0
            return stops.mapIndexed { i, p -> if (i > 0) acc += haversine(stops[i - 1], p) * 1.1; acc.toInt() }
        }
        val cum = DoubleArray(line.size)
        for (i in 1 until line.size) cum[i] = cum[i - 1] + haversine(line[i - 1], line[i])
        var from = 0
        return stops.map { s ->
            // Nearest vertex at or after the previous stop's one (trains don't go backwards).
            var best = from
            var bestD = Double.MAX_VALUE
            for (i in from until line.size) {
                val d = haversine(line[i], s)
                if (d < bestD) { bestD = d; best = i }
            }
            from = best
            cum[best].toInt()
        }.let { m -> m.mapIndexed { i, v -> if (i > 0) maxOf(v, m[i - 1] + 1) else v } }
    }

    fun decodePolyline(s: String, precision: Int): List<Pair<Double, Double>> {
        val factor = Math.pow(10.0, precision.toDouble())
        val out = ArrayList<Pair<Double, Double>>()
        var i = 0
        var lat = 0L
        var lon = 0L
        fun next(): Long {
            var result = 0L
            var shift = 0
            while (true) {
                val b = s[i++].code - 63
                result = result or ((b and 0x1f).toLong() shl shift)
                shift += 5
                if (b < 0x20) break
            }
            return if (result and 1L != 0L) (result shr 1).inv() else result shr 1
        }
        while (i < s.length) {
            lat += next()
            lon += next()
            out += lat / factor to lon / factor
        }
        return out
    }

    fun haversine(a: Pair<Double, Double>, b: Pair<Double, Double>): Double {
        val r = 6_371_000.0
        val dLat = Math.toRadians(b.first - a.first)
        val dLon = Math.toRadians(b.second - a.second)
        val h = sin(dLat / 2) * sin(dLat / 2) +
            cos(Math.toRadians(a.first)) * cos(Math.toRadians(b.first)) * sin(dLon / 2) * sin(dLon / 2)
        return 2 * r * atan2(sqrt(h), sqrt(1 - h))
    }
}
