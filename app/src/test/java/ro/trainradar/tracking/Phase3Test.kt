package ro.trainradar.tracking

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ro.trainradar.engine.Phase
import ro.trainradar.engine.RouteGeo
import ro.trainradar.engine.Side
import ro.trainradar.engine.TripState
import ro.trainradar.model.RoutePoint
import ro.trainradar.model.TrainTimetable
import ro.trainradar.model.serviceEpochSec
import java.time.LocalDate

class Phase3Test {
    private val date = LocalDate.of(2026, 12, 14) // Monday

    private fun train(number: String, vararg stops: Triple<String, Int, Int>) = TrainTimetable(
        number = number, category = "IR", operatorName = "Test", validFrom = "20261213", validTo = "20271211",
        points = stops.mapIndexed { i, (name, arr, dep) ->
            RoutePoint(100 + i, name, i * 10_000, arr, dep, true, 45.0 + i * 0.09, 25.0)
        },
        calendars = emptyList(),
    )

    // ---------- connections ----------

    @Test fun stationNamesMatchAcrossPlatformsAndDiacritics() {
        assertTrue(Connections.sameStation("Bucureşti Nord Gr.A", "București Nord"))
        assertTrue(Connections.sameStation("Braşov", "Brașov"))
        assertFalse(Connections.sameStation("București Nord", "București Basarab"))
    }

    @Test fun connectionFoundAfterMyArrival() {
        val my = train("1836", Triple("Cluj", 8 * 3600, 8 * 3600), Triple("Bucureşti Nord Gr.A", 22 * 3600, 22 * 3600))
        val conn = train(
            "1655",
            Triple("Bucureşti Nord Gr.B", 22 * 3600 + 1800, 22 * 3600 + 1800),
            Triple("Constanța", 25 * 3600, 25 * 3600),
        )
        val c = Connections.match(my, date, 1, conn, listOf(date.minusDays(1), date, date.plusDays(1))).getOrThrow()
        assertEquals(serviceEpochSec(date, 22 * 3600 + 1800), c.depEpoch)
        assertEquals("Bucureşti Nord Gr.B", c.station)
    }

    @Test fun connectionThatDoesNotStopThereIsRejected() {
        val my = train("1", Triple("A", 0, 0), Triple("B", 3600, 3600))
        val conn = train("2", Triple("C", 7200, 7200), Triple("D", 9000, 9000))
        assertTrue(Connections.match(my, date, 1, conn, listOf(date)).isFailure)
    }

    @Test fun riskLevels() {
        assertEquals(ConnectionRisk.OK, Connections.risk(15 * 60))
        assertEquals(ConnectionRisk.TIGHT, Connections.risk(5 * 60))
        assertEquals(ConnectionRisk.MISSED, Connections.risk(60))
        assertEquals(ConnectionRisk.MISSED, Connections.risk(-300))
    }

    @Test fun connectionAlertsEscalateOnce() {
        val m = AlertMemory()
        val s = AppSettings(alarmMinutes = 0, delayAlertMin = 0)
        val trip = trip()
        assertTrue(AlertLogic.evaluate(trip, now, s, m, 20 * 60).isEmpty())
        assertEquals(ConnectionRisk.TIGHT, (AlertLogic.evaluate(trip, now, s, m, 8 * 60).single() as AlertEvent.ConnectionRisk).risk)
        assertTrue(AlertLogic.evaluate(trip, now, s, m, 6 * 60).isEmpty())
        assertEquals(ConnectionRisk.MISSED, (AlertLogic.evaluate(trip, now, s, m, 60).single() as AlertEvent.ConnectionRisk).risk)
        assertTrue(AlertLogic.evaluate(trip, now, s, m, -60).isEmpty())
    }

    private val now = 1_800_000_000_000L
    private fun trip() = TripState(
        phase = Phase.RUNNING, alongM = 1.0, offRouteM = 5.0, speedKmh = 80, delaySec = 0,
        nextStopIndex = 1, nextStopDistM = 1.0, nextStopSchedEpoch = 0, nextStopEstEpoch = 0,
        destIndex = 1, destSchedEpoch = now / 1000 + 7200, destEstEpoch = now / 1000 + 7200,
        destDistM = 100_000.0, routeLat = null, routeLon = null, lastFixMs = now, accuracyM = 5f,
    )

    // ---------- window side ----------

    @Test fun sideOfTheTrackHeadingNorth() {
        val pts = train("1", Triple("S", 0, 0), Triple("N", 600, 600)).points // due north
        val east = RouteGeo.locate(pts, 45.045, 25.02)!!
        assertEquals(Side.RIGHT, east.side)
        assertEquals(5_000.0, east.alongM, 300.0)
        val west = RouteGeo.locate(pts, 45.045, 24.98)!!
        assertEquals(Side.LEFT, west.side)
        assertEquals(1_570.0, west.offsetM, 50.0)
    }

    // ---------- history stats ----------

    @Test fun statsIgnoreSpeedSpikesAndAverageDelay() {
        val s = TripStats()
        assertNull(s.avgDelaySec)
        s.add(1_000.0, 80, 60)
        s.add(21_000.0, 450, 120) // GPS spike
        s.add(41_000.0, 120, 180)
        assertEquals(40_000.0, s.distanceM, 0.1)
        assertEquals(120, s.maxSpeedKmh)
        assertEquals(120, s.avgDelaySec)
        assertEquals(180, s.lastDelaySec)
    }

    @Test fun historyTotals() {
        fun r(title: String, km: Double, delay: Int?) = TripRecord(
            "1", title, "Op", "2026-12-14", "A", "B", km, 100, delay, delay, 0, 0,
        )
        val list = listOf(r("IR 1", 100.0, 600), r("IR 1", 50.0, 0), r("R 2", 20.0, null))
        val t = History.totals(list)
        assertEquals(3, t.trips)
        assertEquals(170.0, t.km, 0.01)
        assertEquals(5.0, t.avgArrivalDelayMin!!, 0.01)
        assertEquals(listOf(Triple("IR 1", 2, 5.0)), History.perTrain(list))
    }
}
