package ro.trainradar.car

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.IBinder
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import ro.trainradar.Format
import ro.trainradar.L
import ro.trainradar.MainActivity
import ro.trainradar.R
import ro.trainradar.engine.Fix
import ro.trainradar.location.LocationClient
import ro.trainradar.tracking.AppSettings
import ro.trainradar.tracking.ContactMessenger
import ro.trainradar.tracking.Notifications
import kotlin.math.roundToInt

/**
 * Foreground service (type "location") for a car trip: follows me, keeps the arrival time up to date
 * and messages my contact the chosen number of minutes before I arrive.
 */
class CarService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var started = false
    private var lastNotifyMs = 0L
    private var routing = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopTrip()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_SEND_NOW) {
            sendNow()
            if (!started) stopSelf()
            return START_NOT_STICKY
        }
        if (started) return START_NOT_STICKY
        started = true
        Notifications.createChannels(this)
        if (!CarTracker.isActive) {
            val saved = CarTracker.saved(this)
            if (saved == null) {
                stopSelf()
                return START_NOT_STICKY
            }
            CarTracker.begin(saved.first)
            CarTracker.update { it.copy(startedAtMs = saved.second, sent = CarTracker.sentResult(this)) }
        }
        try {
            startForeground(Notifications.ID_CAR, build(CarTracker.state.value!!), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        } catch (e: Exception) {
            Log.w(TAG, "startForeground failed", e)
            stopSelf()
            return START_NOT_STICKY
        }
        CarTracker.update { it.copy(serviceRunning = true) }
        scope.launch {
            val location = LocationClient(this@CarService)
            var gpsJob: Job? = null
            var interval = 0L
            // Every 15 s: GPS rate (slower far from arrival, to save battery), the message and the notification,
            // so the time left keeps moving and the message still goes out when GPS is silent.
            while (isActive) {
                val t = CarTracker.state.value ?: break
                val nowMs = System.currentTimeMillis()
                if (t.arrived && nowMs - (t.arrivedAtMs ?: nowMs) > AUTO_STOP_MS) {
                    stopTrip()
                    break
                }
                val want = CarLogic.gpsIntervalMs(t, nowMs / 1000, AppSettings.get(this@CarService).carNotifyMin)
                if (want != interval || gpsJob?.isActive != true) {
                    interval = want
                    gpsJob?.cancel()
                    gpsJob = launch {
                        try {
                            location.fixes(want).collect { onFix(it) }
                        } catch (e: SecurityException) {
                            Log.w(TAG, "no location permission", e)
                        }
                    }
                }
                maybeSend(nowMs)
                refreshNotification(force = true)
                delay(15_000)
            }
        }
        return START_NOT_STICKY
    }

    private fun onFix(f: Fix) {
        if (f.accuracyM > 100) return
        val nowMs = System.currentTimeMillis()
        val t = CarTracker.state.value ?: return
        val est = CarLogic.estimate(f.lat, f.lon, t.dest, t.fix, nowMs / 1000)
        val arrived = t.arrived || CarLogic.arrived(f.lat, f.lon, t.dest)
        CarTracker.update {
            it.copy(
                myLat = f.lat, myLon = f.lon,
                speedKmh = f.speedMps?.let { s -> (s * 3.6).roundToInt() },
                remainingM = if (arrived) 0.0 else est.remainingM,
                etaEpoch = if (arrived) (it.etaEpoch ?: nowMs / 1000) else est.etaEpoch,
                arrived = arrived,
                arrivedAtMs = if (arrived) (it.arrivedAtMs ?: nowMs) else null,
            )
        }
        if (!arrived && !routing && isOnline() && CarLogic.needsRoute(t.fix, t.routedAtMs, nowMs)) fetchRoute(f.lat, f.lon)
        maybeSend(nowMs)
        refreshNotification()
    }

    /** Messages the contact once, when the arrival gets within the chosen number of minutes. */
    private fun maybeSend(nowMs: Long) {
        val s = AppSettings.get(this)
        val cur = CarTracker.state.value ?: return
        // Only once a real route is known (or offline for good), so the first guess does not fire too early.
        val etaKnown = cur.fix != null || nowMs - cur.startedAtMs > 2 * 60_000
        if (s.hasContact && etaKnown && cur.etaEpoch != null &&
            CarLogic.shouldNotify(cur.etaEpoch, nowMs / 1000, s.carNotifyMin, cur.sent != null || CarTracker.wasSent(this))
        ) sendNow()
    }

    private fun fetchRoute(lat: Double, lon: Double) {
        routing = true
        CarTracker.update { it.copy(routedAtMs = System.currentTimeMillis()) }
        scope.launch {
            val dest = CarTracker.state.value?.dest
            if (dest != null) {
                runCatching { CarRepository.route(lat, lon, dest.lat, dest.lon) }
                    .onSuccess { r ->
                        if (r != null) {
                            val fix = CarLogic.fixOf(lat, lon, dest, r)
                            val firstRoute = CarTracker.state.value?.route.isNullOrEmpty()
                            CarTracker.update { it.copy(route = r.points, fix = fix) }
                            if (firstRoute) runCatching {
                                ro.trainradar.map.OfflineMaps.downloadLine(this@CarService, "car-${dest.lat}-${dest.lon}", r.points) {}
                            }
                        }
                    }
                    .onFailure { Log.w(TAG, "route failed", it) }
            }
            routing = false
        }
    }

    private fun sendNow() {
        val t = CarTracker.state.value ?: return
        val eta = t.etaEpoch ?: return
        val text = ContactMessenger.carText(t.dest.name, eta, t.remainingM, System.currentTimeMillis() / 1000)
        val r = ContactMessenger.send(this, AppSettings.get(this), text)
        if (r == ContactMessenger.Result.SMS_SENT || r == ContactMessenger.Result.WHATSAPP_READY) CarTracker.markSent(this, r)
        CarTracker.update { it.copy(sent = r) }
    }

    private fun refreshNotification(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastNotifyMs < 5_000) return
        lastNotifyMs = now
        val t = CarTracker.state.value ?: return
        getSystemService(NotificationManager::class.java).notify(Notifications.ID_CAR, build(t))
    }

    private fun build(t: CarTrip): Notification {
        val open = PendingIntent.getActivity(
            this, 50, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this, 51, Intent(this, CarService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val now = System.currentTimeMillis() / 1000
        val title = when {
            t.arrived -> L.s(R.string.car_arrived, t.dest.name)
            t.etaEpoch != null -> L.s(R.string.car_notif_title, t.dest.name, Format.time(t.etaEpoch))
            else -> L.s(R.string.car_notif_waiting, t.dest.name)
        }
        val text = if (t.etaEpoch == null || t.arrived) "" else listOfNotNull(
            Format.km(t.remainingM),
            Format.duration(t.etaEpoch - now),
            t.speedKmh?.let { "$it km/h" },
        ).joinToString(" · ")
        val b = Notification.Builder(this, Notifications.CH_TRIP)
            .setSmallIcon(R.drawable.ic_stat_train)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_NAVIGATION)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, L.s(R.string.stop), stop).build())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA && t.etaEpoch != null && !t.arrived) {
            b.setRequestPromotedOngoing(true)
            b.setShortCriticalText(Format.time(t.etaEpoch))
        }
        return b.build()
    }

    private fun isOnline(): Boolean {
        val cm = getSystemService(ConnectivityManager::class.java)
        return cm.getNetworkCapabilities(cm.activeNetwork)
            ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
    }

    private fun stopTrip() {
        CarTracker.end()
        CarTracker.clear(this)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        CarTracker.update { it.copy(serviceRunning = false) }
        super.onDestroy()
    }

    companion object {
        private const val TAG = "CarService"
        private const val AUTO_STOP_MS = 5 * 60_000L
        const val ACTION_STOP = "ro.trainradar.CAR_STOP"
        const val ACTION_SEND_NOW = "ro.trainradar.CAR_SEND_NOW"

        fun start(ctx: Context) {
            ctx.startForegroundService(Intent(ctx, CarService::class.java))
        }

        fun stop(ctx: Context) {
            ctx.startService(Intent(ctx, CarService::class.java).setAction(ACTION_STOP))
        }

        fun sendNow(ctx: Context) {
            ctx.startService(Intent(ctx, CarService::class.java).setAction(ACTION_SEND_NOW))
        }
    }
}
