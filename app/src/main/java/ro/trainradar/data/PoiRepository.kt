package ro.trainradar.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.FormBody
import okhttp3.Request
import ro.trainradar.engine.RouteGeo
import ro.trainradar.engine.Side
import ro.trainradar.model.TrainTimetable
import java.io.File
import java.io.IOException

/** A notable place visible from the train. */
@Serializable
data class Poi(
    val name: String,
    val kind: String,
    val lat: Double,
    val lon: Double,
    val alongM: Double,
    val offsetM: Double,
    val left: Boolean,
    val ele: Int? = null,
)

/**
 * Castles, fortresses, ruins, monasteries, peaks, lakes and viewpoints near the route,
 * from OpenStreetMap (Overpass API). Downloaded once per route and kept for offline use.
 */
class PoiRepository(private val context: Context) {
    private val dir = File(context.filesDir, "pois").apply { mkdirs() }
    private val json = Json { ignoreUnknownKeys = true }

    fun cached(train: TrainTimetable): List<Poi>? =
        runCatching { json.decodeFromString<List<Poi>>(file(train).readText()) }.getOrNull()

    private fun file(t: TrainTimetable) = File(dir, "${t.number}-${t.validFrom}.json")

    suspend fun load(train: TrainTimetable): List<Poi> = cached(train) ?: withContext(Dispatchers.IO) {
        val pts = train.points.filter { it.hasCoords }
        // Sample the route every ~3 km for Overpass' "around" polyline filter.
        val sample = ArrayList<Pair<Double, Double>>()
        var lastKm = -10_000
        for (p in pts) if (p.kmM - lastKm >= 3_000 || p === pts.last()) {
            sample += p.lat!! to p.lon!!
            lastKm = p.kmM
        }
        val line = sample.joinToString(",") { "%.5f,%.5f".format(java.util.Locale.US, it.first, it.second) }
        // A global bbox makes Overpass ~2x faster than "around" alone (tested: ~80 s for 620 km).
        val bb = "%.3f,%.3f,%.3f,%.3f".format(
            java.util.Locale.US,
            sample.minOf { it.first } - 0.1, sample.minOf { it.second } - 0.1,
            sample.maxOf { it.first } + 0.1, sample.maxOf { it.second } + 0.1,
        )
        val q = """
            [out:json][timeout:150][bbox:$bb];
            (
              nwr["historic"~"^(castle|fort|fortress|citadel|ruins|monastery|archaeological_site)$"]["name"]["wikidata"](around:3000,$line);
              nwr["building"~"^(cathedral|monastery)$"]["name"]["wikidata"](around:2500,$line);
              node["natural"="peak"]["name"]["ele"](around:8000,$line);
              nwr["natural"="water"]["water"~"^(lake|reservoir)$"]["name"]["wikidata"](around:3000,$line);
              node["tourism"="viewpoint"]["name"](around:2000,$line);
            );
            out center tags;
        """.trimIndent()
        val req = Request.Builder()
            .url("https://overpass-api.de/api/interpreter")
            .post(FormBody.Builder().add("data", q).build())
            .build()
        val slowClient = Http.client.newBuilder().readTimeout(200, java.util.concurrent.TimeUnit.SECONDS).build()
        val body = slowClient.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw IOException("Overpass HTTP ${r.code}")
            r.body!!.string()
        }
        val els = json.parseToJsonElement(body).jsonObject["elements"]!!.jsonArray
        val pois = els.mapNotNull { e ->
            val o = e.jsonObject
            val tags = o["tags"]?.jsonObject ?: return@mapNotNull null
            val (lat, lon) = coords(o) ?: return@mapNotNull null
            val name = tags.str("name:ro") ?: tags.str("name") ?: return@mapNotNull null
            val kind = kindOf(tags) ?: return@mapNotNull null
            val ele = tags.str("ele")?.substringBefore('.')?.filter { it.isDigit() }?.toIntOrNull()
            // Peaks: only the high ones are worth looking for.
            if (kind == "vârf" && (ele ?: 0) < 1200) return@mapNotNull null
            val on = RouteGeo.locate(train.points, lat, lon) ?: return@mapNotNull null
            Poi(name, kind, lat, lon, on.alongM, on.offsetM, on.side == Side.LEFT, ele)
        }
            .distinctBy { it.name to (it.alongM / 2_000).toInt() }
            .sortedBy { it.alongM }
        file(train).writeText(json.encodeToString(kotlinx.serialization.builtins.ListSerializer(Poi.serializer()), pois))
        pois
    }

    private fun coords(o: JsonObject): Pair<Double, Double>? {
        o["lat"]?.let { return it.jsonPrimitive.double to o["lon"]!!.jsonPrimitive.double }
        val c = o["center"]?.jsonObject ?: return null
        return c["lat"]!!.jsonPrimitive.double to c["lon"]!!.jsonPrimitive.double
    }

    private fun JsonObject.str(k: String): String? = this[k]?.jsonPrimitive?.content

    private fun kindOf(t: JsonObject): String? {
        val historic = t.str("historic")
        // City palaces and manor houses are tagged castle in OSM but are not visible from a train.
        if (t.str("castle_type") in setOf("palace", "manor", "stately", "palatial")) return null
        val n = (t.str("name") ?: "").lowercase()
        if (historic == "castle" && listOf("palatul", "casa ", "conacul", "grand hotel", "vila").any { n.startsWith(it) }) return null
        return when {
            historic == "castle" -> "castel"
            historic in setOf("fort", "fortress", "citadel") -> "cetate"
            historic == "ruins" -> "ruine"
            historic == "monastery" || t.str("building") == "monastery" -> "mănăstire"
            t.str("building") == "cathedral" -> "catedrală"
            historic == "archaeological_site" -> "sit arheologic"
            t.str("natural") == "peak" -> "vârf"
            t.str("natural") == "water" -> if (t.str("water") == "reservoir") "lac de acumulare" else "lac"
            t.str("tourism") == "viewpoint" -> "punct de belvedere"
            t.str("tourism") == "attraction" -> "atracție"
            else -> null
        }
    }
}
