package ro.trainradar.car

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import ro.trainradar.BuildConfig
import ro.trainradar.data.Http
import java.io.IOException
import java.util.Locale

/**
 * Free OpenStreetMap services for the car trip:
 * Photon (komoot) to find an address, OSRM (demo server) for the road route and driving time.
 * Neither knows about live traffic; the time left is corrected as I drive.
 */
object CarRepository {
    private val json = Json { ignoreUnknownKeys = true }
    private val userAgent = "TrainRadar/${BuildConfig.VERSION_NAME} (Android; +${BuildConfig.TRANSITOUS_CONTACT})"

    private suspend fun get(url: HttpUrl): JsonElement = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(url).header("User-Agent", userAgent).build()
        Http.client.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            json.parseToJsonElement(r.body!!.string())
        }
    }

    /** Addresses and places matching [text], nearest to [near] first when known. */
    suspend fun search(text: String, near: Pair<Double, Double>?): List<CarPlace> {
        val b = "https://photon.komoot.io/api/".toHttpUrl().newBuilder()
            .addQueryParameter("q", text)
            .addQueryParameter("limit", "8")
            // Photon offers local names ("default") or en/de/fr.
            .addQueryParameter("lang", if (Locale.getDefault().language == "en") "en" else "default")
        near?.let { b.addQueryParameter("lat", "%.4f".format(Locale.US, it.first)).addQueryParameter("lon", "%.4f".format(Locale.US, it.second)) }
        return CarLogic.places(get(b.build()))
    }

    suspend fun route(fromLat: Double, fromLon: Double, toLat: Double, toLon: Double): CarRoute? {
        val coords = "%.6f,%.6f;%.6f,%.6f".format(Locale.US, fromLon, fromLat, toLon, toLat)
        val url = "https://router.project-osrm.org/route/v1/driving/$coords".toHttpUrl().newBuilder()
            .addQueryParameter("overview", "simplified")
            .addQueryParameter("geometries", "polyline6")
            .build()
        return CarLogic.route(get(url))
    }
}
