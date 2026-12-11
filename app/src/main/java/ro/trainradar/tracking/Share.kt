package ro.trainradar.tracking

import android.content.Context
import android.content.Intent
import ro.trainradar.Format
import ro.trainradar.engine.Phase
import java.util.Locale

/** "I'm on IR 1836, arriving 22:09" message for family or whoever is waiting. */
object Share {

    fun text(t: Tracking): String {
        val trip = t.trip
        val dest = t.train.points[t.destIndex]
        val late = trip.delaySec ?: 0
        return buildString {
            if (trip.phase == Phase.ARRIVED) {
                append("Am ajuns la ${dest.name} cu ${t.train.title}.")
            } else {
                append("Sunt în ${t.train.title} spre ${dest.name}. ")
                append("Ajung estimat la ${Format.time(trip.destEstEpoch)}")
                if (late >= 120) append(" (întârziere ${Format.delay(late)}, oficial ${Format.time(trip.destSchedEpoch)})")
                append(". ")
                append("Mai am ${Format.km(trip.destDistM)}.")
                trip.nextStopIndex?.let { append(" Urmează ${t.train.points[it].name}.") }
            }
            val lat = t.myLat ?: trip.routeLat
            val lon = t.myLon ?: trip.routeLon
            if (lat != null && lon != null) {
                append("\nPoziție: https://www.openstreetmap.org/?mlat=%.5f&mlon=%.5f#map=12/%.5f/%.5f"
                    .format(Locale.US, lat, lon, lat, lon))
            }
        }
    }

    fun chooser(context: Context, t: Tracking): Intent {
        val send = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, text(t))
        return Intent.createChooser(send, "Trimite ora sosirii")
    }
}
