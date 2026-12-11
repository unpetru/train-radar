package ro.trainradar.tracking

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import ro.trainradar.engine.Phase
import ro.trainradar.engine.TripState

class AlertLogicTest {

    private val now = 1_800_000_000_000L
    private val nowSec = now / 1000

    private fun trip(
        phase: Phase = Phase.RUNNING,
        delaySec: Int? = 0,
        destInSec: Long = 3600,
        destDistM: Double = 60_000.0,
        nextStopDistM: Double? = 20_000.0,
        gps: Boolean = true,
    ) = TripState(
        phase = phase, alongM = 100_000.0, offRouteM = if (gps) 20.0 else null, speedKmh = 90,
        delaySec = delaySec, nextStopIndex = 3, nextStopDistM = nextStopDistM,
        nextStopSchedEpoch = nowSec + 600, nextStopEstEpoch = nowSec + 600,
        destIndex = 9, destSchedEpoch = nowSec + destInSec, destEstEpoch = nowSec + destInSec,
        destDistM = destDistM, routeLat = 45.0, routeLon = 25.0, lastFixMs = now, accuracyM = 5f,
    )

    private val settings = AppSettings(alarmMinutes = 10, delayAlertMin = 10, batterySaver = true)

    @Test fun wakeUpFiresOnceWithinWindow() {
        val m = AlertMemory()
        assertTrue(AlertLogic.evaluate(trip(destInSec = 20 * 60), now, settings, m).isEmpty())
        val e = AlertLogic.evaluate(trip(destInSec = 9 * 60), now, settings, m)
        assertEquals(listOf(AlertEvent.WakeUp(9, 60_000.0)), e)
        assertTrue(AlertLogic.evaluate(trip(destInSec = 5 * 60), now, settings, m).isEmpty())
    }

    @Test fun wakeUpByDistanceEvenIfClockSaysLater() {
        val m = AlertMemory()
        val e = AlertLogic.evaluate(trip(destInSec = 40 * 60, destDistM = 1_500.0), now, settings, m)
        assertTrue(e.single() is AlertEvent.WakeUp)
    }

    @Test fun wakeUpOff() {
        val m = AlertMemory()
        assertTrue(AlertLogic.evaluate(trip(destInSec = 60), now, settings.copy(alarmMinutes = 0), m).isEmpty())
    }

    @Test fun delayAlertsInFiveMinuteSteps() {
        val m = AlertMemory()
        assertTrue(AlertLogic.evaluate(trip(delaySec = 9 * 60), now, settings, m).isEmpty())
        assertEquals(AlertEvent.DelayUp(11, nowSec + 3600), AlertLogic.evaluate(trip(delaySec = 11 * 60), now, settings, m).single())
        assertTrue(AlertLogic.evaluate(trip(delaySec = 14 * 60), now, settings, m).isEmpty())
        assertEquals(AlertEvent.DelayUp(16, nowSec + 3600), AlertLogic.evaluate(trip(delaySec = 16 * 60), now, settings, m).single())
        // Recovered well below the threshold, then late again → alert again.
        assertTrue(AlertLogic.evaluate(trip(delaySec = 3 * 60), now, settings, m).isEmpty())
        assertEquals(1, AlertLogic.evaluate(trip(delaySec = 12 * 60), now, settings, m).size)
    }

    @Test fun noDelayAlertWithoutGpsMeasurement() {
        val m = AlertMemory()
        assertTrue(AlertLogic.evaluate(trip(phase = Phase.WAITING_GPS, delaySec = 30 * 60), now, settings, m).isEmpty())
    }

    @Test fun autoStopTenMinutesAfterArrival() {
        val m = AlertMemory()
        val arrived = trip(phase = Phase.ARRIVED, destInSec = -60, destDistM = 0.0)
        assertTrue(AlertLogic.evaluate(arrived, now, settings, m).none { it is AlertEvent.AutoStop })
        assertTrue(AlertLogic.evaluate(arrived, now + 9 * 60_000, settings, m).none { it is AlertEvent.AutoStop })
        assertTrue(AlertLogic.evaluate(arrived, now + 10 * 60_000, settings, m).any { it is AlertEvent.AutoStop })
    }

    @Test fun contactToldOnceAfterLeavingPenultimateStop() {
        val m = AlertMemory()
        val s = settings.copy(alarmMinutes = 0, trainAutoSend = true, contactPhone = "0722123456")
        // alongM is 100 km; penultimate stop at 99.8 km → still in the station.
        assertTrue(AlertLogic.evaluate(trip(), now, s, m, null, 7 to 99_800, 160_000).isEmpty())
        // Penultimate stop at 99.5 km → the train has left it.
        assertEquals(listOf(AlertEvent.TellContact(7)), AlertLogic.evaluate(trip(), now, s, m, null, 7 to 99_500, 160_000))
        assertTrue(AlertLogic.evaluate(trip(), now, s, m, null, 7 to 99_500, 160_000).isEmpty())
    }

    @Test fun contactNotToldWhenOffOrNoContact() {
        val on = settings.copy(alarmMinutes = 0, trainAutoSend = true, contactPhone = "0722123456")
        assertTrue(AlertLogic.evaluate(trip(), now, on.copy(trainAutoSend = false), AlertMemory(), null, 7 to 50_000, 160_000).isEmpty())
        assertTrue(AlertLogic.evaluate(trip(), now, on.copy(contactPhone = null), AlertMemory(), null, 7 to 50_000, 160_000).isEmpty())
        assertTrue(AlertLogic.evaluate(trip(phase = Phase.WAITING_GPS), now, on, AlertMemory(), null, 7 to 50_000, 160_000).isEmpty())
        // Already at the destination: too late to announce.
        assertTrue(AlertLogic.evaluate(trip(), now, on, AlertMemory(), null, 7 to 50_000, 100_100).isEmpty())
    }

    @Test fun phoneNumbersForWhatsApp() {
        assertEquals("40722123456", ContactMessenger.international("0722 123 456"))
        assertEquals("40722123456", ContactMessenger.international("+40 722-123-456"))
        assertEquals("4915112345678", ContactMessenger.international("0049 151 12345678"))
        assertEquals(null, ContactMessenger.international("112"))
    }

    @Test fun smsSplitting() {
        assertEquals(1, ContactMessenger.smsParts("a".repeat(160)).size)
        assertEquals(2, ContactMessenger.smsParts("a".repeat(161)).size)
        assertEquals(1, ContactMessenger.smsParts("ș".repeat(70)).size)
        assertEquals(listOf(67, 67, 6), ContactMessenger.smsParts("ș".repeat(140)).map { it.length })
    }

    @Test fun gpsIntervalAdapts() {
        assertEquals(15_000L, AlertLogic.gpsIntervalMs(trip(), batterySaver = true))
        assertEquals(2_000L, AlertLogic.gpsIntervalMs(trip(), batterySaver = false))
        assertEquals(2_000L, AlertLogic.gpsIntervalMs(trip(nextStopDistM = 5_000.0), batterySaver = true))
        assertEquals(2_000L, AlertLogic.gpsIntervalMs(trip(phase = Phase.AT_STATION), batterySaver = true))
        assertEquals(15_000L, AlertLogic.gpsIntervalMs(trip(phase = Phase.ARRIVED), batterySaver = true))
        assertEquals(2_000L, AlertLogic.gpsIntervalMs(trip(phase = Phase.ARRIVED), batterySaver = false))
    }
}
