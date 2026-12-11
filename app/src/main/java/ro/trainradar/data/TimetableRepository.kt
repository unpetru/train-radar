package ro.trainradar.data

import android.content.Context
import ro.trainradar.L
import ro.trainradar.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import ro.trainradar.model.TrainTimetable
import java.io.File
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * Official Romanian timetables (all passenger operators) from data.gov.ro.
 * Files are kept on the phone, so search works without signal.
 */
class TimetableRepository(private val context: Context) {

    @Serializable
    data class IndexedFile(
        val file: String,
        val operatorName: String,
        val validFrom: String,
        val validTo: String,
        val numbers: List<String>,
    )

    @Serializable
    data class Index(val updatedAtMs: Long, val files: List<IndexedFile>)

    private val dir = File(context.filesDir, "timetables").apply { mkdirs() }
    private val indexFile = File(dir, "index.json")
    private val cacheDir = File(context.filesDir, "trains").apply { mkdirs() }
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Volatile private var index: Index? = null

    fun currentIndex(): Index? = index ?: runCatching {
        json.decodeFromString<Index>(indexFile.readText())
    }.getOrNull()?.also { index = it }

    fun hasData(): Boolean = currentIndex()?.files?.isNotEmpty() == true

    /** Downloads timetables valid now and next year, then rebuilds the index. */
    suspend fun refresh(progress: (String) -> Unit) = withContext(Dispatchers.IO) {
        progress(L.s(R.string.tt_searching))
        val res = Http.getString(CKAN_SEARCH)
        val root = json.parseToJsonElement(res).jsonObject
        val packages = root["result"]!!.jsonObject["results"]!!.jsonArray
        val year = LocalDate.now().year
        val wantedYears = listOf("${year - 1}-$year", "$year-${year + 1}")
        val urls = packages.flatMap { pkg ->
            pkg.jsonObject["resources"]?.jsonArray.orEmpty().mapNotNull {
                it.jsonObject["url"]?.jsonPrimitive?.content
            }
        }.filter { url -> url.endsWith(".xml", true) && wantedYears.any { url.contains(it) } }
            .distinct()
        if (urls.isEmpty()) error(L.s(R.string.tt_no_files))

        val keep = HashSet<String>()
        urls.forEachIndexed { i, url ->
            val name = url.substringAfterLast('/')
            keep += name
            val f = File(dir, name)
            if (!f.exists() || f.length() == 0L) {
                Http.download(url, f) { done, total ->
                    val pct = if (total > 0) " ${done * 100 / total}%" else ""
                    progress(L.s(R.string.tt_downloading, i + 1, urls.size, operatorFromFile(name), pct))
                }
            }
        }
        dir.listFiles()?.filter { it.name.endsWith(".xml") && it.name !in keep }?.forEach { it.delete() }

        val files = keep.sorted().mapIndexed { i, name ->
            progress(L.s(R.string.tt_indexing, i + 1, keep.size, operatorFromFile(name)))
            val info = File(dir, name).inputStream().buffered().use { TimetableParser.scan(it) }
            IndexedFile(name, operatorFromFile(name), info.validFrom, info.validTo, info.numbers.sorted())
        }.filter { it.numbers.isNotEmpty() }
        val idx = Index(System.currentTimeMillis(), files)
        indexFile.writeText(json.encodeToString(Index.serializer(), idx))
        index = idx
        cacheDir.listFiles()?.forEach { it.delete() }
        progress(L.s(R.string.tt_done, files.sumOf { it.numbers.size }))
    }

    /**
     * Finds [number] in the timetable valid on [date] (falls back to any file holding it).
     * Returns the train with station coordinates filled in.
     */
    suspend fun find(number: String, date: LocalDate): TrainTimetable? = withContext(Dispatchers.IO) {
        val n = number.trim().trimStart('0').ifEmpty { number.trim() }
        val idx = currentIndex() ?: return@withContext null
        val d = date.format(DateTimeFormatter.BASIC_ISO_DATE)
        val holders = idx.files.filter { n in it.numbers }
        val ordered = holders.sortedByDescending { d >= it.validFrom && d <= it.validTo }
        for (f in ordered) {
            val cache = File(cacheDir, "${f.file}-$n.json")
            val cached = runCatching { json.decodeFromString<TrainTimetable>(cache.readText()) }.getOrNull()
            if (cached != null) return@withContext cached
            val raw = File(dir, f.file).inputStream().buffered().use {
                TimetableParser.findTrain(it, n, f.operatorName)
            } ?: continue
            val located = raw.copy(points = StationDb.get(context).locate(raw.points))
            cache.writeText(json.encodeToString(TrainTimetable.serializer(), located))
            return@withContext located
        }
        null
    }

    companion object {
        private const val CKAN_SEARCH =
            "https://data.gov.ro/api/3/action/package_search?q=mersul%20trenurilor&rows=100"

        fun operatorFromFile(name: String): String {
            val n = name.lowercase()
            return when {
                "sntfc" in n -> "CFR Călători"
                "regio" in n && "trans" in n -> "Regiotrans"
                "regio" in n -> "Regio Călători"
                "interregional" in n -> "InterRegional Călători"
                "tfc" in n || "transferoviar" in n -> "Transferoviar Călători"
                "astra" in n -> "Astra Trans Carpatic"
                "softrans" in n -> "Softrans"
                "ferotrafic" in n -> "Ferotrafic TFI"
                "moldova" in n -> "Calea Ferată din Moldova"
                else -> name.substringBeforeLast('.')
            }
        }
    }
}
