package ro.trainradar.data

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ro.trainradar.model.serviceEpochSec
import ro.trainradar.tracking.Official
import java.time.LocalDate
import kotlin.math.roundToLong

class TransitousParseTest {

    private fun encode(points: List<Pair<Double, Double>>, precision: Int): String {
        val f = Math.pow(10.0, precision.toDouble())
        val sb = StringBuilder()
        var pLat = 0L
        var pLon = 0L
        fun enc(v: Long) {
            var x = if (v < 0) (v shl 1).inv() else v shl 1
            while (x >= 0x20) {
                sb.append(((0x20 or (x and 0x1f).toInt()) + 63).toChar())
                x = x shr 5
            }
            sb.append((x + 63).toInt().toChar())
        }
        for ((la, lo) in points) {
            val a = (la * f).roundToLong()
            val b = (lo * f).roundToLong()
            enc(a - pLat); enc(b - pLon)
            pLat = a; pLon = b
        }
        return sb.toString()
    }

    // Budapest-Keleti → Szolnok → Arad, made-up times (CET in winter = UTC+1, Romania = UTC+2).
    private val line = listOf(47.5000 to 19.0833, 47.30 to 19.60, 47.1747 to 20.1931, 46.70 to 20.90, 46.1906 to 21.3239)
    private val tripJson = """
    {
      "legs": [{
        "mode": "LONG_DISTANCE",
        "displayName": "EC 73",
        "tripShortName": "73",
        "agencyName": "MÁV",
        "realTime": true,
        "from": {"name": "Budapest-Keleti", "stopId": "hu_1", "lat": 47.5000, "lon": 19.0833,
                 "scheduledDeparture": "2026-12-14T06:10:00Z", "departure": "2026-12-14T06:12:00Z"},
        "intermediateStops": [
          {"name": "Szolnok", "stopId": "hu_2", "lat": 47.1747, "lon": 20.1931,
           "scheduledArrival": "2026-12-14T07:20:00Z", "arrival": "2026-12-14T07:25:00Z",
           "scheduledDeparture": "2026-12-14T07:22:00Z", "departure": "2026-12-14T07:27:00Z"}
        ],
        "to": {"name": "Arad", "stopId": "ro_3", "lat": 46.1906, "lon": 21.3239,
               "scheduledArrival": "2026-12-14T10:05:00Z", "arrival": "2026-12-14T10:17:00.000Z"},
        "legGeometry": {"points": "${encode(line, 6)}", "precision": 6, "length": ${line.size}}
      }]
    }
    """.trimIndent()

    private val json = Json.parseToJsonElement(tripJson)

    @Test fun polylineRoundTrip() {
        val back = TransitousParse.decodePolyline(encode(line, 6), 6)
        assertEquals(line.size, back.size)
        assertEquals(46.1906, back.last().first, 1e-6)
        assertEquals(21.3239, back.last().second, 1e-6)
    }

    @Test fun tripBecomesTimetable() {
        val t = TransitousParse.train(json, "trip-1")
        assertEquals("73", t.number)
        assertEquals("EC", t.category)
        assertEquals("MÁV", t.operatorName)
        assertEquals("trip-1", t.tripId)
        assertEquals(listOf("Budapest-Keleti", "Szolnok", "Arad"), t.points.map { it.name })
        // Scheduled times, in Romanian local time: 06:10Z = 08:10.
        assertEquals(8 * 3600 + 10 * 60, t.points[0].dep)
        assertEquals(12 * 3600 + 5 * 60, t.points[2].arr)
        val date = LocalDate.of(2026, 12, 14)
        assertEquals(java.time.Instant.parse("2026-12-14T10:05:00Z").epochSecond, serviceEpochSec(date, t.points[2].arr))
        assertTrue(t.runsOn(date))
        assertFalse(t.runsOn(date.plusDays(1)))
        // Distance follows the track: more than the straight line (≈ 220 km), increasing.
        assertTrue(t.points[2].kmM > 220_000)
        assertTrue(t.points[0].kmM < t.points[1].kmM && t.points[1].kmM < t.points[2].kmM)
    }

    @Test fun liveDelays() {
        val live = TransitousParse.live(json, "trip-1", 0)
        assertTrue(live.realTime)
        assertEquals(120L, live.stops[0].delaySec)
        assertEquals(300L, live.stops[1].delaySec)
        assertEquals(720L, live.stops[2].delaySec)
    }

    @Test fun officialDelayMatchesStopsByName() {
        val train = TransitousParse.train(json, "trip-1")
        val live = TransitousParse.live(json, "trip-1", 0)
        val o = Official.compute(train, live, nextStopIndex = 1, destIndex = 2)
        assertEquals(300L, o.nextDelaySec)
        assertEquals(720L, o.destDelaySec)
        assertEquals(java.time.Instant.parse("2026-12-14T10:17:00Z").epochSecond, o.destEstEpoch)
    }

