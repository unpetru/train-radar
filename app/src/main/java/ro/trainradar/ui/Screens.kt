package ro.trainradar.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ro.trainradar.Format
import ro.trainradar.MainViewModel
import ro.trainradar.R
import androidx.compose.ui.res.stringResource
import ro.trainradar.UiState
import ro.trainradar.data.Weather
import ro.trainradar.data.WeatherRepository
import ro.trainradar.engine.Phase
import ro.trainradar.model.TrainTimetable
import ro.trainradar.model.serviceEpochSec

private val Late = Color(0xFFD32F2F)
private val Warn = Color(0xFFF57C00)
private val OnTime = Color(0xFF2E7D32)

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    val ctx = LocalContext.current
    val dark = isSystemInDarkTheme()
    val scheme = runCatching { if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx) }
        .getOrElse { if (dark) darkColorScheme() else lightColorScheme() }
    androidx.compose.runtime.CompositionLocalProvider(LocalDarkMap provides dark) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}

@Composable
fun TrainRadarScreen(state: UiState, vm: MainViewModel) {
    Scaffold { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            when {
                state.showHistory -> HistoryScreen(state, vm)
                state.showCar && !(state.tracking && state.train != null) -> CarScreen(state, vm)
                state.tracking && state.train != null -> TrackingScreen(state, vm)
                else -> SetupScreen(state, vm)
            }
        }
    }
}

// ======================= setup =======================

@Composable
private fun SetupScreen(s: UiState, vm: MainViewModel) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Train Radar", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f))
            TextButton(onClick = vm::openHistory) { Text(stringResource(R.string.history)) }
        }
        Text(stringResource(R.string.which_train), style = MaterialTheme.typography.titleMedium)

        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = s.number,
                onValueChange = vm::onNumberChange,
                label = { Text(stringResource(R.string.train_number_hint)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { vm.search() }),
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Button(onClick = vm::search, enabled = !s.searching && s.number.isNotBlank() && !s.refreshing) {
                Text(stringResource(R.string.search))
            }
        }

        if (s.searching) CircularProgressIndicator()
        s.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (s.train == null) IntlCard(s, vm)
        if (s.train == null) OutlinedButton(onClick = vm::openCar, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.car_trip_button))
        }
        s.train?.let { TrainCard(s, it, vm) }

        HorizontalDivider()
        Text(s.dataInfo ?: "", style = MaterialTheme.typography.bodySmall)
        if (s.refreshing) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
                Text(s.refreshMsg ?: "", style = MaterialTheme.typography.bodySmall)
            }
        } else {
            OutlinedButton(onClick = vm::refreshData, enabled = s.online) {
                Text(stringResource(R.string.refresh_timetable))
            }
        }
        if (!s.online) Text(stringResource(R.string.offline_saved), style = MaterialTheme.typography.bodySmall)
        SettingsCard(s, vm)
        Text(
            stringResource(R.string.credits),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun TrainCard(s: UiState, t: TrainTimetable, vm: MainViewModel) {
    val date = s.serviceDate ?: return
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("${t.title} · ${t.operatorName}", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(
                "${t.origin.name} ${Format.time(serviceEpochSec(date, t.origin.dep))} → " +
                    "${t.terminus.name} ${Format.time(serviceEpochSec(date, t.terminus.arr))}",
            )
            Text(
                stringResource(R.string.train_card_departure, Format.date(date), Format.km(t.terminus.kmM.toDouble()), t.stopIndices.size),
                style = MaterialTheme.typography.bodySmall,
            )
            if (!s.runsOnDate) Text(
                stringResource(R.string.not_running),
                color = Warn, style = MaterialTheme.typography.bodySmall,
            )

            val stops = t.stopIndices.filter { it > 0 }
            var open by remember { mutableStateOf(false) }
            Box {
                OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        stringResource(R.string.get_off_at, t.points[s.destIndex].name) + "  " +
                            Format.time(serviceEpochSec(date, t.points[s.destIndex].arr)) + "  ▾",
                    )
                }
                DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                    stops.forEach { i ->
                        val p = t.points[i]
                        DropdownMenuItem(
                            text = { Text("${p.name}  ${Format.time(serviceEpochSec(date, p.arr))}") },
                            onClick = { vm.setDest(i); open = false },
                        )
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = vm::start) { Text(stringResource(R.string.start_tracking)) }
                TextButton(onClick = vm::clearTrain) { Text(stringResource(R.string.cancel)) }
            }
        }
    }
}

