package ro.trainradar

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.PowerManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import ro.trainradar.data.TimetableRepository
import ro.trainradar.data.Weather
import ro.trainradar.data.WeatherRepository
import ro.trainradar.engine.TripEngine
import ro.trainradar.engine.TripState
import ro.trainradar.map.OfflineMaps
import ro.trainradar.model.RO_ZONE
import ro.trainradar.model.TrainTimetable
import ro.trainradar.model.serviceEpochSec
import ro.trainradar.data.IntlDeparture
import ro.trainradar.data.IntlStation
import ro.trainradar.data.Poi
import ro.trainradar.data.PoiRepository
import ro.trainradar.data.TransitousRepository
import ro.trainradar.tracking.OfficialDelay
import ro.trainradar.tracking.AppSettings
import ro.trainradar.tracking.Connection
import ro.trainradar.tracking.Connections
import ro.trainradar.tracking.History
import ro.trainradar.tracking.TripRecord
import ro.trainradar.tracking.Session
import ro.trainradar.tracking.TrackingService
import ro.trainradar.tracking.TripTracker
import java.time.LocalDate

data class UiState(
    // timetable data
    val dataInfo: String? = null,
    val refreshing: Boolean = false,
    val refreshMsg: String? = null,
    // setup
    val number: String = "",
    val searching: Boolean = false,
    val error: String? = null,
    val train: TrainTimetable? = null,
    val serviceDate: LocalDate? = null,
    val runsOnDate: Boolean = true,
    val destIndex: Int = 0,
    // tracking (mirrors TripTracker)
    val tracking: Boolean = false,
    val trip: TripState? = null,
    val myLat: Double? = null,
    val myLon: Double? = null,
    val weatherHere: Weather? = null,
    val weatherDest: Weather? = null,
    val serviceRunning: Boolean = false,
    val gpsIntervalSec: Int? = null,
    val online: Boolean = true,
    val needsPermission: Boolean = false,
    val offlineMap: OfflineMaps.Progress? = null,
    // settings & system status
    val settings: AppSettings = AppSettings(),
    val hasLocation: Boolean = false,
    val notificationsAllowed: Boolean = true,
    val liveUpdatesAllowed: Boolean = true,
    val batteryUnrestricted: Boolean = true,
    // phase 3
    val connection: Connection? = null,
    val connectionMarginSec: Long? = null,
    val connBusy: Boolean = false,
    val connError: String? = null,
    val pois: List<Poi> = emptyList(),
    val poisState: String? = null,
    val showHistory: Boolean = false,
    val history: List<TripRecord> = emptyList(),
    // international trains & real time (Transitous)
    val official: OfficialDelay? = null,
    val intlQuery: String = "",
    val intlBusy: Boolean = false,
    val intlError: String? = null,
    val intlStations: List<IntlStation> = emptyList(),
    val intlStation: IntlStation? = null,
    val intlDepartures: List<IntlDeparture> = emptyList(),
)

class MainViewModel(app: Application) : AndroidViewModel(app) {

    private val repo = TimetableRepository(app)
    private val weatherRepo = WeatherRepository(app)
    private val poiRepo = PoiRepository(app)
    private val transitous = TransitousRepository(app)

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state

    /** Clock-only updates when location was refused (no background service then). */
    private var fallbackJob: Job? = null

