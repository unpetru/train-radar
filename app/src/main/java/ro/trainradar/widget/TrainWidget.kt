package ro.trainradar.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.widget.RemoteViews
import ro.trainradar.Format
import ro.trainradar.L
import ro.trainradar.MainActivity
import ro.trainradar.R
import ro.trainradar.engine.Phase
import ro.trainradar.tracking.TripTracker
import ro.trainradar.tracking.Tracking

/** Home-screen widget: the current train, next stop, delay and arrival. */
class TrainWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val views = render(context, TripTracker.state.value)
        ids.forEach { manager.updateAppWidget(it, views) }
    }

    companion object {
        fun updateAll(context: Context, t: Tracking?) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, TrainWidget::class.java))
            if (ids.isEmpty()) return
            val views = render(context, t)
            ids.forEach { manager.updateAppWidget(it, views) }
        }

        private fun render(context: Context, t: Tracking?): RemoteViews {
            val v = RemoteViews(context.packageName, R.layout.widget_train)
            val open = PendingIntent.getActivity(
                context, 10, Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            v.setOnClickPendingIntent(R.id.widget_root, open)

            if (t == null) {
                v.setTextViewText(R.id.w_title, "Train Radar")
                v.setTextViewText(R.id.w_next, L.s(R.string.widget_none))
                v.setTextViewText(R.id.w_delay, "")
                v.setTextViewText(R.id.w_arrival, L.s(R.string.widget_tap))
                return v
            }
            val trip = t.trip
            val dest = t.train.points[t.destIndex]
            v.setTextViewText(R.id.w_title, "${t.train.title} → ${dest.name}")
            val next = trip.nextStopIndex?.let { t.train.points[it] }
            v.setTextViewText(
                R.id.w_next,
                when {
                    trip.phase == Phase.ARRIVED -> L.s(R.string.status_arrived)
                    next != null -> L.s(R.string.widget_next, next.name, Format.km(trip.nextStopDistM), Format.time(trip.nextStopEstEpoch))
                    else -> "—"
                },
            )
            val d = trip.delaySec
            v.setTextViewText(R.id.w_delay, Format.delay(d))
            v.setTextColor(
                R.id.w_delay,
                when {
                    d == null -> Color.WHITE
                    d < 120 -> Color.parseColor("#81C784")
                    d < 600 -> Color.parseColor("#FFB74D")
                    else -> Color.parseColor("#E57373")
                },
            )
            val temp = t.weatherDest?.let { " · ${Format.temp(it.tempC)}" } ?: ""
            v.setTextViewText(
                R.id.w_arrival,
                L.s(R.string.widget_arrival, Format.time(trip.destEstEpoch), Format.time(trip.destSchedEpoch), temp),
            )
            return v
        }
    }
}