// ======================= tracking =======================

@Composable
private fun TrackingScreen(s: UiState, vm: MainViewModel) {
    val t = s.train!!
    val date = s.serviceDate!!
    val trip = s.trip

    val ctx = LocalContext.current
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { _ ->
        // Read the real state: a permission granted earlier is not in the result map.
        val loc = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            .any { ctx.checkSelfPermission(it) == android.content.pm.PackageManager.PERMISSION_GRANTED }
        vm.onPermission(loc)
    }
    LaunchedEffect(s.needsPermission) {
        if (s.needsPermission) permLauncher.launch(
            arrayOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION,
                Manifest.permission.POST_NOTIFICATIONS,
            )
        )
    }

    Column(Modifier.fillMaxSize()) {
        RouteMap(t, s.destIndex, trip, s.myLat, s.myLon, Modifier.fillMaxWidth().weight(0.42f))
        LazyColumn(
            Modifier.fillMaxWidth().weight(0.58f),
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("${t.title} → ${t.points[s.destIndex].name}", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text(statusLine(s, LocalContext.current), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    TextButton(onClick = {
                        ro.trainradar.tracking.TripTracker.state.value?.let {
                            runCatching { ctx.startActivity(ro.trainradar.tracking.Share.chooser(ctx, it)) }
                        }
                    }) { Text(stringResource(R.string.share)) }
                    TextButton(onClick = vm::stop) { Text(stringResource(R.string.stop)) }
                }
            }
            item { SystemWarnings(s) }
            item { SpeedDelayRow(s) }
            if (s.official != null) item { OfficialRow(s) }
            item { NextStopCard(s) }
            item { ArrivalCard(s) }
            item { ConnectionCard(s, vm) }
            item { WindowCard(s, vm::retryPois) }
            item { WeatherCard(s) }
            item { Text(stringResource(R.string.all_stops), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 4.dp)) }
            items(t.stopIndices.filter { it <= s.destIndex }) { i -> StopRow(s, i) }
            item { SettingsCard(s, vm) }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

private fun statusLine(s: UiState, c: android.content.Context): String {
    val trip = s.trip
    val parts = mutableListOf<String>()
    parts += when (trip?.phase) {
        Phase.WAITING_GPS, null -> c.getString(R.string.status_waiting_gps)
        Phase.BEFORE_DEPARTURE -> c.getString(R.string.status_before)
        Phase.RUNNING -> c.getString(R.string.status_running)
        Phase.AT_STATION -> c.getString(R.string.status_at_station)
        Phase.ARRIVED -> c.getString(R.string.status_arrived)
        Phase.OFF_ROUTE -> c.getString(R.string.status_off_route, Format.km(trip.offRouteM))
    }
    trip?.accuracyM?.let { parts += "GPS ±${it.toInt()} m" }
    s.gpsIntervalSec?.let { if (it > 2) parts += c.getString(R.string.status_battery, it) }
    if (s.serviceRunning) parts += c.getString(R.string.status_background)
    parts += c.getString(if (s.online) R.string.status_online else R.string.status_offline)
    s.offlineMap?.let { p ->
        parts += when {
            p.failed -> c.getString(R.string.status_map_error)
            p.doneRegions >= p.totalRegions -> c.getString(R.string.status_map_done)
            else -> c.getString(R.string.status_map_progress, p.doneRegions, p.totalRegions)
        }
    }
    return parts.joinToString(" · ")
}

@Composable
private fun SpeedDelayRow(s: UiState) {
    val trip = s.trip
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        BigTile(stringResource(R.string.speed), trip?.speedKmh?.let { "$it km/h" } ?: "—", null, Modifier.weight(1f))
        val d = trip?.delaySec
        val color = when {
            d == null -> null
            d < 120 -> OnTime
            d < 600 -> Warn
            else -> Late
        }
        BigTile(stringResource(R.string.delay), Format.delay(d), color, Modifier.weight(1f))
    }
}

@Composable
private fun BigTile(label: String, value: String, color: Color?, modifier: Modifier) {
    Card(modifier) {
        Column(Modifier.padding(14.dp)) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, fontSize = 30.sp, fontWeight = FontWeight.Bold, color = color ?: MaterialTheme.colorScheme.onSurface)
        }
    }
}

