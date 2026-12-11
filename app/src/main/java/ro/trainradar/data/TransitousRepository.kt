package ro.trainradar.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import ro.trainradar.BuildConfig
import ro.trainradar.model.TrainTimetable
import ro.trainradar.model.serviceEpochSec
import java.io.File
import java.io.IOException
import java.time.LocalDate

/**
 * Transitous (https://transitous.org), the community-run, free European journey planner (MOTIS 2 API).
 * Used for international trains and for the railway's own real-time delays.
 *
 * Its usage policy asks every app to say who it is and how to reach its author, so no request is
 * sent until a contact is configured (gradle property `transitous.contact`, see README).
 */
class TransitousRepository(context: Context) {
    private val dir = File(context.filesDir, "transitous").apply { mkdirs() }
    private val json = Json { ignoreUnknownKeys = true }

    companion object {
        const val BASE = "https://api.transitous.org"
        const val SOURCES_URL = "https://transitous.org/sources/"
        val contact: String = BuildConfig.TRANSITOUS_CONTACT.trim()
        val enabled: Boolean = contact.startsWith("https://") || contact.contains('@')
        private val userAgent = "TrainRadar/${BuildConfig.VERSION_NAME} (Android; +$contact)"

        private val TRAIN_MODES = listOf(
            "HIGHSPEED_RAIL", "LONG_DISTANCE", "NIGHT_RAIL", "REGIONAL_FAST_RAIL", "REGIONAL_RAIL", "RAIL", "SUBURBAN",
        ).joinToString(",")
    }

    private suspend fun get(url: HttpUrl): JsonElement = withContext(Dispatchers.IO) {
        if (!enabled) throw IOException(ro.trainradar.L.s(ro.trainradar.R.string.transitous_disabled))
        val req = Request.Builder().url(url).header("User-Agent", userAgent).build()
        Http.client.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw IOException("Transitous HTTP ${r.code}")
            json.parseToJsonElement(r.body!!.string())
        }
    }

    private fun api(path: String) = "$BASE$path".toHttpUrl().newBuilder()

    suspend fun stations(text: String): List<IntlStation> = TransitousParse.stations(
        get(api("/api/v1/geocode").addQueryParameter("text", text).addQueryParameter("type", "STOP")
            .addQueryParameter("language", "ro").build())
    )

    suspend fun departures(stationId: String, fromEpochSec: Long): List<IntlDeparture> = TransitousParse.departures(
        get(api("/api/v6/stoptimes")
            .addQueryParameter("stopId", stationId)
            .addQueryParameter("time", TransitousParse.isoUtc(fromEpochSec))
            .addQueryParameter("n", "40")
            .addQueryParameter("mode", TRAIN_MODES)
            .addQueryParameter("language", "ro")
            .build())
    )

    private suspend fun tripJson(tripId: String): JsonElement =
        get(api("/api/v6/trip").addQueryParameter("tripId", tripId).addQueryParameter("language", "ro").build())

    /** Loads a trip as a timetable and keeps it, so it can be followed offline and restored later. */
    suspend fun loadTrain(tripId: String): TrainTimetable {
        val t = TransitousParse.train(tripJson(tripId), tripId)
        withContext(Dispatchers.IO) { file(tripId).writeText(json.encodeToString(TrainTimetable.serializer(), t)) }
        return t
    }

    fun cachedTrain(tripId: String): TrainTimetable? =
        runCatching { json.decodeFromString(TrainTimetable.serializer(), file(tripId).readText()) }.getOrNull()

    private fun file(tripId: String) = File(dir, "trip-${tripId.hashCode().toUInt()}.json")

    suspend fun live(tripId: String): LiveTrip = TransitousParse.live(tripJson(tripId), tripId, System.currentTimeMillis())

    /** Finds a Romanian train (from the official timetable) in Transitous by its number, at its origin. */
    suspend fun findTrip(train: TrainTimetable, serviceDate: LocalDate): String? {
        train.tripId?.let { return it }
        // Try the origin first, then a couple of later stops (the feed may name the first stop differently).
        val candidates = train.points.withIndex().filter { it.value.hasCoords && it.value.stop }.take(3)
        for ((_, p) in candidates) {
            val dep = serviceEpochSec(serviceDate, p.dep)
            val res = get(api("/api/v6/stoptimes")
                .addQueryParameter("center", "%.5f,%.5f".format(java.util.Locale.US, p.lat, p.lon))
                .addQueryParameter("radius", "1000")
                .addQueryParameter("time", TransitousParse.isoUtc(dep - 180))
                .addQueryParameter("window", "600")
                .addQueryParameter("n", "40")
                .addQueryParameter("mode", TRAIN_MODES)
                .addQueryParameter("realtimeMode", "REALTIME_ANNOTATION_ONLY")
                .build())
            TransitousParse.tripIdForNumber(res, train.number)?.let { return it }
        }
        return null
    }
}
