package ro.trainradar.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import ro.trainradar.MainViewModel
import ro.trainradar.UiState

@Composable
fun SettingsCard(s: UiState, vm: MainViewModel) {
    val set = s.settings
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Setări", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)

            Text("Alarmă de coborâre", style = MaterialTheme.typography.labelLarge)
            Choice(
                options = listOf(0 to "Oprită", 5 to "5 min", 10 to "10 min", 15 to "15 min", 20 to "20 min"),
                selected = set.alarmMinutes,
            ) { vm.updateSettings(set.copy(alarmMinutes = it)) }

            Text("Alertă când întârzierea ajunge la", style = MaterialTheme.typography.labelLarge)
            Choice(
                options = listOf(0 to "Oprită", 5 to "5 min", 10 to "10 min", 15 to "15 min", 30 to "30 min"),
                selected = set.delayAlertMin,
            ) { vm.updateSettings(set.copy(delayAlertMin = it)) }
            Text(
                "Apoi te anunț la fiecare +5 minute în plus.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Economie baterie", style = MaterialTheme.typography.labelLarge)
                    Text(
                        "GPS mai rar (la 15 s) pe porțiunile lungi, departe de stații.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = set.batterySaver, onCheckedChange = { vm.updateSettings(set.copy(batterySaver = it)) })
            }
        }
    }
}

@Composable
private fun Choice(options: List<Pair<Int, String>>, selected: Int, onSelect: (Int) -> Unit) {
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
            "Fără acces la locație: arăt doar estimarea după orar." to
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}"))
        )
        if (!s.notificationsAllowed) add(
            "Notificările sunt oprite: nu vei primi alarma de coborâre." to
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
        )
        if (s.notificationsAllowed && !s.liveUpdatesAllowed && Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) add(
            "Notificările live sunt oprite: trenul nu apare în Now Bar / pe ecranul blocat." to
                Intent(Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
        )
        if (!s.batteryUnrestricted) add(
            "Samsung poate opri aplicația în fundal. Permite rularea fără restricții de baterie." to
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
                    TextButton(onClick = { runCatching { ctx.startActivity(intent) } }) { Text("Rezolvă") }
                }
            }
        }
    }
}