@Composable
private fun NextStopCard(s: UiState) {
    val trip = s.trip ?: return
    val t = s.train!!
    val i = trip.nextStopIndex
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.next_stop), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (i == null) {
                Text(if (trip.phase == Phase.ARRIVED) stringResource(R.string.arrived_dest) else "—", style = MaterialTheme.typography.titleLarge)
            } else {
                Text(t.points[i].name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text(
                    stringResource(R.string.next_stop_line, Format.km(trip.nextStopDistM), Format.time(trip.nextStopSchedEpoch), Format.time(trip.nextStopEstEpoch)),
                )
            }
        }
    }
}

@Composable
private fun ArrivalCard(s: UiState) {
    val trip = s.trip ?: return
    val dest = s.train!!.points[s.destIndex]
    val remaining = trip.destEstEpoch - System.currentTimeMillis() / 1000
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.arrival_at, dest.name), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.official), style = MaterialTheme.typography.labelSmall)
                    Text(Format.time(trip.destSchedEpoch), fontSize = 26.sp, fontWeight = FontWeight.Bold)
                }
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.estimated), style = MaterialTheme.typography.labelSmall)
                    val late = trip.destEstEpoch - trip.destSchedEpoch >= 120
                    Text(
                        Format.time(trip.destEstEpoch), fontSize = 26.sp, fontWeight = FontWeight.Bold,
                        color = if (late) Late else OnTime,
                    )
                }
            }
            Text(stringResource(R.string.remaining, Format.km(trip.destDistM), Format.duration(remaining)), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun WeatherCard(s: UiState) {
    val trip = s.trip
    val dest = s.train!!.points[s.destIndex]
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.weather), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val feels = s.weatherHere?.feelsC?.let { stringResource(R.string.feels_like, Format.temp(it)) }
            WeatherLine(stringResource(R.string.weather_here_now), s.weatherHere?.let { it.tempC to it.code }, s.weatherHere, extra = feels)
            WeatherLine(stringResource(R.string.weather_dest_now, dest.name), s.weatherDest?.let { it.tempC to it.code }, s.weatherDest)
            val eta = trip?.destEstEpoch
            WeatherLine(stringResource(R.string.weather_dest_arrival, dest.name, Format.time(eta)), eta?.let { s.weatherDest?.at(it) }, s.weatherDest)
            val oldest = listOfNotNull(s.weatherHere?.fetchedAtMs, s.weatherDest?.fetchedAtMs).minOrNull()
            oldest?.let {
                Text(stringResource(R.string.updated_at, Format.timeMs(it)), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun WeatherLine(label: String, value: Pair<Double, Int>?, w: Weather?, extra: String? = null) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        val (emoji, desc) = value?.let { WeatherRepository.describe(it.second, w?.isDay ?: true) } ?: ("·" to stringResource(R.string.no_data))
        Text(emoji, fontSize = 26.sp, modifier = Modifier.width(44.dp))
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(listOfNotNull(desc, extra).joinToString(" · "), style = MaterialTheme.typography.bodyMedium)
        }
        Text(value?.let { Format.temp(it.first) } ?: "—", fontSize = 22.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun StopRow(s: UiState, i: Int) {
    val t = s.train!!
    val date = s.serviceDate!!
    val p = t.points[i]
    val trip = s.trip
    val passed = trip != null && p.kmM < trip.alongM - 400
    val late = (trip?.delaySec ?: 0).coerceAtLeast(0)
    val alpha = if (passed) 0.45f else 1f
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(10.dp).background(
                if (i == s.destIndex) Late else if (passed) Color.Gray else MaterialTheme.colorScheme.primary,
                CircleShape,
            )
        )
        Spacer(Modifier.width(10.dp))
        Text(p.name, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurface.copy(alpha = alpha))
        val arr = serviceEpochSec(date, p.arr)
        val dep = serviceEpochSec(date, p.dep)
        val sched = if (i == 0) Format.time(dep) else if (p.dep > p.arr) "${Format.time(arr)}–${Format.time(dep)}" else Format.time(arr)
        Column(horizontalAlignment = Alignment.End) {
            Text(sched, color = MaterialTheme.colorScheme.onSurface.copy(alpha = alpha), style = MaterialTheme.typography.bodyMedium)
            if (!passed && late >= 120 && i > 0) {
                Text("~${Format.time(arr + late)}", color = Late, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}
