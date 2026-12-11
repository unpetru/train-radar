package ro.trainradar.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ro.trainradar.data.TimetableParser
import ro.trainradar.model.CalendarRule
import ro.trainradar.model.RoutePoint
import ro.trainradar.model.TrainTimetable
import ro.trainradar.model.serviceEpochSec
import java.time.LocalDate

class TripEngineTest {

    private val date = LocalDate.of(2026, 12, 11)
    private val degPer10km = 10_000 / 110_540.0

    /** A → (pass) B → C (stop 2 min) → D; due north, 10 km apart, 10 min per segment. */
    private fun train(): TrainTimetable {
        val t0 = 8 * 3600
        fun p(i: Int, code: Int, name: String, arr: Int, dep: Int, stop: Boolean) =
            RoutePoint(code, name, i * 10_000, arr, dep, stop, 45.0 + i * degPer10km, 25.0)
        return TrainTimetable(
            number = "9999", category = "IR", operatorName = "Test",
            validFrom = "20261213", validTo = "20271211",
            points = listOf(
                p(0, 1, "A", t0, t0, true),
                p(1, 2, "B", t0 + 600, t0 + 600, false),
                p(2, 3, "C", t0 + 1200, t0 + 1320, true),
                p(3, 4, "D", t0 + 1920, t0 + 1920, true),
            ),
            calendars = emptyList(),
        )
    }

    private fun fixAt(alongM: Double, secOfDay: Int, speedKmh: Float) = Fix(
        lat = 45.0 + alongM / 110_540.0, lon = 25.0003, speedMps = speedKmh / 3.6f, accuracyM = 8f,
        timeMs = serviceEpochSec(date, secOfDay) * 1000,
    )

    @Test fun onTimeMidSegment() {
        val e = TripEngine(train(), date)
        val s = e.update(fixAt(5_000.0, 8 * 3600 + 300, 60f))
        assertEquals(Phase.RUNNING, s.phase)
        assertEquals(0, s.delaySec!!)
        assertEquals(60, s.speedKmh)
        assertEquals(2, s.nextStopIndex) // B is passed without stopping
        assertEquals(15_000.0, s.nextStopDistM!!, 50.0)
    }

    @Test fun lateMidSegment() {
        val e = TripEngine(train(), date)
        // Should be at 15 km at 08:15; it is at 15 km at 08:22 → 7 min late.
        val s = e.update(fixAt(15_000.0, 8 * 3600 + 22 * 60, 80f))
        assertEquals(7 * 60, s.delaySec!!, )
        assertEquals(serviceEpochSec(date, 8 * 3600 + 1920) + 420, s.destEstEpoch)
    }

    @Test fun dwellingInStationIsOnTimeUntilDeparture() {
        val e = TripEngine(train(), date)
        val s = e.update(fixAt(20_000.0, 8 * 3600 + 21 * 60, 0f))
        assertEquals(Phase.AT_STATION, s.phase)
        assertEquals(0, s.delaySec!!)
        // Still standing 3 minutes after the scheduled departure → 3 min late.
        val e2 = TripEngine(train(), date)
        val s2 = e2.update(fixAt(20_000.0, 8 * 3600 + 25 * 60, 0f))
        assertEquals(180, s2.delaySec!!)
    }

    @Test fun earlyDoesNotMoveEstimatesEarlier() {
        val e = TripEngine(train(), date)
        val s = e.update(fixAt(15_000.0, 8 * 3600 + 12 * 60, 90f))
        assertTrue(s.delaySec!! < 0)
        assertEquals(s.destSchedEpoch, s.destEstEpoch)
    }

    @Test fun offRouteIsDetected() {
        val e = TripEngine(train(), date)
        val s = e.update(Fix(45.1, 25.2, 0f, 10f, serviceEpochSec(date, 8 * 3600) * 1000))
        assertEquals(Phase.OFF_ROUTE, s.phase)
    }

    @Test fun offRouteKeepsLastPositionAndDelay() {
        val e = TripEngine(train(), date)
        // 7 min late at 15 km, then a bad fix far off the line a minute later.
        e.update(fixAt(15_000.0, 8 * 3600 + 22 * 60, 80f))
        val s = e.update(Fix(45.1, 25.2, 0f, 10f, serviceEpochSec(date, 8 * 3600 + 23 * 60) * 1000))
        assertEquals(Phase.OFF_ROUTE, s.phase)
        // On time it would be at C (20 km); 7 min late it is still around 15-16 km, never behind 15 km.
        assertTrue(s.alongM in 15_000.0..17_000.0)
        assertEquals(7 * 60, s.delaySec!!)
    }

    @Test fun arrivedAtDestination() {
        val e = TripEngine(train(), date, destIndex = 3)
        val s = e.update(fixAt(30_000.0, 8 * 3600 + 1980, 0f))
        assertEquals(Phase.ARRIVED, s.phase)
        assertNull(s.nextStopIndex)
        assertEquals(60, s.delaySec!!)
    }

    @Test fun clockStateFollowsSchedule() {
        val e = TripEngine(train(), date)
        val s = e.stateFromClock(serviceEpochSec(date, 8 * 3600 + 1500) * 1000)
        // 08:25 = 3 min after leaving C (08:22) on a 10-min run to D → 20 km + 3 km.
        assertEquals(23_000.0, s.alongM, 1.0)
    }

    @Test fun midnightIsUnwrapped() {
        val els = listOf(
            TimetableParser.Element(1, "A", 2, "B", 10_000, 86_000, 86_300, "C"),
            TimetableParser.Element(2, "B", 3, "C", 10_000, 86_360, 300, "C"),
            TimetableParser.Element(3, "C", 4, "D", 10_000, 420, 900, "N"),
        )
        val pts = TimetableParser.buildPoints(els)
        assertEquals(listOf(86_000, 86_300, 86_700, 87_300), pts.map { it.arr })
        assertEquals(listOf(true, true, false, true), pts.map { it.stop })
        assertEquals(listOf(0, 10_000, 20_000, 30_000), pts.map { it.kmM })
    }

    @Test fun calendarWeekdays() {
        val t = train().copy(calendars = listOf(CalendarRule("20261213", "20271211", 31, true))) // Mon–Fri
        assertTrue(t.runsOn(LocalDate.of(2026, 12, 14)))   // Monday
        assertTrue(!t.runsOn(LocalDate.of(2026, 12, 19)))  // Saturday
        assertTrue(!t.runsOn(LocalDate.of(2026, 12, 11)))  // before validity
    }

    @Test fun overnightServiceDateIsYesterday() {
        val t0 = 22 * 3600
        val t = train().let { tr ->
            tr.copy(points = tr.points.mapIndexed { i, p -> p.copy(arr = t0 + i * 3 * 3600, dep = t0 + i * 3 * 3600) },
                validFrom = "20260101")
        }
        // 02:00 on the 12th: the train that left on the 11th at 22:00 is running.
        val now = serviceEpochSec(LocalDate.of(2026, 12, 12), 2 * 3600) * 1000
        assertEquals(LocalDate.of(2026, 12, 11), TripEngine.pickServiceDate(t, now, LocalDate.of(2026, 12, 12)))
    }
}