    @Test fun signalPostNextToStationDoesNotStealTheMatch() {
        fun p(name: String, km: Int, stop: Boolean, lat: Double, lon: Double) =
            ro.trainradar.model.RoutePoint(name.hashCode(), name, km, 0, 0, stop, lat, lon)
        val cfr = ro.trainradar.model.TrainTimetable(
            "1836", "IR", "CFR", "20261211", "20261211",
            listOf(
                p("Chitila", 0, true, 44.508, 25.98),
                p("Bucureşti Nord Post 5", 6_000, false, 44.452, 26.072),
                // The official data lists the terminus twice: passing point, then the stop.
                p("Bucureşti Nord Gr.A", 6_900, false, 44.4465, 26.0736),
                p("Bucureşti Nord Gr.A", 7_000, true, 44.4465, 26.0736),
            ),
            emptyList(),
        )
        val live = LiveTrip(
            "t", true,
            listOf(
                LiveStop("Chitila", 44.508, 25.98, 100, 160, 400, 460),
                LiveStop("București Nord Gr.A", 44.4466, 26.0737, 1000, null, 1420, null),
            ),
            0,
        )
        val o = Official.compute(cfr, live, nextStopIndex = 3, destIndex = 3)
        assertEquals(420L, o.destDelaySec)
        assertEquals(420L, o.nextDelaySec)
        assertEquals(1420L, o.destEstEpoch)
    }

    @Test fun departuresAndNumberLookup() {
        val st = Json.parseToJsonElement(
            """
            {"stopTimes": [
              {"place": {"name": "Cluj Napoca", "scheduledDeparture": "2026-12-14T06:55:00Z", "departure": "2026-12-14T07:03:00Z"},
               "tripId": "20261214_ro-railway_1836", "displayName": "IR 1836", "headsign": "București Nord",
               "agencyName": "CFR Călători", "realTime": true},
              {"place": {"name": "Cluj Napoca", "scheduledDeparture": "2026-12-14T07:00:00Z"},
               "tripId": "x", "displayName": "R 4100", "tripTo": {"name": "Dej"}}
            ], "place": {}, "previousPageCursor": "", "nextPageCursor": ""}
            """
        )
        val d = TransitousParse.departures(st)
        assertEquals(2, d.size)
        assertEquals(480L, d[0].delaySec)
        assertEquals("Dej", d[1].towards)
        assertEquals(0L, d[1].delaySec)
        assertEquals("20261214_ro-railway_1836", TransitousParse.tripIdForNumber(st, "1836"))
        assertNull(TransitousParse.tripIdForNumber(st, "183"))
    }

    @Test fun sameTrainFromSeveralFeedsIsListedOnce() {
        val st = Json.parseToJsonElement(
            """
            {"stopTimes": [
              {"place": {"scheduledDeparture": "2026-12-11T19:30:00Z"}, "tripId": "at", "displayName": "EN 462", "headsign": "Salzburg Hbf"},
              {"place": {"scheduledDeparture": "2026-12-11T19:30:00Z"}, "tripId": "de", "displayName": "EN", "tripShortName": "000462", "headsign": "Salzburg Hbf"},
              {"place": {"scheduledDeparture": "2026-12-11T19:30:00Z", "departure": "2026-12-11T19:34:00Z"}, "tripId": "hu", "displayName": "EuroNight 462", "realTime": true},
              {"place": {"scheduledDeparture": "2026-12-11T19:30:00Z"}, "tripId": "x", "displayName": "EN 40462"}
            ], "place": {}, "previousPageCursor": "", "nextPageCursor": ""}
            """
        )
        val d = TransitousParse.departures(st)
        assertEquals(listOf("hu", "x"), d.map { it.tripId }.sorted().let { listOf(it[0], it[1]) })
        assertEquals(240L, d.first { it.tripId == "hu" }.delaySec)
        assertEquals("hu", TransitousParse.tripIdForNumber(st, "462"))
    }

    @Test fun geocodeKeepsOnlyStops() {
        val g = Json.parseToJsonElement(
            """[{"type":"STOP","id":"hu_1","name":"Budapest-Keleti","lat":47.5,"lon":19.08,"country":"HU"},
                {"type":"ADDRESS","id":"a","name":"Keleti utca","lat":47.4,"lon":19.0}]"""
        )
        val s = TransitousParse.stations(g)
        assertEquals(1, s.size)
        assertEquals("hu_1", s[0].id)
    }
}
