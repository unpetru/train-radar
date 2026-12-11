package ro.trainradar.data

import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import ro.trainradar.model.CalendarRule
import ro.trainradar.model.RoutePoint
import ro.trainradar.model.TrainTimetable
import java.io.InputStream

/**
 * Streaming reader for the CFR/ARF timetable XML published on data.gov.ro
 * (schema trnIfSchema_v4: XmlIf/XmlMts/Mt/Trenuri/Tren/Trase/Trasa/ElementTrasa).
 *
 * Facts about the format, checked against the 2025-2026 and 2026-2027 files:
 *  - Km is the segment length in metres, OraP/OraS are seconds since midnight
 *    (they wrap after midnight, so they are unwrapped here).
 *  - StationareSecunde and TipOprire describe the ORIGIN station of each element
 *    (OraP of an element minus OraS of the previous one equals that dwell).
 *  - TipOprire: C = commercial stop, N = passes through, T = technical, A = other stop.
 */
object TimetableParser {

    data class Element(
        val codO: Int, val nameO: String,
        val codD: Int, val nameD: String,
        val km: Int, val oraP: Int, val oraS: Int,
        val tip: String,
    )

    data class FileInfo(val validFrom: String, val validTo: String, val numbers: Set<String>)

    private fun newParser(input: InputStream): XmlPullParser =
        XmlPullParserFactory.newInstance().newPullParser().apply {
            setInput(input, "UTF-8")
        }

    /** Reads only the validity header and the list of train numbers in a file. */
    fun scan(input: InputStream): FileInfo {
        val p = newParser(input)
        var from = ""
        var to = ""
        val numbers = HashSet<String>()
        var ev = p.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.START_TAG) {
                when (p.name) {
                    "Mt" -> {
                        from = p.getAttributeValue(null, "MtValabilDeLa") ?: ""
                        to = p.getAttributeValue(null, "MtValabilPinaLa") ?: ""
                    }
                    "Tren" -> p.getAttributeValue(null, "Numar")?.let { numbers += it.trim() }
                }
            }
            ev = p.next()
        }
        return FileInfo(from, to, numbers)
    }

    /** Finds train [number] in a file; returns null if it is not there. */
    fun findTrain(input: InputStream, number: String, operatorName: String): TrainTimetable? {
        val p = newParser(input)
        var from = ""
        var to = ""
        var capturing = false
        var category = ""
        var trasaIndex = 0
        val elements = ArrayList<Element>()
        val calendars = ArrayList<CalendarRule>()
        var ev = p.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.START_TAG) {
                when (p.name) {
                    "Mt" -> {
                        from = p.getAttributeValue(null, "MtValabilDeLa") ?: ""
                        to = p.getAttributeValue(null, "MtValabilPinaLa") ?: ""
                    }
                    "Tren" -> if (p.getAttributeValue(null, "Numar")?.trim() == number) {
                        capturing = true
                        category = p.getAttributeValue(null, "CategorieTren") ?: ""
                        trasaIndex = 0
                    }
                    "Trasa" -> if (capturing) trasaIndex++
                    "ElementTrasa" -> if (capturing && trasaIndex == 1) elements += Element(
                        codO = p.attrInt("CodStaOrigine"),
                        nameO = p.getAttributeValue(null, "DenStaOrigine") ?: "",
                        codD = p.attrInt("CodStaDest"),
                        nameD = p.getAttributeValue(null, "DenStaDestinatie") ?: "",
                        km = p.attrInt("Km"),
                        oraP = p.attrInt("OraP"),
                        oraS = p.attrInt("OraS"),
                        tip = p.getAttributeValue(null, "TipOprire") ?: "N",
                    )
                    "CalendarTren" -> if (capturing) calendars += CalendarRule(
                        from = p.getAttributeValue(null, "DeLa") ?: "",
                        to = p.getAttributeValue(null, "PinaLa") ?: "",
                        weekdays = p.attrInt("Zile"),
                        include = (p.getAttributeValue(null, "Tip") ?: "Da") != "Nu",
                    )
                }
            } else if (ev == XmlPullParser.END_TAG && p.name == "Tren" && capturing) {
                if (elements.isEmpty()) return null
                return TrainTimetable(
                    number = number,
                    category = category,
                    operatorName = operatorName,
                    validFrom = from,
                    validTo = to,
                    points = buildPoints(elements),
                    calendars = calendars,
                )
            }
            ev = p.next()
        }
        return null
    }

    private fun XmlPullParser.attrInt(name: String): Int =
        getAttributeValue(null, name)?.trim()?.substringBefore('.')?.toIntOrNull() ?: 0

    /** Converts route elements into an ordered list of stations with unwrapped times. */
    fun buildPoints(els: List<Element>): List<RoutePoint> {
        var offset = 0
        var prev = -1
        fun unwrap(t: Int): Int {
            var v = t + offset
            if (v < prev) {
                offset += 86400
                v += 86400
            }
            prev = v
            return v
        }

        val out = ArrayList<RoutePoint>(els.size + 1)
        val first = els.first()
        val dep0 = unwrap(first.oraP)
        out += RoutePoint(first.codO, first.nameO, 0, dep0, dep0, stop = true)
        var cum = 0
        for (i in els.indices) {
            val e = els[i]
            cum += e.km
            val arr = unwrap(e.oraS)
            val next = els.getOrNull(i + 1)
            val dep = if (next != null) unwrap(next.oraP) else arr
            val stop = next == null || next.tip == "C" || next.tip == "A"
            out += RoutePoint(e.codD, e.nameD, cum, arr, dep, stop)
        }
        return out
    }
}
