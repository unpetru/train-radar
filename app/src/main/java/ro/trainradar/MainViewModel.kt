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
import ro.trainradar.car.CarPlace
import ro.trainradar.car.CarRepository
import ro.trainradar.car.CarService
import ro.trainradar.car.CarTracker
import ro.trainradar.car.CarTrip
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
    val poisFailed: Boolean = false,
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
    // car trip
    val showCar: Boolean = false,
    val car: CarTrip? = null,
    val carQuery: String = "",
    val carBusy: Boolean = false,
    val carError: String? = null,
    val carResults: List<CarPlace> = emptyList(),
    val carDest: CarPlace? = null,
    // app language: "system", "ro" or "en"
    val language: String = "system",
    val smsAllowed: Boolean = false,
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
        viewModelScope.launch { CarTracker.state.collect { c -> _state.update { it.copy(car = c, showCar = it.showCar || c != null) } } }
        restoreCar()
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
        val info = if (idx == null) L.s(R.string.data_none) else {
            val trains = idx.files.sumOf { it.numbers.size }
            val date = java.time.Instant.ofEpochMilli(idx.updatedAtMs).atZone(RO_ZONE).toLocalDate()
            L.s(R.string.data_info, trains, idx.files.size, Format.date(date))
        }
        _state.update { it.copy(dataInfo = info) }
    }

    fun refreshData() {
        if (_state.value.refreshing) return
        viewModelScope.launch {
            _state.update { it.copy(refreshing = true, refreshMsg = L.s(R.string.starting), error = null) }
            runCatching {
                repo.refresh { msg -> _state.update { it.copy(refreshMsg = msg) } }
            }.onFailure { e ->
                _state.update { it.copy(error = L.s(R.string.data_failed, e.message ?: "")) }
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
                        error = if (!repo.hasData()) L.s(R.string.download_first)
                        else L.s(R.string.train_not_found, number),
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
                _state.update { it.copy(intlError = "Transitous: ${e.message ?: L.s(R.string.error_generic)}") }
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
                    intlError = if (list.isEmpty()) L.s(R.string.intl_no_station, q) else null,
                )
            }
        }
    }

    fun pickStation(st: IntlStation) = intl {
        _state.update { it.copy(intlStation = st, intlStations = emptyList()) }
        // From 30 min ago: I may already be on a train that left a little earlier.
        val list = transitous.departures(st.id, System.currentTimeMillis() / 1000 - 30 * 60)
        _state.update {
            it.copy(intlDepartures = list, intlError = if (list.isEmpty()) L.s(R.string.intl_no_trains, st.name) else null)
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
            _state.update { it.copy(poisState = L.s(R.string.pois_offline), poisFailed = false) }
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(poisState = L.s(R.string.pois_loading), poisFailed = false) }
            runCatching { poiRepo.load(train) }
                .onSuccess { list -> _state.update { it.copy(pois = list, poisState = null) } }
                .onFailure { e ->
                    android.util.Log.w("TrainRadar", "POI download failed", e)
                    _state.update { it.copy(poisState = L.s(R.string.pois_failed, e.message ?: ""), poisFailed = true) }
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
        // A car trip and a train can both be followed (driving to the station, say): start each one's service.
        if (CarTracker.isActive && location) runCatching { CarService.start(getApplication()) }
        if (!TripTracker.isActive) return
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

    fun updateSettings(s: AppSettings) {
        val old = _state.value.settings
        AppSettings.save(getApplication(), s)
        if (s.theme != old.theme) NightMode.apply(getApplication(), s.theme)
    }

    fun setLanguage(lang: String) {
        _state.update { it.copy(language = lang) }
        AppLanguage.set(getApplication(), lang)
    }

    fun setContact(name: String?, phone: String?) =
        updateSettings(_state.value.settings.copy(contactName = name, contactPhone = phone))

    // ---------- car trip ----------

    fun openCar() = _state.update { it.copy(showCar = true) }

    fun closeCar() = _state.update { it.copy(showCar = false, carResults = emptyList(), carError = null) }

    fun onCarQuery(v: String) = _state.update { it.copy(carQuery = v, carError = null) }

    fun searchCar() {
        val q = _state.value.carQuery.trim()
        if (q.length < 3) return
        viewModelScope.launch {
            _state.update { it.copy(carBusy = true, carError = null, carDest = null) }
            val near = lastKnownLocation()
            runCatching { CarRepository.search(q, near) }
                .onSuccess { list ->
                    _state.update {
                        it.copy(carResults = list, carError = if (list.isEmpty()) L.s(R.string.car_no_results, q) else null)
                    }
                }
                .onFailure { e -> _state.update { it.copy(carError = e.message ?: L.s(R.string.error_generic)) } }
            _state.update { it.copy(carBusy = false) }
        }
    }

    fun pickCarDest(p: CarPlace) = _state.update { it.copy(carDest = p, carResults = emptyList()) }

    fun clearCarDest() = _state.update { it.copy(carDest = null) }

    /** Starts the car trip; the screen asks for location first. */
    fun startCar() {
        val dest = _state.value.carDest ?: return
        CarTracker.begin(dest)
        CarTracker.save(getApplication(), dest, System.currentTimeMillis())
        _state.update { it.copy(needsPermission = true, carDest = null) }
    }

    fun stopCar() {
        runCatching { CarService.stop(getApplication()) }
        CarTracker.end()
        CarTracker.clear(getApplication())
    }

    fun sendCarNow() = runCatching { CarService.sendNow(getApplication()) }

    private fun restoreCar() {
        if (CarTracker.isActive) return
        val saved = CarTracker.saved(getApplication()) ?: return
        // A car trip older than a day was left behind.
        if (System.currentTimeMillis() - saved.second > 24 * 3600_000L) {
            CarTracker.clear(getApplication())
            return
        }
        CarTracker.begin(saved.first)
        CarTracker.update {
            it.copy(
                startedAtMs = saved.second,
                sent = CarTracker.sentResult(getApplication()),
            )
        }
        _state.update { it.copy(needsPermission = true) }
    }

    @android.annotation.SuppressLint("MissingPermission")
    private suspend fun lastKnownLocation(): Pair<Double, Double>? {
        if (!_state.value.hasLocation) return null
        return runCatching {
            val l = kotlinx.coroutines.withTimeoutOrNull(3_000) {
                kotlinx.coroutines.suspendCancellableCoroutine<android.location.Location?> { cont ->
                    com.google.android.gms.location.LocationServices.getFusedLocationProviderClient(getApplication<Application>())
                        .lastLocation
                        .addOnSuccessListener { cont.resumeWith(Result.success(it)) }
                        .addOnFailureListener { cont.resumeWith(Result.success(null)) }
                }
            }
            l?.let { it.latitude to it.longitude }
        }.getOrNull()
    }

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
                smsAllowed = app.checkSelfPermission(Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED,
                language = AppLanguage.get(app),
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
