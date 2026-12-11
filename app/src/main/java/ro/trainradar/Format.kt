package ro.trainradar

import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import kotlin.math.roundToInt

object Format {
    private val HM = DateTimeFormatter.ofPattern("HH:mm")
    private val DM = DateTimeFormatter.ofPattern("dd.MM.yyyy")

    /** Clock time in the phone's own time zone: abroad it matches the station boards (same as RO at home). */
    fun time(epochSec: Long?): String =
        epochSec?.let { Instant.ofEpochSecond(it).atZone(java.time.ZoneId.systemDefault()).format(HM) } ?: "--:--"

    fun timeMs(epochMs: Long): String = time(epochMs / 1000)

    fun date(d: LocalDate): String = d.format(DM)

    fun km(m: Double?): String = when {
        m == null -> "—"
        m < 1_000 -> "${(m / 10).roundToInt() * 10} m"
        m < 10_000 -> "%.1f km".format(m / 1000)
        else -> "${(m / 1000).roundToInt()} km"
    }

    fun delay(sec: Int?): String = when {
        sec == null -> "—"
        abs(sec) < 60 -> L.s(R.string.on_time)
        sec > 0 -> "+${(sec / 60.0).roundToInt()} min"
        else -> "−${(-sec / 60.0).roundToInt()} min"
    }

    fun duration(sec: Long): String {
        if (sec <= 0) return "0 min"
        val h = sec / 3600
        val m = (sec % 3600) / 60
        return if (h > 0) "${h} h ${m} min" else "$m min"
    }

    fun temp(c: Double): String = "${c.roundToInt()}°C"
}
