package ro.trainradar.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.ContactsContract
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import ro.trainradar.MainViewModel
import ro.trainradar.R
import ro.trainradar.UiState
import ro.trainradar.tracking.AppSettings

@Composable
fun SettingsCard(s: UiState, vm: MainViewModel) {
    val set = s.settings
    val off = stringResource(R.string.off)
    fun mins(vararg m: Int) = m.map { it to if (it == 0) off else "$it min" }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.settings), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)

            Text(stringResource(R.string.set_alarm), style = MaterialTheme.typography.labelLarge)
            Choice(mins(0, 5, 10, 15, 20), set.alarmMinutes) { vm.updateSettings(set.copy(alarmMinutes = it)) }

            Text(stringResource(R.string.set_delay_alert), style = MaterialTheme.typography.labelLarge)
            Choice(mins(0, 5, 10, 15, 30), set.delayAlertMin) { vm.updateSettings(set.copy(delayAlertMin = it)) }
            Hint(stringResource(R.string.set_delay_then))

            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.set_battery), style = MaterialTheme.typography.labelLarge)
                    Hint(stringResource(R.string.set_battery_desc))
                }
                Switch(checked = set.batterySaver, onCheckedChange = { vm.updateSettings(set.copy(batterySaver = it)) })
            }

            HorizontalDivider()
            ContactSettings(s, vm)

            HorizontalDivider()
            Text(stringResource(R.string.set_theme), style = MaterialTheme.typography.labelLarge)
            TextChoice(
                listOf(
                    "system" to stringResource(R.string.theme_system),
                    "light" to stringResource(R.string.theme_light),
                    "dark" to stringResource(R.string.theme_dark),
                ),
                set.theme,
            ) { vm.updateSettings(set.copy(theme = it)) }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                Text(stringResource(R.string.set_language), style = MaterialTheme.typography.labelLarge)
                TextChoice(
                    listOf(
                        "system" to stringResource(R.string.lang_system),
                        "ro" to stringResource(R.string.lang_ro),
                        "en" to stringResource(R.string.lang_en),
                    ),
                    s.language,
                ) { vm.setLanguage(it) }
            }
        }
    }
}

/** Who gets my arrival time, and how. */
@Composable
private fun ContactSettings(s: UiState, vm: MainViewModel) {
    val set = s.settings
    val ctx = LocalContext.current
    // Picking a phone number grants access to just that entry: no contacts permission needed.
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val uri = r.data?.data ?: return@rememberLauncherForActivityResult
        runCatching {
            ctx.contentResolver.query(
                uri,
                arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER),
                null, null, null,
            )?.use { c ->
                if (c.moveToFirst()) vm.setContact(c.getString(0), c.getString(1))
            }
        }
    }
    // Apps installed from an APK file get SMS permission only after "Allow restricted settings":
    // Android then answers "denied" at once, without showing any dialog.
    var smsBlocked by remember { mutableStateOf(false) }
    val smsPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        smsBlocked = !granted
        vm.refreshSystemStatus()
    }

    Text(stringResource(R.string.set_contact), style = MaterialTheme.typography.labelLarge)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            if (set.hasContact) "${set.contactName ?: ""}  ${set.contactPhone}".trim() else stringResource(R.string.contact_none),
            Modifier.weight(1f),
            fontWeight = if (set.hasContact) FontWeight.SemiBold else FontWeight.Normal,
        )
        if (set.hasContact) TextButton(onClick = { vm.setContact(null, null) }) { Text(stringResource(R.string.contact_remove)) }
    }
    OutlinedButton(onClick = {
        runCatching {
            picker.launch(Intent(Intent.ACTION_PICK, ContactsContract.CommonDataKinds.Phone.CONTENT_URI))
        }
    }) { Text(stringResource(if (set.hasContact) R.string.contact_change else R.string.contact_pick)) }

    Text(stringResource(R.string.send_via), style = MaterialTheme.typography.labelLarge)
    TextChoice(
        listOf(
            AppSettings.SEND_WHATSAPP to stringResource(R.string.via_whatsapp),
            AppSettings.SEND_SMS to stringResource(R.string.via_sms),
        ),
        set.sendVia,
    ) {
        vm.updateSettings(set.copy(sendVia = it))
        if (it == AppSettings.SEND_SMS && !s.smsAllowed) smsPerm.launch(Manifest.permission.SEND_SMS)
    }
    Hint(stringResource(if (set.sendVia == AppSettings.SEND_SMS) R.string.via_sms_desc else R.string.via_whatsapp_desc))
    if (set.sendVia == AppSettings.SEND_SMS && !s.smsAllowed) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.sms_permission_missing), Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            TextButton(onClick = { smsPerm.launch(Manifest.permission.SEND_SMS) }) { Text(stringResource(R.string.grant)) }
        }
        if (smsBlocked) {
            Text(stringResource(R.string.sms_restricted), style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = {
                runCatching {
                    ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}")))
                }
            }) { Text(stringResource(R.string.open_app_settings)) }
        }
    }

    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.set_train_auto), style = MaterialTheme.typography.labelLarge)
            Hint(stringResource(R.string.set_train_auto_desc))
        }
        Switch(
            checked = set.trainAutoSend,
            enabled = set.hasContact,
            onCheckedChange = { vm.updateSettings(set.copy(trainAutoSend = it)) },
        )
    }

    Text(stringResource(R.string.set_car_min), style = MaterialTheme.typography.labelLarge)
    Choice(listOf(5, 10, 15, 20, 30, 45).map { it to "$it min" }, set.carNotifyMin) {
        vm.updateSettings(set.copy(carNotifyMin = it))
    }
}

@Composable
private fun Hint(text: String) = Text(
    text,
    style = MaterialTheme.typography.bodySmall,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
)

@Composable
private fun Choice(options: List<Pair<Int, String>>, selected: Int, onSelect: (Int) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        options.forEach { (v, label) ->
            FilterChip(selected = v == selected, onClick = { onSelect(v) }, label = { Text(label) })
        }
    }
}

@Composable
private fun TextChoice(options: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        options.forEach { (v, label) ->
            FilterChip(selected = v == selected, onClick = { onSelect(v) }, label = { Text(label) })
        }
    }
}

/** Things that stop the app working well in the background, each with a button to fix it. */
@SuppressLint("BatteryLife")
@Composable
fun SystemWarnings(s: UiState) {
    val ctx = LocalContext.current
    val items = buildList {
        if (!s.hasLocation) add(
            stringResource(R.string.warn_location) to
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}"))
        )
        if (!s.notificationsAllowed) add(
            stringResource(R.string.warn_notif) to
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
        )
        if (s.notificationsAllowed && !s.liveUpdatesAllowed && Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) add(
            stringResource(R.string.warn_live) to
                Intent(Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
        )
        if (!s.batteryUnrestricted) add(
            stringResource(R.string.warn_battery) to
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}"))
        )
    }
    if (items.isEmpty()) return
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
            items.forEach { (text, intent) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer)
                    TextButton(onClick = { runCatching { ctx.startActivity(intent) } }) { Text(stringResource(R.string.fix)) }
                }
            }
        }
    }
}
