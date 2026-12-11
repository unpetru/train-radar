package ro.trainradar.tracking

import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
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
import ro.trainradar.data.TimetableRepository
import ro.trainradar.data.TransitousRepository
import ro.trainradar.data.WeatherRepository
import ro.trainradar.engine.Phase
import ro.trainradar.location.LocationClient
import ro.trainradar.widget.TrainWidget
import kotlin.math.cos
import kotlin.math.hypot

/**
 * Foreground service (type "location") that follows the train with the screen off:
 * GPS, the live notification, wake-up alarm, delay alerts, weather and the widget.
 */
class TrackingService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var started = false
    private var gpsJob: Job? = null
    private var gpsIntervalMs = 0L
    private var memory = AlertMemory()
    /** Which trip [memory] belongs to: a new train or destination starts with a clean slate. */
    private var memoryKey = ""
    private var lastNotifyMs = 0L
    private var lastNotifyKey = ""
    private var lastWidgetMs = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopTracking()
                return START_NOT_STICKY
            }
            ACTION_DISMISS_ALARM -> {
                Notifications.cancelAlarm(this)
                if (!started) stopSelf()
                return START_NOT_STICKY
            }
        }
        if (started) return START_NOT_STICKY
        started = true
        Notifications.createChannels(this)

        val t = TripTracker.state.value
        val first = if (t != null) Notifications.buildTrip(this, t)
        else android.app.Notification.Builder(this, Notifications.CH_TRIP)
            .setSmallIcon(ro.trainradar.R.drawable.ic_stat_train)
            .setContentTitle(ro.trainradar.L.s(ro.trainradar.R.string.notif_starting))
            .build()
        try {
            startForeground(Notifications.ID_TRIP, first, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        } catch (e: Exception) {
            // No location permission, or started from the background: give up quietly.
            Log.w(TAG, "startForeground failed", e)
            stopSelf()
            return START_NOT_STICKY
        }
        scope.launch {
            if (!ensureTracker()) {
                stopTracking()
                return@launch
            }
            TripTracker.setService(true)
            launch { gpsSupervisor() }
            launch { clockTicker() }
            launch { weatherLoop() }
            launch { officialLoop() }
            TripTracker.state.collect { onTrackingChanged(it) }
        }
        return START_NOT_STICKY
    }

    /** Loads the saved trip if the app was closed and the service restarted. */
    private suspend fun ensureTracker(): Boolean {
        if (TripTracker.isActive) return true
        val s = Session.load(this) ?: return false
        val repo = TimetableRepository(this)
        val train = Session.loadTrain(this, s) ?: return false
        val weather = WeatherRepository(this)
        val dest = if (s.dest in 1..train.points.lastIndex) s.dest else train.points.lastIndex
        TripTracker.begin(train, s.date, dest, weather.cached("here"), weather.cached("dest"))
        s.connNumber?.let { n ->
            Connections.find(repo, train, s.date, dest, n).onSuccess { TripTracker.setConnection(it) }
        }
        return true
    }

    // ---------- GPS (adaptive) ----------

    private suspend fun gpsSupervisor() {
        val location = LocationClient(this)
        while (scope.isActive) {
            val want = AlertLogic.gpsIntervalMs(TripTracker.state.value?.trip, AppSettings.get(this).batterySaver)
            if (want != gpsIntervalMs || gpsJob?.isActive != true) {
                gpsIntervalMs = want
                gpsJob?.cancel()
                gpsJob = scope.launch {
                    try {
                        location.fixes(want).collect { TripTracker.onFix(it) }
                    } catch (e: SecurityException) {
                        Log.w(TAG, "no location permission", e)
                    }
                }
                TripTracker.setService(true, (want / 1000).toInt())
            }
            delay(10_000)
        }
    }

    private suspend fun clockTicker() {
        while (scope.isActive) {
            TripTracker.tick()
            delay(5_000)
        }
    }

    // ---------- notification, alerts, widget ----------

    private fun onTrackingChanged(t: Tracking?) {
        if (t == null) return
        val now = System.currentTimeMillis()
        val tripKey = "${t.train.number}|${t.serviceDate}|${t.destIndex}"
        if (tripKey != memoryKey) {
            memoryKey = tripKey
            memory = AlertMemory()
        }

        val s = Notifications.summarize(t, now)
        val key = s.title + s.text + (t.trip.alongM / 500).toInt()
        if (key != lastNotifyKey && now - lastNotifyMs > 3_000 || now - lastNotifyMs > 30_000) {
            lastNotifyKey = key
            lastNotifyMs = now
            getSystemService(NotificationManager::class.java).notify(Notifications.ID_TRIP, Notifications.buildTrip(this, t))
        }

        val pen = AlertLogic.penultimateStop(t.train, t.destIndex)?.let { it to t.train.points[it].kmM }
        val settings = AppSettings.get(this)
        if (!memory.contactSent && Session.contactSent(this)) memory.contactSent = true
        for (e in AlertLogic.evaluate(t.trip, now, settings, memory, t.connectionMarginSec, pen, t.train.points[t.destIndex].kmM)) {
            when (e) {
                is AlertEvent.TellContact -> {
                    Session.markContactSent(this)
                    val text = ContactMessenger.trainText(t, t.train.points[e.fromIndex].name, now / 1000)
                    ContactMessenger.send(this, settings, text)
                }
                is AlertEvent.WakeUp -> Notifications.showWakeUp(this, t, e)
                is AlertEvent.DelayUp -> Notifications.showDelay(this, t, e)
                is AlertEvent.ConnectionRisk -> Notifications.showConnection(this, t, e)
                AlertEvent.AutoStop -> {
                    stopTracking()
                    return
                }
            }
        }

        if (now - lastWidgetMs > 30_000 || t.trip.phase == Phase.ARRIVED) {
            lastWidgetMs = now
            TrainWidget.updateAll(this, t)
        }
    }

    // ---------- weather ----------

    private suspend fun weatherLoop() {
        val repo = WeatherRepository(this)
        var hereAt: Pair<Double, Double>? = null
        var destFetchedMs = 0L
        while (scope.isActive) {
            val t = TripTracker.state.value ?: return
            if (isOnline()) {
                val here = if (t.myLat != null && t.myLon != null) t.myLat to t.myLon
                else t.trip.routeLat?.let { la -> t.trip.routeLon?.let { lo -> la to lo } }
                val stale = t.weatherHere == null || System.currentTimeMillis() - t.weatherHere.fetchedAtMs > 10 * 60_000
                val moved = here != null && (hereAt == null || distM(hereAt, here) > 15_000)
                if (here != null && (stale || moved)) {
                    runCatching { repo.fetch(here.first, here.second, "here") }.onSuccess {
                        hereAt = here
                        TripTracker.setWeather(here = it)
                    }
                }
                val dest = t.train.points[t.destIndex]
                if (dest.hasCoords && System.currentTimeMillis() - destFetchedMs > 30 * 60_000) {
                    runCatching { repo.fetch(dest.lat!!, dest.lon!!, "dest") }.onSuccess {
                        destFetchedMs = System.currentTimeMillis()
                        TripTracker.setWeather(dest = it)
                    }
                }
            }
            delay(60_000)
        }
    }

    // ---------- official delay (Transitous real time) ----------

    private suspend fun officialLoop() {
        if (!TransitousRepository.enabled) return
        val repo = TransitousRepository(this)
        var tripId: String? = null
        var searchedForMs = 0L
        var key: String? = null
        while (scope.isActive) {
            val t = TripTracker.state.value ?: return
            val k = t.train.number + t.serviceDate
            if (k != key) { key = k; tripId = t.train.tripId; searchedForMs = 0 }
            var wait = 120_000L
            if (isOnline() && t.trip.phase != Phase.ARRIVED) {
                if (tripId == null && System.currentTimeMillis() - searchedForMs > 15 * 60_000) {
                    searchedForMs = System.currentTimeMillis()
                    tripId = runCatching { repo.findTrip(t.train, t.serviceDate) }
                        .onFailure { Log.w(TAG, "Transitous trip search failed", it) }.getOrNull()
                }
                val id = tripId
                if (id != null) {
                    runCatching { repo.live(id) }
                        .onSuccess { live ->
                            val cur = TripTracker.state.value ?: return
                            TripTracker.setOfficial(Official.compute(cur.train, live, cur.trip.nextStopIndex, cur.destIndex))
                        }
                        .onFailure { Log.w(TAG, "Transitous live failed", it); wait = 300_000 }
                }
            }
            delay(wait)
        }
    }

    private fun isOnline(): Boolean {
        val cm = getSystemService(ConnectivityManager::class.java)
        return cm.getNetworkCapabilities(cm.activeNetwork)
            ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
    }

    private fun distM(a: Pair<Double, Double>, b: Pair<Double, Double>): Double {
        val k = cos(Math.toRadians(a.first))
        return hypot((a.second - b.second) * 111_320 * k, (a.first - b.first) * 110_540)
    }

    // ---------- stop ----------

    private fun stopTracking() {
        gpsJob?.cancel()
        TripTracker.end(this)
        Session.clear(this)
        TrainWidget.updateAll(this, null)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        TripTracker.setService(false)
        super.onDestroy()
    }

    companion object {
        private const val TAG = "TrackingService"
        const val ACTION_START = "ro.trainradar.START"
        const val ACTION_STOP = "ro.trainradar.STOP"
        const val ACTION_DISMISS_ALARM = "ro.trainradar.DISMISS_ALARM"

        fun start(ctx: Context) {
            ctx.startForegroundService(Intent(ctx, TrackingService::class.java).setAction(ACTION_START))
        }

        fun stop(ctx: Context) {
            ctx.startService(Intent(ctx, TrackingService::class.java).setAction(ACTION_STOP))
        }
    }
}
