package ro.trainradar.data

import android.content.Context
import ro.trainradar.L
import ro.trainradar.R
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.math.abs

@Serializable
data class Weather(
    val tempC: Double,
    val feelsC: Double?,
    val code: Int,
    val windKmh: Double?,
    val isDay: Boolean,
    val fetchedAtMs: Long,
    /** Hourly forecast (epoch seconds), used for "at arrival". */
    val hourlyTime: List<Long> = emptyList(),
    val hourlyTemp: List<Double> = emptyList(),
    val hourlyCode: List<Int> = emptyList(),
) {
    fun at(epochSec: Long): Pair<Double, Int>? {
        if (hourlyTime.isEmpty()) return null
        val i = hourlyTime.indices.minBy { abs(hourlyTime[it] - epochSec) }
        if (abs(hourlyTime[i] - epochSec) > 2 * 3600) return null
        return hourlyTemp[i] to hourlyCode[i]
    }
}

/** Open-Meteo (free, no key). Last answer is kept so it still shows without signal. */
class WeatherRepository(context: Context) {
    private val prefs = context.getSharedPreferences("weather", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    @Serializable
    private data class Resp(val current: Current, val hourly: Hourly? = null)

    @Serializable
    private data class Current(
        val temperature_2m: Double,
        val apparent_temperature: Double? = null,
        val weather_code: Int = 0,
        val wind_speed_10m: Double? = null,
        val is_day: Int = 1,
    )

    @Serializable
    private data class Hourly(
        val time: List<Long> = emptyList(),
        val temperature_2m: List<Double?> = emptyList(),
        val weather_code: List<Int?> = emptyList(),
    )

    suspend fun fetch(lat: Double, lon: Double, slot: String): Weather {
        val url = "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f".format(java.util.Locale.US, lat, lon) +
            "&current=temperature_2m,apparent_temperature,weather_code,wind_speed_10m,is_day" +
            "&hourly=temperature_2m,weather_code&forecast_days=3&timeformat=unixtime&timezone=auto"
        val r = json.decodeFromString<Resp>(Http.getString(url))
        val h = r.hourly
        val keep = h?.time?.indices?.filter { h.temperature_2m.getOrNull(it) != null }.orEmpty()
        val w = Weather(
            tempC = r.current.temperature_2m,
            feelsC = r.current.apparent_temperature,
            code = r.current.weather_code,
            windKmh = r.current.wind_speed_10m,
            isDay = r.current.is_day == 1,
            fetchedAtMs = System.currentTimeMillis(),
            hourlyTime = keep.map { h!!.time[it] },
            hourlyTemp = keep.map { h!!.temperature_2m[it]!! },
            hourlyCode = keep.map { h!!.weather_code.getOrNull(it) ?: 0 },
        )
        prefs.edit().putString(slot, json.encodeToString(Weather.serializer(), w)).apply()
        return w
    }

    fun cached(slot: String): Weather? =
        prefs.getString(slot, null)?.let { runCatching { json.decodeFromString<Weather>(it) }.getOrNull() }

    companion object {
        /** WMO weather code → (emoji, description in the app language). */
        fun describe(code: Int, isDay: Boolean = true): Pair<String, String> = when (code) {
            0 -> (if (isDay) "☀️" else "🌙") to L.s(R.string.w_clear)
            1 -> (if (isDay) "🌤️" else "🌙") to L.s(R.string.w_mainly_clear)
            2 -> "⛅" to L.s(R.string.w_partly)
            3 -> "☁️" to L.s(R.string.w_overcast)
            45, 48 -> "🌫️" to L.s(R.string.w_fog)
            51, 53, 55 -> "🌦️" to L.s(R.string.w_drizzle)
            56, 57 -> "🌧️" to L.s(R.string.w_fz_drizzle)
            61 -> "🌦️" to L.s(R.string.w_light_rain)
            63 -> "🌧️" to L.s(R.string.w_rain)
            65 -> "🌧️" to L.s(R.string.w_heavy_rain)
            66, 67 -> "🌧️" to L.s(R.string.w_fz_rain)
            71 -> "🌨️" to L.s(R.string.w_light_snow)
            73 -> "🌨️" to L.s(R.string.w_snow)
            75 -> "❄️" to L.s(R.string.w_heavy_snow)
            77 -> "🌨️" to L.s(R.string.w_snow_grains)
            80, 81 -> "🌦️" to L.s(R.string.w_showers)
            82 -> "⛈️" to L.s(R.string.w_heavy_showers)
            85, 86 -> "🌨️" to L.s(R.string.w_snow_showers)
            95 -> "⛈️" to L.s(R.string.w_storm)
            96, 99 -> "⛈️" to L.s(R.string.w_storm_hail)
            else -> "🌡️" to "—"
        }
    }
}
