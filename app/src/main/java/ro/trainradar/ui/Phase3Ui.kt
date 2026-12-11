package ro.trainradar.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalUriHandler
import ro.trainradar.Format
import ro.trainradar.data.TransitousRepository
import ro.trainradar.MainViewModel
import ro.trainradar.UiState
import ro.trainradar.tracking.ConnectionRisk
import ro.trainradar.tracking.Connections
import ro.trainradar.tracking.History
import java.time.LocalDate
import kotlin.math.roundToInt

private val Late = Color(0xFFD32F2F)
private val Warn = Color(0xFFF57C00)
private val OnTime = Color(0xFF2E7D32)

// ======================= connection =======================

@Composable
fun ConnectionCard(s: UiState, vm: MainViewModel) {
    val dest = s.train?.points?.getOrNull(s.destIndex) ?: return
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Legătură în ${dest.name}", style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            val c = s.connection
            val margin = s.connectionMarginSec
            if (c != null && margin != null) {
                val risk = Connections.risk(margin)
                val (color, verdict) = when (risk) {
                    ConnectionRisk.OK -> OnTime to "Prinzi legătura"
                    ConnectionRisk.TIGHT -> Warn to "Legătură strânsă"
                    ConnectionRisk.MISSED -> Late to "Probabil pierzi legătura"
                }
                Text(verdict, color = color, fontWeight = FontWeight.Bold, fontSize = 20.sp)
                Text("${c.title} pleacă din ${c.station} la ${Format.time(c.depEpoch)}")
                Text(
                    if (margin >= 0) "Rezervă: ${margin / 60} min (sosești ~${Format.time(s.trip?.destEstEpoch)})"
                    else "Ajungi cu ${-margin / 60} min după plecarea ei",
                    style = MaterialTheme.typography.bodyMedium,
                )
                TextButton(onClick = vm::clearConnection) { Text("Șterge legătura") }
            } else {
                var number by remember { mutableStateOf("") }
                Text(
                    "Schimbi trenul în ${dest.name}? Scrie numărul trenului următor și îți spun dacă îl prinzi.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = number,
                        onValueChange = { number = it.filter { ch -> ch.isDigit() }.take(6) },
                        label = { Text("Tren de legătură") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { vm.setConnection(number) }),
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    if (s.connBusy) CircularProgressIndicator()
                    else Button(onClick = { vm.setConnection(number) }, enabled = number.isNotBlank()) { Text("Verifică") }
                }
                s.connError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
}

// ======================= out of the window =======================

@Composable
fun WindowCard(s: UiState, onRetry: () -> Unit) {
    val trip = s.trip ?: return
    val ahead = s.pois.filter { it.alongM > trip.alongM - 300 && it.alongM <= (s.train?.points?.getOrNull(s.destIndex)?.kmM ?: Int.MAX_VALUE) }
        .take(6)
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Ce se vede pe geam", style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            s.poisState?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            if (s.poisState?.startsWith("Nu am putut") == true && s.online) {
                TextButton(onClick = onRetry) { Text("Reîncearcă") }
            }
            if (s.poisState == null && ahead.isEmpty()) {
                Text("Nimic notabil mai departe pe traseu.", style = MaterialTheme.typography.bodySmall)
            }
            ahead.forEach { p ->
                val dist = p.alongM - trip.alongM
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(if (p.left) "◀" else "▶", fontSize = 20.sp, color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.width(36.dp))
                    Column(Modifier.weight(1f)) {
                        Text(p.name, fontWeight = FontWeight.SemiBold)
                        val what = p.kind + (p.ele?.let { " $it m" } ?: "")
                        Text(
                            "$what · pe ${if (p.left) "stânga" else "dreapta"} · la ${Format.km(p.offsetM)} de linie",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(if (dist <= 300) "acum" else "în ${Format.km(dist)}", style = MaterialTheme.typography.bodyMedium)
                }
            }
            Text("Date © OpenStreetMap", style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

// ======================= international (Transitous) =======================

@Composable
private fun TransitousCredit() {
    val uri = LocalUriHandler.current
    TextButton(onClick = { uri.openUri(TransitousRepository.SOURCES_URL) }, contentPadding = PaddingValues(0.dp)) {
        Text("Date: Transitous și sursele lui", style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
fun IntlCard(s: UiState, vm: MainViewModel) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Tren internațional sau din alt operator", style = MaterialTheme.typography.titleSmall)
            if (!TransitousRepository.enabled) {
                Text(
                    "Dezactivat: lipsește contactul pentru Transitous (vezi README, „transitous.contact”).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                return@Column
            }
            Text("Scrie gara în care te-ai urcat, apoi alege trenul din plecări.", style = MaterialTheme.typography.bodySmall)
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = s.intlQuery,
                    onValueChange = vm::onIntlQuery,
                    label = { Text("Gara de plecare (ex. Budapest-Keleti)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { vm.searchStations() }),
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                if (s.intlBusy) CircularProgressIndicator()
                else Button(onClick = vm::searchStations, enabled = s.online && s.intlQuery.trim().length >= 2) { Text("Caută") }
            }
            s.intlError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            s.intlStations.take(8).forEach { st ->
                TextButton(onClick = { vm.pickStation(st) }, modifier = Modifier.fillMaxWidth()) {
                    Text(st.name + (st.country?.let { " · $it" } ?: ""), modifier = Modifier.fillMaxWidth())
                }
            }
            s.intlStation?.let { st ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Plecări din ${st.name}", fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    TextButton(onClick = vm::clearIntl) { Text("Altă gară") }
                }
            }
            s.intlDepartures.forEach { d ->
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.width(64.dp)) {
                        Text(Format.time(d.schedDep), fontWeight = FontWeight.Bold)
                        if (d.cancelled) Text("anulat", color = Late, style = MaterialTheme.typography.labelSmall)
                        else if (d.realTime) {
                            val m = d.delaySec / 60
                            Text(if (m >= 1) "+$m min" else "la timp", color = if (m >= 5) Late else OnTime,
                                style = MaterialTheme.typography.labelSmall)
                        }
                    }
                    Column(Modifier.weight(1f)) {
                        Text(d.title, fontWeight = FontWeight.SemiBold)
                        Text("spre ${d.towards}" + (d.operatorName?.let { " · $it" } ?: ""),
                            style = MaterialTheme.typography.bodySmall)
                    }
                    TextButton(onClick = { vm.pickDeparture(d) }, enabled = !s.intlBusy) { Text("Aleg") }
                }
            }
            TransitousCredit()
        }
    }
}

/** Delay announced by the railway, next to the one measured by GPS. */
@Composable
fun OfficialRow(s: UiState) {
    val o = s.official ?: return
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Text("Anunțat oficial (timp real)", style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (!o.realTime) {
                Text("Pentru trenul ăsta nu există date în timp real; urmez GPS-ul.", style = MaterialTheme.typography.bodySmall)
            } else {
                val d = o.nextDelaySec
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        d?.let { Format.delay(it.toInt()) } ?: "—",
                        fontSize = 22.sp, fontWeight = FontWeight.Bold,
                        color = when { d == null -> Color.Unspecified; d >= 600 -> Late; d >= 120 -> Warn; else -> OnTime },
                        modifier = Modifier.weight(1f),
                    )
                    o.destEstEpoch?.let { Text("sosire anunțată ${Format.time(it)}", style = MaterialTheme.typography.bodyMedium) }
                }
                if (o.destCancelled) Text("Oprirea la destinație apare ANULATĂ.", color = Late, fontWeight = FontWeight.Bold)
                val ago = ((System.currentTimeMillis() - o.fetchedAtMs) / 60_000).coerceAtLeast(0)
                Text(if (ago < 1) "actualizat acum" else "actualizat acum $ago min", style = MaterialTheme.typography.labelSmall)
            }
            TransitousCredit()
        }
    }
}

