package ro.trainradar.tracking

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/** One finished trip, kept on the phone. */
@Serializable
data class TripRecord(
    val number: String,
    val title: String,
    val operatorName: String,
    val date: String,
    val from: String,
    val to: String,
    val distanceKm: Double,
    val maxSpeedKmh: Int,
    /** Delay at the end of the trip (arrival delay when the train arrived). */
    val finalDelaySec: Int?,
    val avgDelaySec: Int?,
    val startedAtMs: Long,
    val endedAtMs: Long,
)

/** Statistics gathered while following a train; becomes a [TripRecord] at the end. */
class TripStats {
    var firstAlongM: Double? = null
    var lastAlongM: Double? = null
    var maxSpeedKmh = 0
    var lastDelaySec: Int? = null
    private var delaySum = 0L
    private var delayCount = 0
    var startedAtMs: Long = System.currentTimeMillis()

    fun add(alongM: Double, speedKmh: Int?, delaySec: Int?) {
        if (firstAlongM == null) firstAlongM = alongM
        lastAlongM = alongM
        // GPS speed spikes above anything a Romanian train does are noise.
        if (speedKmh != null && speedKmh in 1..200 && speedKmh > maxSpeedKmh) maxSpeedKmh = speedKmh
        if (delaySec != null) {
            lastDelaySec = delaySec
            delaySum += delaySec
            delayCount++
        }
    }

    val distanceM: Double get() = ((lastAlongM ?: 0.0) - (firstAlongM ?: 0.0)).coerceAtLeast(0.0)
    val avgDelaySec: Int? get() = if (delayCount == 0) null else (delaySum / delayCount).toInt()
}

object History {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private fun file(c: Context) = File(c.filesDir, "history.json")

    fun load(c: Context): List<TripRecord> =
        runCatching { json.decodeFromString<List<TripRecord>>(file(c).readText()) }.getOrDefault(emptyList())

    @Synchronized
    fun add(c: Context, r: TripRecord) {
        // The newest 500 trips are plenty, and keep the file small to read.
        val all = (listOf(r) + load(c)).take(MAX_TRIPS)
        file(c).writeText(json.encodeToString(kotlinx.serialization.builtins.ListSerializer(TripRecord.serializer()), all))
    }

    private const val MAX_TRIPS = 500

    fun clear(c: Context) {
        file(c).delete()
    }

    data class Totals(val trips: Int, val km: Double, val avgArrivalDelayMin: Double?, val worstDelayMin: Int?)

    fun totals(list: List<TripRecord>): Totals {
        val delays = list.mapNotNull { it.finalDelaySec }
        return Totals(
            trips = list.size,
            km = list.sumOf { it.distanceKm },
            avgArrivalDelayMin = if (delays.isEmpty()) null else delays.average() / 60.0,
            worstDelayMin = delays.maxOrNull()?.let { it / 60 },
        )
    }

    /** Average arrival delay per train, worst first. */
    fun perTrain(list: List<TripRecord>): List<Triple<String, Int, Double>> =
        list.filter { it.finalDelaySec != null }
            .groupBy { it.title }
            .map { (title, rs) -> Triple(title, rs.size, rs.mapNotNull { it.finalDelaySec }.average() / 60.0) }
            .sortedByDescending { it.third }
}
