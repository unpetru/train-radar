package ro.trainradar.tracking

import android.content.Context
import android.content.Intent
import ro.trainradar.Format
import ro.trainradar.L
import ro.trainradar.R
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
                append(L.s(R.string.share_arrived, dest.name, t.train.title))
            } else {
                append(L.s(R.string.share_on_train, t.train.title, dest.name)).append(' ')
                append(L.s(R.string.share_eta, Format.time(trip.destEstEpoch)))
                if (late >= 120) append(' ').append(L.s(R.string.share_late, Format.delay(late), Format.time(trip.destSchedEpoch)))
                append(". ")
                append(L.s(R.string.share_left, Format.km(trip.destDistM)))
                trip.nextStopIndex?.let { append(' ').append(L.s(R.string.share_next, t.train.points[it].name)) }
            }
            val lat = t.myLat ?: trip.routeLat
            val lon = t.myLon ?: trip.routeLon
            if (lat != null && lon != null) {
                append('\n').append(L.s(R.string.share_position))
                append(" https://www.openstreetmap.org/?mlat=%.5f&mlon=%.5f#map=12/%.5f/%.5f"
                    .format(Locale.US, lat, lon, lat, lon))
            }
        }
    }

    fun chooser(context: Context, t: Tracking): Intent {
        val send = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, text(t))
        return Intent.createChooser(send, L.s(R.string.share_chooser))
    }
}
