package ro.trainradar.tracking

import kotlinx.serialization.Serializable
import ro.trainradar.data.TimetableRepository
import ro.trainradar.model.TrainTimetable
import ro.trainradar.model.serviceEpochSec
import java.text.Normalizer
import java.time.LocalDate

/** A train I change to at my destination station. */
@Serializable
data class Connection(
    val number: String,
    val title: String,
    val station: String,
    val depEpoch: Long,
)

/** How comfortable the change is, given my estimated arrival. */
enum class ConnectionRisk { OK, TIGHT, MISSED }

object Connections {
    const val TIGHT_SEC = 10 * 60L
    const val MISSED_SEC = 3 * 60L

    fun risk(marginSec: Long): ConnectionRisk = when {
        marginSec < MISSED_SEC -> ConnectionRisk.MISSED
        marginSec < TIGHT_SEC -> ConnectionRisk.TIGHT
        else -> ConnectionRisk.OK
    }

    /** "Bucureşti Nord Gr.A" and "București Nord" are the same place for a change of train. */
    fun sameStation(a: String, b: String): Boolean = key(a) == key(b)

    private fun key(name: String): String {
        val s = Normalizer.normalize(name.lowercase().replace('ş', 's').replace('ţ', 't'), Normalizer.Form.NFD)
            .replace(Regex("\\p{M}"), "")
            .replace(Regex("\\b(gr\\.?\\s*[ab]|hm\\.?|hc\\.?|h\\.)"), " ")
            .replace(Regex("[^a-z0-9]+"), " ")
        return s.trim()
    }

    /**
     * Finds where and when [conn] leaves from my destination, on the run that departs after
     * I am due to arrive. Returns a message instead when it does not connect.
     */
    fun match(
        my: TrainTimetable, myDate: LocalDate, destIndex: Int, conn: TrainTimetable, connDates: List<LocalDate>,
    ): Result<Connection> {
        val dest = my.points[destIndex]
        val myArr = serviceEpochSec(myDate, dest.arr)
        val idx = conn.points.indices.firstOrNull { i ->
            i < conn.points.lastIndex && conn.points[i].stop &&
                (conn.points[i].code == dest.code || sameStation(conn.points[i].name, dest.name))
        } ?: return Result.failure(IllegalArgumentException(ro.trainradar.L.s(ro.trainradar.R.string.conn_err_no_stop, conn.title, dest.name)))
        val p = conn.points[idx]
        val candidates = connDates
            .filter { conn.runsOn(it) || conn.calendars.isEmpty() }
            .map { serviceEpochSec(it, p.dep) }
            .filter { it >= myArr - 30 * 60 }
            .sorted()
        val dep = candidates.firstOrNull()
            ?: return Result.failure(IllegalArgumentException(ro.trainradar.L.s(ro.trainradar.R.string.conn_err_no_dep, conn.title, p.name)))
        return Result.success(Connection(conn.number, conn.title, p.name, dep))
    }

    suspend fun find(
        repo: TimetableRepository, my: TrainTimetable, myDate: LocalDate, destIndex: Int, number: String,
    ): Result<Connection> {
        val arrDate = java.time.Instant.ofEpochSecond(serviceEpochSec(myDate, my.points[destIndex].arr))
            .atZone(ro.trainradar.model.RO_ZONE).toLocalDate()
        val conn = repo.find(number, arrDate)
            ?: return Result.failure(IllegalArgumentException(ro.trainradar.L.s(ro.trainradar.R.string.conn_err_not_found, number)))
        return match(my, myDate, destIndex, conn, listOf(arrDate.minusDays(1), arrDate, arrDate.plusDays(1)))
    }
}
