// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: GPL-3.0-or-later

package org.opensurvey.collector.instruments

import android.annotation.SuppressLint
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.opensurvey.collector.session.JobSession
import org.opensurvey.collector.ui.PointPicker
import java.util.Locale
import kotlin.math.abs

/**
 * Total station (Leica GeoCOM over Bluetooth): set up on a backsight or by resection, measure
 * and store points, and stake with turn-to-point on motorised instruments.
 */
@SuppressLint("MissingPermission") // devices are listed only once BLUETOOTH_CONNECT is granted (Receiver tab)
@Composable
fun TotalStationScreen(vm: TotalStationViewModel, devices: List<Pair<String, String>>) {
    val context = LocalContext.current
    val link by TotalStation.link.state.collectAsStateWithLifecycle()
    val setup by vm.setup.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val points by JobSession.points.collectAsStateWithLifecycle()
    val store by JobSession.store.collectAsStateWithLifecycle()
    val conv by JobSession.converter.collectAsStateWithLifecycle()
    val sym = conv?.system?.unit?.symbol ?: ""
    LaunchedEffect(store) { vm.load() }

    var station by rememberSaveable { mutableStateOf("") }
    var hi by rememberSaveable { mutableStateOf("1.500") }
    var scale by rememberSaveable { mutableStateOf("1.00000000") }
    var resection by rememberSaveable { mutableStateOf(false) }
    var bs by rememberSaveable { mutableStateOf("") }
    var ht by rememberSaveable { mutableStateOf("1.800") }
    var code by rememberSaveable { mutableStateOf("") }
    var target by rememberSaveable { mutableStateOf("") }
    var rsPoint by rememberSaveable { mutableStateOf("") }
    var stationName by rememberSaveable { mutableStateOf("") }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Total station", style = MaterialTheme.typography.headlineSmall)
        if (store == null) { Text("Open a job on the Measure tab first."); return@Column }

        // Connection
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                when (val s = link) {
                    is LinkState.Connected -> Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Connected: ${s.name}", modifier = Modifier.weight(1f))
                        TextButton(onClick = { TotalStation.link.disconnect() }) { Text("Disconnect") }
                    }
                    is LinkState.Connecting -> Text("Connecting to ${s.name}…")
                    else -> {
                        (s as? LinkState.Failed)?.let { Text(it.reason, color = MaterialTheme.colorScheme.error) }
                        Text("Leica instruments with GeoCOM over Bluetooth (TS/TM/TPS series). Pair it in Android settings first.", style = MaterialTheme.typography.bodySmall)
                        if (devices.isEmpty()) Text("No paired devices (or Bluetooth permission not granted on the Receiver tab).", style = MaterialTheme.typography.bodySmall)
                        devices.forEach { (name, address) ->
                            OutlinedButton(onClick = { TotalStation.link.connect(context, address, name) }, modifier = Modifier.fillMaxWidth()) { Text("Connect $name") }
                        }
                    }
                }
            }
        }

        // Setup
        Text("Station setup", fontWeight = FontWeight.SemiBold)
        setup?.let { a ->
            Text(
                "In use: ${a.stationName} (${a.how}) · HI %.3f · scale %.8f".format(Locale.US, a.setup.instrumentHeight, a.setup.scale),
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(!resection, { resection = false }, { Text("Known station + backsight") })
            FilterChip(resection, { resection = true }, { Text("Resection") })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!resection) PointPicker("Station", station, points, Modifier.weight(1f)) { station = it }
            Num("HI ($sym)", hi, Modifier.weight(1f)) { hi = it }
            Num("Scale factor", scale, Modifier.weight(1f)) { scale = it }
        }
        if (!resection && station.isNotBlank()) {
            TextButton(onClick = { vm.combinedFactorAt(station)?.let { scale = "%.8f".format(Locale.US, it) } }) { Text("Use the combined grid factor at $station") }
        }
        if (!resection) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                PointPicker("Backsight", bs, points, Modifier.weight(1f)) { bs = it }
                Num("Target ht", ht, Modifier.weight(0.6f)) { ht = it }
            }
            Button(
                enabled = !busy && link is LinkState.Connected,
                onClick = { vm.measureBacksight(station, hi.toDoubleOrNull() ?: 0.0, bs, ht.toDoubleOrNull() ?: 0.0, scale.toDoubleOrNull() ?: 1.0) },
            ) { Text("Measure backsight") }
            val chk by vm.backsight.collectAsStateWithLifecycle()
            chk?.let { c ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Text("Orientation %.5f°".format(Locale.US, c.orientation), fontFamily = FontFamily.Monospace)
                        c.distanceError?.let { Text("Distance check %+.3f %s".format(Locale.US, it, sym), fontFamily = FontFamily.Monospace) }
                        c.elevationError?.let { Text("Height check %+.3f %s".format(Locale.US, it, sym), fontFamily = FontFamily.Monospace) }
                        Button(onClick = vm::acceptBacksight) { Text("Accept setup") }
                    }
                }
            }
        } else {
            val readings by vm.resectionReadings.collectAsStateWithLifecycle()
            val res by vm.resection.collectAsStateWithLifecycle()
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                PointPicker("Known point", rsPoint, points, Modifier.weight(1f)) { rsPoint = it }
                Num("Target ht", ht, Modifier.weight(0.6f)) { ht = it }
            }
            Button(enabled = !busy && link is LinkState.Connected, onClick = { vm.measureResectionPoint(rsPoint, ht.toDoubleOrNull() ?: 0.0); rsPoint = "" }) { Text("Measure to known point") }
            readings.forEach { (n, r) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("$n  Hz %.4f°  SD %.3f".format(Locale.US, r.hz, r.slopeDistance ?: 0.0), fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f))
                    TextButton(onClick = { vm.removeResectionPoint(n) }) { Text("Remove") }
                }
            }
            OutlinedButton(enabled = readings.size >= 2, onClick = { vm.solveResection(hi.toDoubleOrNull() ?: 0.0, scale.toDoubleOrNull() ?: 1.0) }) { Text("Solve resection") }
            res?.let { r ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("Station N %.3f E %.3f%s".format(Locale.US, r.setup.station.n, r.setup.station.e, r.setup.station.z?.let { " Z %.3f".format(Locale.US, it) } ?: ""), fontFamily = FontFamily.Monospace)
                        r.residuals.forEach { (n, dir, dist) ->
                            Text("%-8s %+6.1f\"  %s".format(Locale.US, n, dir, dist?.let { "%+.3f".format(Locale.US, it) } ?: "—"), fontFamily = FontFamily.Monospace)
                        }
                        Text("Fit σ₀ %.2f (about 1 is as expected)".format(Locale.US, r.sigma0), style = MaterialTheme.typography.bodySmall)
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(stationName, { stationName = it }, Modifier.weight(1f), label = { Text("Store station as") }, singleLine = true,
                                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters))
                            Button(onClick = { vm.acceptResection(stationName) }) { Text("Accept") }
                        }
                    }
                }
            }
        }

        // Measure
        Text("Measure", fontWeight = FontWeight.SemiBold)
        val next by JobSession.nextPointName.collectAsStateWithLifecycle()
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(code, { code = it }, Modifier.weight(1f), label = { Text("Code") }, singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters))
            Num("Target ht", ht, Modifier.weight(0.6f)) { ht = it }
        }
        Button(
            enabled = !busy && setup != null && link is LinkState.Connected,
            onClick = { vm.measureAndStore(code, ht.toDoubleOrNull() ?: 0.0) },
            modifier = Modifier.fillMaxWidth().height(56.dp),
        ) { Text("Measure $next", fontSize = 18.sp) }

        // Stake
        Text("Stake", fontWeight = FontWeight.SemiBold)
        PointPicker("Point to stake", target, points, Modifier.fillMaxWidth()) { target = it }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(enabled = !busy && setup != null && link is LinkState.Connected, onClick = { vm.turnTo(target, ht.toDoubleOrNull() ?: 0.0) }) { Text("Turn to point") }
            Button(enabled = !busy && setup != null && link is LinkState.Connected, onClick = { vm.measureStake(target, ht.toDoubleOrNull() ?: 0.0) }) { Text("Measure prism") }
        }
        val st by vm.stake.collectAsStateWithLifecycle()
        st?.let { s ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    val big: @Composable (String) -> Unit = { t -> Text(t, fontSize = 24.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace) }
                    big((if (s.goOut >= 0) "Out " else "In ") + "%.3f %s".format(Locale.US, abs(s.goOut), sym))
                    big((if (s.goRight >= 0) "Right " else "Left ") + "%.3f %s".format(Locale.US, abs(s.goRight), sym))
                    s.deltas.cutFill?.let { big((if (it >= 0) "Cut " else "Fill ") + "%.3f %s".format(Locale.US, abs(it), sym)) }
                    Text("Directions as seen from the instrument. To ${s.target.name}: %.3f %s".format(Locale.US, s.deltas.horizontalDistance, sym), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        val last by vm.last.collectAsStateWithLifecycle()
        last?.let { Text("Last reading: Hz %.5f°  V %.5f°  SD %s".format(Locale.US, it.hz, it.zenith, it.slopeDistance?.let { d -> "%.4f m".format(Locale.US, d) } ?: "—"), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace) }

        message?.let { (text, ok) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(text, color = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
                TextButton(onClick = vm::dismiss) { Text("OK") }
            }
        }
        Text(
            "Instrument distances are converted to the job unit; heights are in the job unit. " +
                "The scale factor turns measured ground distances into grid; use 1 for a ground (local) job.",
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun Num(label: String, value: String, modifier: Modifier, onChange: (String) -> Unit) {
    OutlinedTextField(value, onChange, modifier, label = { Text(label) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
}