    // Must be declared before init {}, which registers it.
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            _state.update { it.copy(online = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) }
        }

        override fun onLost(network: Network) {
            _state.update { it.copy(online = false) }
        }
    }

    init {
        watchNetwork()
        updateDataInfo()
        refreshSystemStatus()
        _state.update {
            it.copy(
                weatherHere = weatherRepo.cached("here"),
                weatherDest = weatherRepo.cached("dest"),
            )
        }
        viewModelScope.launch {
            AppSettings.flow(app).collect { s -> if (s != null) _state.update { it.copy(settings = s) } }
        }
        viewModelScope.launch { TripTracker.state.collect { mirror(it) } }
        restoreSession()
        if (!repo.hasData()) refreshData()
    }

    private fun mirror(t: ro.trainradar.tracking.Tracking?) {
        if (t == null) {
            _state.update {
                it.copy(
                    tracking = false, trip = null, myLat = null, myLon = null, serviceRunning = false, offlineMap = null,
                    connection = null, connectionMarginSec = null, pois = emptyList(), poisState = null,
                    official = null,
                )
            }
            return
        }
        _state.update {
            it.copy(
                tracking = true,
                train = t.train,
                serviceDate = t.serviceDate,
                destIndex = t.destIndex,
                trip = t.trip,
                myLat = t.myLat,
                myLon = t.myLon,
                weatherHere = t.weatherHere ?: it.weatherHere,
                weatherDest = t.weatherDest ?: it.weatherDest,
                serviceRunning = t.serviceRunning,
                gpsIntervalSec = t.gpsIntervalSec,
                connection = t.connection,
                connectionMarginSec = t.connectionMarginSec,
                official = t.official,
            )
        }
    }

    // ---------- timetable data ----------

    private fun updateDataInfo() {
        val idx = repo.currentIndex()
        val info = if (idx == null) "Mersul trenurilor nu e descărcat încă" else {
            val trains = idx.files.sumOf { it.numbers.size }
            val date = java.time.Instant.ofEpochMilli(idx.updatedAtMs).atZone(RO_ZONE).toLocalDate()
            "Mers oficial: $trains trenuri, ${idx.files.size} fișiere · actualizat ${Format.date(date)}"
        }
        _state.update { it.copy(dataInfo = info) }
    }

    fun refreshData() {
        if (_state.value.refreshing) return
        viewModelScope.launch {
            _state.update { it.copy(refreshing = true, refreshMsg = "Pornesc…", error = null) }
            runCatching {
                repo.refresh { msg -> _state.update { it.copy(refreshMsg = msg) } }
            }.onFailure { e ->
                _state.update { it.copy(error = "Nu am putut descărca mersul trenurilor: ${e.message}") }
            }
            _state.update { it.copy(refreshing = false, refreshMsg = null) }
            updateDataInfo()
        }
    }

    // ---------- setup ----------

    fun onNumberChange(v: String) {
        _state.update { it.copy(number = v.filter { c -> c.isDigit() }.take(6), error = null) }
    }

    fun search() {
        val number = _state.value.number
        if (number.isBlank()) return
        viewModelScope.launch {
            _state.update { it.copy(searching = true, error = null, train = null) }
            val today = LocalDate.now(RO_ZONE)
            val train = runCatching { repo.find(number, today) }.getOrNull()
            if (train == null) {
                _state.update {
                    it.copy(
                        searching = false,
                        error = if (!repo.hasData()) "Descarcă întâi mersul trenurilor."
                        else "Trenul $number nu apare în mersul oficial (operatori din România).",
                    )
                }
                return@launch
            }
            val date = TripEngine.pickServiceDate(train, System.currentTimeMillis(), today)
            _state.update {
                it.copy(
                    searching = false,
                    train = train,
                    serviceDate = date,
                    runsOnDate = train.runsOn(date),
                    destIndex = train.points.lastIndex,
                )
            }
        }
    }

    // ---------- international (Transitous) ----------

    fun onIntlQuery(v: String) = _state.update { it.copy(intlQuery = v, intlError = null) }

    private fun intl(block: suspend () -> Unit) {
        viewModelScope.launch {
            _state.update { it.copy(intlBusy = true, intlError = null) }
            runCatching { block() }.onFailure { e ->
                _state.update { it.copy(intlError = "Transitous: ${e.message ?: "eroare"}") }
            }
            _state.update { it.copy(intlBusy = false) }
        }
    }

    fun searchStations() {
        val q = _state.value.intlQuery.trim()
        if (q.length < 2) return
        intl {
            val list = transitous.stations(q)
            _state.update {
                it.copy(
                    intlStations = list, intlStation = null, intlDepartures = emptyList(),
                    intlError = if (list.isEmpty()) "Nicio gară găsită pentru „$q”." else null,
                )
            }
        }
    }

    fun pickStation(st: IntlStation) = intl {
        _state.update { it.copy(intlStation = st, intlStations = emptyList()) }
        // From 30 min ago: I may already be on a train that left a little earlier.
        val list = transitous.departures(st.id, System.currentTimeMillis() / 1000 - 30 * 60)
        _state.update {
            it.copy(intlDepartures = list, intlError = if (list.isEmpty()) "Niciun tren din ${st.name} în perioada asta." else null)
        }
    }

    fun pickDeparture(d: IntlDeparture) = intl {
        val train = transitous.loadTrain(d.tripId)
        val date = LocalDate.parse(train.validFrom, java.time.format.DateTimeFormatter.BASIC_ISO_DATE)
        _state.update {
            it.copy(
                train = train, serviceDate = date, runsOnDate = true,
                destIndex = train.points.lastIndex, number = train.number,
                intlDepartures = emptyList(), intlStation = null,
                error = null,
            )
        }
    }

    fun clearIntl() = _state.update { it.copy(intlStations = emptyList(), intlStation = null, intlDepartures = emptyList(), intlError = null) }

    fun setDest(index: Int) = _state.update { it.copy(destIndex = index) }

    fun clearTrain() = _state.update { it.copy(train = null, error = null) }

    // ---------- tracking ----------

    fun start() {
        val s = _state.value
        val train = s.train ?: return
        val date = s.serviceDate ?: return
        val conn = Session.load(getApplication())?.takeIf { it.number == train.number && it.date == date }?.connNumber
        Session.save(getApplication(), Session(train.number, date, s.destIndex, conn, train.tripId))
        TripTracker.begin(train, date, s.destIndex, s.weatherHere, s.weatherDest)
        _state.update { it.copy(needsPermission = true) }
        startOfflineMaps(train)
        loadPois(train)
        if (conn != null && TripTracker.state.value?.connection == null) setConnection(conn)
    }

    // ---------- connection ----------

    fun setConnection(number: String) {
        val t = TripTracker.state.value ?: return
        val n = number.filter { it.isDigit() }
        if (n.isBlank()) return
        viewModelScope.launch {
            _state.update { it.copy(connBusy = true, connError = null) }
            Connections.find(repo, t.train, t.serviceDate, t.destIndex, n)
                .onSuccess { c ->
                    TripTracker.setConnection(c)
                    Session.setConnection(getApplication(), n)
                    _state.update { it.copy(connBusy = false) }
                }
                .onFailure { e -> _state.update { it.copy(connBusy = false, connError = e.message) } }
        }
    }

    fun clearConnection() {
        TripTracker.setConnection(null)
        Session.setConnection(getApplication(), null)
        _state.update { it.copy(connError = null) }
    }

    // ---------- what's out of the window ----------

    fun retryPois() {
        TripTracker.state.value?.train?.let { loadPois(it) }
    }

    private fun loadPois(train: TrainTimetable) {
        poiRepo.cached(train)?.let { cached ->
            _state.update { it.copy(pois = cached, poisState = null) }
            return
        }
        if (!_state.value.online) {
            _state.update { it.copy(poisState = "Se descarcă când ai internet.") }
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(poisState = "Caut locuri de văzut pe traseu… (1–2 minute)") }
            runCatching { poiRepo.load(train) }
                .onSuccess { list -> _state.update { it.copy(pois = list, poisState = null) } }
                .onFailure { e ->
                    android.util.Log.w("TrainRadar", "POI download failed", e)
                    _state.update { it.copy(poisState = "Nu am putut descărca locurile de pe traseu (${e.message}).") }
                }
        }
    }

    // ---------- history ----------

    fun openHistory() = _state.update { it.copy(showHistory = true, history = History.load(getApplication())) }

    fun closeHistory() = _state.update { it.copy(showHistory = false) }

    fun clearHistory() {
        History.clear(getApplication())
        _state.update { it.copy(history = emptyList()) }
    }

    /** Called after the permission dialog (location + notifications). */
    fun onPermission(location: Boolean) {
        _state.update { it.copy(needsPermission = false) }
        refreshSystemStatus()
        fallbackJob?.cancel()
        if (location) {
            runCatching { TrackingService.start(getApplication()) }
        } else {
            fallbackJob = viewModelScope.launch {
                while (isActive && TripTracker.isActive) {
                    TripTracker.tick()
                    delay(5_000)
                }
            }
        }
    }

    fun stop() {
        fallbackJob?.cancel()
        runCatching { TrackingService.stop(getApplication()) }
        TripTracker.end(getApplication())
        Session.clear(getApplication())
    }

    private fun restoreSession() {
        if (TripTracker.isActive) {
            // The service is still running: just make sure it is in the foreground.
            val t = TripTracker.state.value!!
            if (!t.serviceRunning) _state.update { it.copy(needsPermission = true) }
            loadPois(t.train)
            return
        }
        val session = Session.load(getApplication()) ?: return
        viewModelScope.launch {
            val train = Session.loadTrain(getApplication(), session) ?: return@launch
            // Drop a session whose train arrived long ago.
            val end = serviceEpochSec(session.date, train.terminus.arr) + 6 * 3600
            if (System.currentTimeMillis() / 1000 > end) {
                Session.clear(getApplication())
                return@launch
            }
            _state.update {
                it.copy(
                    number = session.number, train = train, serviceDate = session.date,
                    runsOnDate = train.runsOn(session.date),
                    destIndex = if (session.dest in 1..train.points.lastIndex) session.dest else train.points.lastIndex,
                )
            }
            start()
        }
    }

    private fun startOfflineMaps(train: TrainTimetable) {
        if (!_state.value.online) return
        runCatching {
            OfflineMaps.downloadRoute(getApplication(), train) { p -> _state.update { it.copy(offlineMap = p) } }
        }
    }

    // ---------- settings & system ----------

    fun updateSettings(s: AppSettings) = AppSettings.save(getApplication(), s)

    /** Re-read permission/battery state (call on resume: the user may have changed it in Settings). */
    fun refreshSystemStatus() {
        val app = getApplication<Application>()
        val nm = app.getSystemService(NotificationManager::class.java)
        val pm = app.getSystemService(PowerManager::class.java)
        val loc = app.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            app.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        _state.update {
            it.copy(
                hasLocation = loc,
                notificationsAllowed = nm.areNotificationsEnabled(),
                liveUpdatesAllowed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) nm.canPostPromotedNotifications() else true,
                batteryUnrestricted = pm.isIgnoringBatteryOptimizations(app.packageName),
            )
        }
    }

    // ---------- network ----------

    private fun watchNetwork() {
        val cm = getApplication<Application>().getSystemService(ConnectivityManager::class.java)
        val online = cm.getNetworkCapabilities(cm.activeNetwork)
            ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
        _state.update { it.copy(online = online) }
        cm.registerDefaultNetworkCallback(networkCallback)
    }

    override fun onCleared() {
        getApplication<Application>().getSystemService(ConnectivityManager::class.java)
            .unregisterNetworkCallback(networkCallback)
    }
}
