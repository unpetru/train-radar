package ro.trainradar.data

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import ro.trainradar.model.RoutePoint

/**
 * Station coordinates keyed by CFR station code. Built offline by tools/build_stations.py
 * from OpenStreetMap (uic_ref = "53" + code, or a unique name match).
 */
class StationDb(private val coords: Map<Int, Pair<Double, Double>>) {

    @Serializable
    private data class Row(val c: Int, val n: String, val la: Double, val lo: Double)

    /** Adds coordinates to route points; stations missing from OSM are placed by km between neighbours. */
    fun locate(points: List<RoutePoint>): List<RoutePoint> {
        val located = points.map { p ->
            coords[p.code]?.let { (la, lo) -> p.copy(lat = la, lon = lo) } ?: p
        }
        val known = located.indices.filter { located[it].hasCoords }
        if (known.isEmpty()) return located
        return located.mapIndexed { i, p ->
            if (p.hasCoords) return@mapIndexed p
            val before = known.lastOrNull { it < i }
            val after = known.firstOrNull { it > i }
            when {
                before != null && after != null -> {
                    val a = located[before]
                    val b = located[after]
                    val span = (b.kmM - a.kmM).toDouble()
                    val t = if (span <= 0) 0.5 else (p.kmM - a.kmM) / span
                    p.copy(lat = a.lat!! + (b.lat!! - a.lat) * t, lon = a.lon!! + (b.lon!! - a.lon) * t)
                }
                before != null -> p.copy(lat = located[before].lat, lon = located[before].lon)
                else -> p.copy(lat = located[after!!].lat, lon = located[after].lon)
            }
        }
    }

    companion object {
        @Volatile private var instance: StationDb? = null
        private val json = Json { ignoreUnknownKeys = true }

        fun get(context: Context): StationDb = instance ?: synchronized(this) {
            instance ?: run {
                val text = context.assets.open("stations.json").bufferedReader().use { it.readText() }
                val rows = json.decodeFromString<List<Row>>(text)
                StationDb(rows.associate { it.c to (it.la to it.lo) }).also { instance = it }
            }
        }
    }
}
