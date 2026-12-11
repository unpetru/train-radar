package ro.trainradar.data

import android.content.Context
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
        /** WMO weather code → (emoji, Romanian description). */
        fun describe(code: Int, isDay: Boolean = true): Pair<String, String> = when (code) {
            0 -> (if (isDay) "☀️" else "🌙") to "Senin"
            1 -> (if (isDay) "🌤️" else "🌙") to "Predominant senin"
            2 -> "⛅" to "Parțial noros"
            3 -> "☁️" to "Înnorat"
            45, 48 -> "🌫️" to "Ceață"
            51, 53, 55 -> "🌦️" to "Burniță"
            56, 57 -> "🌧️" to "Burniță înghețată"
            61 -> "🌦️" to "Ploaie slabă"
            63 -> "🌧️" to "Ploaie"
            65 -> "🌧️" to "Ploaie puternică"
            66, 67 -> "🌧️" to "Ploaie înghețată"
            71 -> "🌨️" to "Ninsoare slabă"
            73 -> "🌨️" to "Ninsoare"
            75 -> "❄️" to "Ninsoare abundentă"
            77 -> "🌨️" to "Grăunțe de zăpadă"
            80, 81 -> "🌦️" to "Averse"
            82 -> "⛈️" to "Averse puternice"
            85, 86 -> "🌨️" to "Averse de ninsoare"
            95 -> "⛈️" to "Furtună"
            96, 99 -> "⛈️" to "Furtună cu grindină"
            else -> "🌡️" to "—"
        }
    }
}
