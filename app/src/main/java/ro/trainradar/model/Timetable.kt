package ro.trainradar.model

import kotlinx.serialization.Serializable
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

val RO_ZONE: ZoneId = ZoneId.of("Europe/Bucharest")
private val YMD: DateTimeFormatter = DateTimeFormatter.BASIC_ISO_DATE

/**
 * One station the train passes, in route order.
 * [kmM] cumulative distance from the origin in metres.
 * [arr]/[dep] seconds from midnight of the service day (can exceed 86400 after midnight).
 */
@Serializable
data class RoutePoint(
    val code: Int,
    val name: String,
    val kmM: Int,
    val arr: Int,
    val dep: Int,
    val stop: Boolean,
    val lat: Double? = null,
    val lon: Double? = null,
) {
    val hasCoords: Boolean get() = lat != null && lon != null
}

@Serializable
data class CalendarRule(
    val from: String,
    val to: String,
    /** bit 0 = Monday … bit 6 = Sunday; 0 = unknown (treated as every day). */
    val weekdays: Int,
    val include: Boolean,
)

@Serializable
data class TrainTimetable(
    val number: String,
    val category: String,
    val operatorName: String,
    val validFrom: String,
    val validTo: String,
    val points: List<RoutePoint>,
    val calendars: List<CalendarRule>,
    /** Set for trains loaded from Transitous (international): the trip they came from. */
    val tripId: String? = null,
) {
    val title: String get() = "$category $number"
    val origin: RoutePoint get() = points.first()
    val terminus: RoutePoint get() = points.last()
    val stopIndices: List<Int> get() = points.indices.filter { points[it].stop }

    /** Does the train leave its origin on [date]? */
    fun runsOn(date: LocalDate): Boolean {
        val d = date.format(YMD)
        if (d < validFrom || d > validTo) return false
        if (calendars.isEmpty()) return true
        val bit = 1 shl (date.dayOfWeek.value - DayOfWeek.MONDAY.value)
        var runs = false
        for (c in calendars) {
            if (d < c.from || d > c.to) continue
            val dayOk = c.weekdays and 127 == 0 || c.weekdays and bit != 0
            if (!dayOk) continue
            runs = c.include
        }
        return runs
    }
}

/** Turns "seconds from service-day midnight" into a real instant (DST-safe). */
fun serviceTime(serviceDate: LocalDate, sec: Int): ZonedDateTime {
    val days = Math.floorDiv(sec, 86400)
    val rem = Math.floorMod(sec, 86400)
    return serviceDate.plusDays(days.toLong()).atTime(LocalTime.ofSecondOfDay(rem.toLong())).atZone(RO_ZONE)
}

fun serviceEpochSec(serviceDate: LocalDate, sec: Int): Long = serviceTime(serviceDate, sec).toEpochSecond()