// ======================= history =======================

@Composable
fun HistoryScreen(s: UiState, vm: MainViewModel) {
    BackHandler(onBack = vm::closeHistory)
    val totals = History.totals(s.history)
    val perTrain = History.perTrain(s.history)
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Istoricul călătoriilor", style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                TextButton(onClick = vm::closeHistory) { Text("Înapoi") }
            }
        }
        item {
            Card(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(14.dp)) {
                    Stat("Călătorii", "${totals.trips}", Modifier.weight(1f))
                    Stat("Km", "${totals.km.roundToInt()}", Modifier.weight(1f))
                    Stat("Întârziere medie", totals.avgArrivalDelayMin?.let { Format.delay((it * 60).roundToInt()) } ?: "—", Modifier.weight(1f))
                }
            }
        }
        if (perTrain.isNotEmpty()) {
            item { Text("Întârziere medie la sosire, pe tren", style = MaterialTheme.typography.titleSmall) }
            items(perTrain) { (title, n, avg) ->
                Row {
                    Text(title, Modifier.weight(1f))
                    Text("$n× · ${Format.delay((avg * 60).roundToInt())}", color = if (avg >= 10) Late else if (avg >= 2) Warn else OnTime)
                }
            }
            item { HorizontalDivider() }
        }
        if (s.history.isEmpty()) item {
            Text("Încă nicio călătorie salvată. Se salvează automat când oprești urmărirea.",
                style = MaterialTheme.typography.bodyMedium)
        }
        items(s.history) { r ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    val d = runCatching { Format.date(LocalDate.parse(r.date)) }.getOrDefault(r.date)
                    Text("${r.title} · $d", fontWeight = FontWeight.Bold)
                    Text("${r.from} → ${r.to}")
                    Text(
                        "${r.distanceKm.roundToInt()} km · max ${r.maxSpeedKmh} km/h · " +
                            "sosire ${Format.delay(r.finalDelaySec)} · medie ${Format.delay(r.avgDelaySec)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        if (s.history.isNotEmpty()) item {
            TextButton(onClick = vm::clearHistory) { Text("Șterge tot istoricul") }
        }
    }
}

@Composable
private fun Stat(label: String, value: String, modifier: Modifier) {
    Column(modifier) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, fontSize = 22.sp, fontWeight = FontWeight.Bold)
    }
}
