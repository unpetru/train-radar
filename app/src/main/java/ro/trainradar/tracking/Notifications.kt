package ro.trainradar.tracking

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import ro.trainradar.Format
import ro.trainradar.L
import ro.trainradar.MainActivity
import ro.trainradar.R
import ro.trainradar.engine.Phase
import kotlin.math.max

object Notifications {
    const val CH_TRIP = "trip"
    const val CH_ALARM = "alarm"
    const val CH_ALERTS = "alerts"

    const val ID_TRIP = 1
    const val ID_ALARM = 2
    const val ID_DELAY = 3
    const val ID_CONN = 4
    const val ID_CONTACT = 5
    const val ID_CAR = 6

    private const val BLUE = 0xFF1B5E9E.toInt()

    fun createChannels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_TRIP, L.s(R.string.ch_trip), NotificationManager.IMPORTANCE_LOW).apply {
                description = L.s(R.string.ch_trip_desc)
                setShowBadge(false)
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_ALARM, L.s(R.string.ch_alarm), NotificationManager.IMPORTANCE_HIGH).apply {
                description = L.s(R.string.ch_alarm_desc)
                setSound(
                    RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 800, 400, 800, 400, 800)
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_ALERTS, L.s(R.string.ch_alerts), NotificationManager.IMPORTANCE_HIGH).apply {
                description = L.s(R.string.ch_alerts_desc)
            }
        )
    }

    private fun openApp(ctx: Context): PendingIntent = PendingIntent.getActivity(
        ctx, 0,
        Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun serviceAction(ctx: Context, action: String, req: Int): PendingIntent = PendingIntent.getService(
        ctx, req,
        Intent(ctx, TrackingService::class.java).setAction(action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** Texts shared by the live notification and the widget. */
    data class Summary(val title: String, val text: String, val chip: String, val big: String)

    fun summarize(t: Tracking, nowMs: Long = System.currentTimeMillis()): Summary {
        val trip = t.trip
        val dest = t.train.points[t.destIndex]
        val delay = Format.delay(trip.delaySec)
        val late = (trip.delaySec ?: 0) >= 120
        val next = trip.nextStopIndex?.let { t.train.points[it] }
        val title = when {
            trip.phase == Phase.ARRIVED -> L.s(R.string.notif_arrived, dest.name)
            next != null -> "${next.name} · ${Format.km(trip.nextStopDistM)} · ${Format.time(trip.nextStopEstEpoch)}"
            else -> "${t.train.title} → ${dest.name}"
        }
        val etaText = if (late) L.s(R.string.notif_eta_official, Format.time(trip.destEstEpoch), Format.time(trip.destSchedEpoch))
        else Format.time(trip.destEstEpoch)
        val text = "${t.train.title} · $delay · ${dest.name} $etaText"
        val left = max(0L, trip.destEstEpoch - nowMs / 1000)
        val big = buildString {
            append(L.s(R.string.notif_arrival, dest.name, etaText)).append('\n')
            append(L.s(R.string.remaining, Format.km(trip.destDistM), Format.duration(left)))
            trip.speedKmh?.let { append(" · $it km/h") }
            t.weatherDest?.let { w -> append('\n').append(L.s(R.string.notif_dest_weather, Format.temp(w.tempC))) }
            t.official?.takeIf { it.realTime }?.nextDelaySec?.let { d ->
                append('\n').append(L.s(R.string.notif_official_delay, Format.delay(d.toInt())))
            }
            t.connection?.let { c ->
                val margin = t.connectionMarginSec ?: 0
                append('\n').append(L.s(R.string.notif_conn, c.title, Format.time(c.depEpoch)))
                append(if (margin >= 0) L.s(R.string.notif_conn_spare, (margin / 60).toInt()) else L.s(R.string.notif_conn_lost, (-margin / 60).toInt()))
            }
        }
        return Summary(title, text, Format.time(trip.destEstEpoch), big)
    }

    fun buildTrip(ctx: Context, t: Tracking): Notification {
        val s = summarize(t)
        val b = Notification.Builder(ctx, CH_TRIP)
            .setSmallIcon(R.drawable.ic_stat_train)
            .setContentTitle(s.title)
            .setContentText(s.text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_NAVIGATION)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setColor(BLUE)
            .setContentIntent(openApp(ctx))
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(ctx, R.drawable.ic_stat_train), L.s(R.string.share_arrival),
                    PendingIntent.getActivity(
                        ctx, 3, Share.chooser(ctx, t),
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                    ),
                ).build()
            )
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(ctx, R.drawable.ic_stat_train), L.s(R.string.stop),
                    serviceAction(ctx, TrackingService.ACTION_STOP, 1),
                ).build()
            )

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
            // Android 16 Live Update: shown as a chip in the status bar, on the lock screen
            // and (on One UI 8+) in Samsung's Now Bar.
            b.setStyle(progressStyle(ctx, t))
            b.setRequestPromotedOngoing(true)
            b.setShortCriticalText(s.chip)
        } else {
            b.setStyle(Notification.BigTextStyle().bigText("${s.text}\n${s.big}"))
        }
        return b.build()
    }

    private fun progressStyle(ctx: Context, t: Tracking): Notification.Style {
        val pts = t.train.points
        val destUnits = max(1, pts[t.destIndex].kmM / 100) // 100 m units
        val along = (t.trip.alongM / 100).toInt().coerceIn(0, destUnits)
        val upcoming = (1 until t.destIndex)
            .filter { pts[it].stop && pts[it].kmM / 100 in (along + 1) until destUnits }
            .take(12)
        return Notification.ProgressStyle()
            .setStyledByProgress(true)
            .setProgressSegments(listOf(Notification.ProgressStyle.Segment(destUnits).setColor(BLUE)))
            .setProgressPoints(upcoming.map { Notification.ProgressStyle.Point(pts[it].kmM / 100).setColor(Color.WHITE) })
            .setProgress(along)
            .setProgressTrackerIcon(Icon.createWithResource(ctx, R.drawable.ic_stat_train))
    }

    fun showWakeUp(ctx: Context, t: Tracking, e: AlertEvent.WakeUp) {
        val dest = t.train.points[t.destIndex]
        val n = Notification.Builder(ctx, CH_ALARM)
            .setSmallIcon(R.drawable.ic_stat_train)
            .setContentTitle(L.s(R.string.notif_wake_title, dest.name))
            .setContentText(L.s(R.string.notif_wake_text, e.minutesLeft, Format.km(e.distM), Format.time(t.trip.destEstEpoch)))
            .setCategory(Notification.CATEGORY_ALARM)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setColor(BLUE)
            .setAutoCancel(true)
            .setContentIntent(openApp(ctx))
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(ctx, R.drawable.ic_stat_train), L.s(R.string.got_it),
                    serviceAction(ctx, TrackingService.ACTION_DISMISS_ALARM, 2),
                ).build()
            )
            .build()
        // Ring until acknowledged.
        n.flags = n.flags or Notification.FLAG_INSISTENT
        ctx.getSystemService(NotificationManager::class.java).notify(ID_ALARM, n)
    }

    fun showDelay(ctx: Context, t: Tracking, e: AlertEvent.DelayUp) {
        val dest = t.train.points[t.destIndex]
        val n = Notification.Builder(ctx, CH_ALERTS)
            .setSmallIcon(R.drawable.ic_stat_train)
            .setContentTitle(L.s(R.string.notif_delay_title, t.train.title, e.delayMin))
            .setContentText(L.s(R.string.notif_delay_text, dest.name, Format.time(e.destEstEpoch), Format.time(t.trip.destSchedEpoch)))
            .setCategory(Notification.CATEGORY_STATUS)
            .setColor(BLUE)
            .setAutoCancel(true)
            .setContentIntent(openApp(ctx))
            .build()
        ctx.getSystemService(NotificationManager::class.java).notify(ID_DELAY, n)
    }

    fun showConnection(ctx: Context, t: Tracking, e: AlertEvent.ConnectionRisk) {
        val c = t.connection ?: return
        val title = when (e.risk) {
            ConnectionRisk.MISSED -> L.s(R.string.notif_conn_missed, c.title)
            else -> L.s(R.string.notif_conn_tight, c.title)
        }
        val margin = e.marginSec / 60
        val n = Notification.Builder(ctx, CH_ALERTS)
            .setSmallIcon(R.drawable.ic_stat_train)
            .setContentTitle(title)
            .setContentText(
                L.s(R.string.notif_conn_text, c.station, Format.time(t.trip.destEstEpoch), c.title, Format.time(c.depEpoch)) + " " +
                    (if (margin >= 0) L.s(R.string.notif_conn_text_spare, margin.toInt()) else L.s(R.string.notif_conn_text_late, (-margin).toInt()))
            )
            .setCategory(Notification.CATEGORY_STATUS)
            .setColor(BLUE)
            .setAutoCancel(true)
            .setContentIntent(openApp(ctx))
            .build()
        ctx.getSystemService(NotificationManager::class.java).notify(ID_CONN, n)
    }

    fun cancelAlarm(ctx: Context) = ctx.getSystemService(NotificationManager::class.java).cancel(ID_ALARM)
}
