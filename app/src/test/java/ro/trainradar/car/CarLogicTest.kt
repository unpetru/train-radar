package ro.trainradar.car

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ro.trainradar.data.TransitousParse

class CarLogicTest {
    private val dest = CarPlace("Cluj", "", 46.7712, 23.5899)
    private val now = 1_800_000_000L

    @Test fun parsesPhotonResults() {
        val j = Json.parseToJsonElement(
            """{"features":[
              {"geometry":{"coordinates":[26.1008,44.4329]},"properties":{"name":"Hilton","street":"Strada Doamnei","housenumber":"12","city":"Bucharest","country":"Romania"}},
              {"geometry":{"coordinates":[26.1,44.43]},"properties":{"street":"Strada Doamnei","housenumber":"12","city":"Bucharest","country":"Romania"}},
              {"geometry":{"coordinates":[26.1,44.43]},"properties":{}}
            ]}"""
        )
        val p = CarLogic.places(j)
        assertEquals(2, p.size)
        assertEquals("Hilton", p[0].name)
        assertEquals("Strada Doamnei 12, Bucharest, Romania", p[0].detail)
        assertEquals("Strada Doamnei 12", p[1].name)
        assertEquals(44.4329, p[0].lat, 1e-9)
    }

    @Test fun parsesOsrmRoute() {
        val j = Json.parseToJsonElement("""{"code":"Ok","routes":[{"geometry":"_c`|@_c`|@_ibE_ibE","distance":436000.5,"duration":22380.2}]}""")
        val r = CarLogic.route(j)
        assertNotNull(r)
        assertEquals(436000.5, r!!.distM, 0.01)
        assertEquals(22380L, r.durSec)
        assertEquals(2, r.points.size)
        assertEquals(null, CarLogic.route(Json.parseToJsonElement("""{"code":"NoRoute"}""")))
    }

    @Test fun etaScalesWithDistanceLeft() {
        // Route from Bucharest: 436 km, 6 h 13 min.
        val fix = CarLogic.fixOf(44.4268, 26.1025, dest, CarRoute(emptyList(), 436_000.0, 22_380))
        val start = CarLogic.estimate(44.4268, 26.1025, dest, fix, now)
        assertEquals(436_000.0, start.remainingM, 1.0)
        assertEquals(now + 22_380, start.etaEpoch)
        // Half way along the straight line → about half the time left.
        val midLat = (44.4268 + dest.lat) / 2
        val midLon = (26.1025 + dest.lon) / 2
        val mid = CarLogic.estimate(midLat, midLon, dest, fix, now)
        assertEquals(11_190.0, (mid.etaEpoch - now).toDouble(), 600.0)
    }

    @Test fun etaWithoutRouteUsesDefaults() {
        val e = CarLogic.estimate(46.7712, 23.4899, dest, null, now) // ~7.6 km west
        val straight = TransitousParse.haversine(46.7712 to 23.4899, dest.lat to dest.lon)
        assertEquals(straight * 1.3, e.remainingM, 1.0)
        assertTrue(e.etaEpoch - now in 500..700)
    }

    @Test fun notifiesOnceInsideWindow() {
        assertFalse(CarLogic.shouldNotify(now + 20 * 60, now, 15, false))
        assertTrue(CarLogic.shouldNotify(now + 14 * 60, now, 15, false))
        assertFalse(CarLogic.shouldNotify(now + 14 * 60, now, 15, true))
    }

    @Test fun gpsSlowsDownOnlyFarFromArrival() {
        val fix = RouteFix(0.0, 0.0, 100_000.0, 3_600, 1.2)
        val far = CarTrip(dest, 0, fix = fix, remainingM = 80_000.0, etaEpoch = now + 3_000)
        assertEquals(CarLogic.GPS_SLOW_MS, CarLogic.gpsIntervalMs(far, now, 15))
        // No route yet, last 5 km, or the message due within 5 minutes: fast.
        assertEquals(CarLogic.GPS_FAST_MS, CarLogic.gpsIntervalMs(far.copy(fix = null), now, 15))
        assertEquals(CarLogic.GPS_FAST_MS, CarLogic.gpsIntervalMs(far.copy(remainingM = 4_000.0), now, 15))
        assertEquals(CarLogic.GPS_FAST_MS, CarLogic.gpsIntervalMs(far.copy(etaEpoch = now + 18 * 60), now, 15))
        // Message already sent: slow again until the last 5 km.
        val sent = far.copy(etaEpoch = now + 18 * 60, sent = ro.trainradar.tracking.ContactMessenger.Result.SMS_SENT)
        assertEquals(CarLogic.GPS_SLOW_MS, CarLogic.gpsIntervalMs(sent, now, 15))
    }

    @Test fun arrivalAndRerouting() {
        assertTrue(CarLogic.arrived(46.7713, 23.5900, dest))
        assertFalse(CarLogic.arrived(46.78, 23.59, dest))
        assertTrue(CarLogic.needsRoute(null, 0, 40_000))
        assertFalse(CarLogic.needsRoute(null, 20_000, 40_000))
        val fix = RouteFix(0.0, 0.0, 1.0, 1, 1.0)
        assertFalse(CarLogic.needsRoute(fix, 0, 4 * 60_000))
        assertTrue(CarLogic.needsRoute(fix, 0, 6 * 60_000))
    }
}
