package ro.trainradar.ui

import android.Manifest
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ro.trainradar.Format
import ro.trainradar.MainViewModel
import ro.trainradar.R
import ro.trainradar.UiState
import ro.trainradar.car.CarTrip
import ro.trainradar.tracking.AppSettings
import ro.trainradar.tracking.ContactMessenger

@Composable
fun CarScreen(s: UiState, vm: MainViewModel) {
    val car = s.car
    val ctx = LocalContext.current
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { _ ->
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
    if (car == null) {
        BackHandler(onBack = vm::closeCar)
        CarSetup(s, vm)
    } else {
        CarTracking(s, car, vm)
    }
}

@Composable
private fun ContactLine(s: UiState) {
    val set = s.settings
    if (set.hasContact) {
        val via = stringResource(if (set.sendVia == AppSettings.SEND_SMS && s.smsAllowed) R.string.via_sms else R.string.via_whatsapp)
        Text(
            stringResource(R.string.car_contact_info, set.contactName ?: set.contactPhone ?: "", set.carNotifyMin, via),
            style = MaterialTheme.typography.bodyMedium,
        )
    } else {
        Text(stringResource(R.string.car_no_contact), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error)
    }
}

@Composable
private fun CarSetup(s: UiState, vm: MainViewModel) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.car_title), style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            TextButton(onClick = vm::closeCar) { Text(stringResource(R.string.back)) }
        }
        Text(stringResource(R.string.car_where), style = MaterialTheme.typography.titleMedium)
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = s.carQuery,
                onValueChange = vm::onCarQuery,
                label = { Text(stringResource(R.string.car_dest_field)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { vm.searchCar() }),
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            if (s.carBusy) CircularProgressIndicator()
            else Button(onClick = vm::searchCar, enabled = s.online && s.carQuery.trim().length >= 3) {
                Text(stringResource(R.string.search))
            }
        }
        if (!s.online) Text(stringResource(R.string.offline_saved), style = MaterialTheme.typography.bodySmall)
        s.carError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        s.carResults.forEach { p ->
            TextButton(onClick = { vm.pickCarDest(p) }, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth()) {
                    Text(p.name, fontWeight = FontWeight.SemiBold)
                    if (p.detail.isNotBlank()) Text(p.detail, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        s.carDest?.let { p ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(p.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    if (p.detail.isNotBlank()) Text(p.detail, style = MaterialTheme.typography.bodySmall)
                    ContactLine(s)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = vm::startCar) { Text(stringResource(R.string.car_start)) }
                        TextButton(onClick = vm::clearCarDest) { Text(stringResource(R.string.car_change_dest)) }
                    }
                }
            }
        }
        Text(stringResource(R.string.car_traffic_note), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        SettingsCard(s, vm)
        Text(stringResource(R.string.car_credit), style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun CarTracking(s: UiState, car: CarTrip, vm: MainViewModel) {
    Column(Modifier.fillMaxSize()) {
        CarMap(car.route, car.dest.lat to car.dest.lon, car.myLat, car.myLon, Modifier.fillMaxWidth().weight(0.45f))
        Column(
            Modifier.fillMaxWidth().weight(0.55f).verticalScroll(rememberScrollState()).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("🚗 ${car.dest.name}", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    if (car.dest.detail.isNotBlank()) Text(car.dest.detail, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                TextButton(onClick = vm::stopCar) { Text(stringResource(R.string.stop)) }
            }
            SystemWarnings(s)
            if (car.arrived) {
                Card(Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.car_arrived, car.dest.name), Modifier.padding(16.dp),
                        style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Tile(stringResource(R.string.car_arrival), Format.time(car.etaEpoch), Modifier.weight(1f))
                val left = car.etaEpoch?.let { Format.duration(it - System.currentTimeMillis() / 1000) } ?: "—"
                Tile(stringResource(R.string.car_left), left, Modifier.weight(1f), sub = Format.km(car.remainingM))
                Tile(stringResource(R.string.speed), car.speedKmh?.let { "$it" } ?: "—", Modifier.weight(0.8f), sub = "km/h")
            }
            if (car.myLat == null) Text(stringResource(R.string.car_waiting_gps), style = MaterialTheme.typography.bodySmall)
            else if (car.fix == null) Text(stringResource(R.string.car_no_route), style = MaterialTheme.typography.bodySmall)

            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    ContactLine(s)
                    when (car.sent) {
                        ContactMessenger.Result.SMS_SENT ->
                            Text(stringResource(R.string.car_sent_sms), color = Color(0xFF2E7D32), fontWeight = FontWeight.Bold)
                        ContactMessenger.Result.WHATSAPP_READY ->
                            Text(stringResource(R.string.car_sent_whatsapp), color = Color(0xFF2E7D32), fontWeight = FontWeight.Bold)
                        ContactMessenger.Result.FAILED, ContactMessenger.Result.NO_CONTACT ->
                            Text(stringResource(R.string.car_send_failed), color = MaterialTheme.colorScheme.error)
                        null -> {}
                    }
                    if (s.settings.hasContact && car.etaEpoch != null && !car.arrived) {
                        OutlinedButton(onClick = { vm.sendCarNow() }) { Text(stringResource(R.string.car_send_now)) }
                    }
                }
            }
            Text(stringResource(R.string.car_traffic_note), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(stringResource(R.string.car_credit), style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun Tile(label: String, value: String, modifier: Modifier, sub: String? = null) {
    Card(modifier) {
        Column(Modifier.padding(12.dp)) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, fontSize = 24.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            sub?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }
}
