// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: GPL-3.0-or-later

package org.opensurvey.collector

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.viewmodel.compose.viewModel
import org.opensurvey.collector.about.AboutScreen
import org.opensurvey.collector.measure.MeasureScreen
import org.opensurvey.collector.measure.MeasureViewModel
import org.opensurvey.collector.cogo.CogoScreen
import org.opensurvey.collector.cogo.CogoViewModel
import org.opensurvey.collector.session.JobSession
import org.opensurvey.collector.map.MapScreen
import org.opensurvey.collector.map.MapViewModel
import org.opensurvey.collector.stakeout.StakeoutScreen
import org.opensurvey.collector.stakeout.StakeoutViewModel
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.opensurvey.core.nmea.FixQuality
import org.opensurvey.core.nmea.GnssState
import org.opensurvey.core.nmea.NmeaStreamParser
import org.opensurvey.platform.gnss.ConnectionState
import org.opensurvey.platform.gnss.GnssHub
import java.util.Locale

/**
 * "Float" demo screen: pick a paired receiver, connect, start NTRIP, watch the solution go to float and fixed.
 * Placeholder UI until the map workspace lands; the readouts here become the bottom panel.
 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { MaterialTheme { AppRoot() } }
    }
}

private fun requiredPermissions(): Array<String> = buildList {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        add(Manifest.permission.BLUETOOTH_CONNECT)
        add(Manifest.permission.BLUETOOTH_SCAN)
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
}.toTypedArray()

private fun Context.missingPermissions(): List<String> = requiredPermissions().filter {
    ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
}

private data class PairedReceiver(val name: String, val address: String)

@SuppressLint("MissingPermission") // only called once BLUETOOTH_CONNECT is granted
private fun Context.pairedDevices(): List<PairedReceiver> {
    if (!GnssHub.hasConnectPermission(this)) return emptyList()
    val adapter = getSystemService(BluetoothManager::class.java)?.adapter ?: return emptyList()
    return adapter.bondedDevices.orEmpty()
        .map { PairedReceiver(it.name ?: it.address, it.address) }
        .sortedBy { it.name.lowercase() }
}

private enum class Screen(val label: String) { RECEIVER("Receiver"), MAP("Map"), MEASURE("Measure"), STAKE("Stake"), COGO("COGO"), PIPE("Pipe Ledger"), TS("Total station"), ABOUT("About") }

@Composable
private fun AppRoot() {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    // View models live as long as the activity, so switching tabs never loses work in progress.
    val measureVm: MeasureViewModel = viewModel()
    val stakeVm: StakeoutViewModel = viewModel()
    val cogoVm: CogoViewModel = viewModel()
    val mapVm: MapViewModel = viewModel()
    val tsVm: org.opensurvey.collector.instruments.TotalStationViewModel = viewModel()
    val pipeVm: org.opensurvey.collector.pipeline.PipelineViewModel = viewModel()
    val context = LocalContext.current
    val stake: (String) -> Unit = { name ->
        JobSession.stakeTarget.value = name
        tab = Screen.STAKE.ordinal
    }
    Scaffold { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            ScrollableTabRow(selectedTabIndex = tab, edgePadding = 0.dp) {
                Screen.entries.forEach { s ->
                    Tab(selected = tab == s.ordinal, onClick = { tab = s.ordinal }, text = { Text(s.label) })
                }
            }
            when (Screen.entries[tab]) {
                Screen.RECEIVER -> StatusScreen()
                Screen.MAP -> MapScreen(mapVm, onStake = stake)
                Screen.MEASURE -> MeasureScreen(measureVm, onStake = stake) // scrolls itself (lazy list of points)
                Screen.STAKE -> StakeoutScreen(stakeVm)
                Screen.COGO -> CogoScreen(cogoVm)
                Screen.PIPE -> org.opensurvey.collector.pipeline.PipelineScreen(pipeVm)
                Screen.TS -> org.opensurvey.collector.instruments.TotalStationScreen(tsVm, remember(tab) { context.pairedDevices().map { it.name to it.address } })
                Screen.ABOUT -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
                    AboutScreen()
                }
            }
        }
    }
}

@Composable
private fun StatusScreen() {
    val context = LocalContext.current
    var missing by remember { mutableStateOf(context.missingPermissions()) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        missing = context.missingPermissions()
    }
    val connection by GnssHub.connection.collectAsStateWithLifecycle(ConnectionState.Idle)
    val gnss by GnssHub.gnss.collectAsStateWithLifecycle(GnssState())
    val stats by GnssHub.stats.collectAsStateWithLifecycle(NmeaStreamParser.Stats(0, 0, 0, 0, 0))

    run {
        Column(
            Modifier.fillMaxSize().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Receiver", style = MaterialTheme.typography.headlineSmall)
            ConnectionBanner(connection)

            when {
                missing.any { it != Manifest.permission.POST_NOTIFICATIONS } -> {
                    Text("Bluetooth permission is needed to talk to your receiver.")
                    Button(onClick = { launcher.launch(requiredPermissions()) }) { Text("Grant permission") }
                }
                connection == ConnectionState.Idle -> DevicePicker(context.pairedDevices()) { address ->
                    GnssHub.connect(context, address)
                }
                else -> Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    OutlinedButton(onClick = { GnssHub.disconnect(context) }) { Text("Disconnect") }
                    Readouts(gnss, stats)
                    NtripPanel(gnss)
                    val devices = remember { context.pairedDevices().map { it.name to it.address } }
                    org.opensurvey.collector.locator.LocatorPanel(devices)
                    org.opensurvey.collector.instruments.LaserPanel(devices)
                    org.opensurvey.collector.instruments.BaseRelayPanel()
                }
            }
        }
    }
}

@Composable
private fun ConnectionBanner(state: ConnectionState) {
    val text = when (state) {
        ConnectionState.Idle -> "Not connected"
        is ConnectionState.Connecting -> "Connecting… (attempt ${state.attempt})"
        is ConnectionState.Connected -> "Connected: ${state.description}"
        is ConnectionState.Waiting -> "Link lost (${state.reason}). Retrying in ${state.retryInMillis / 1000.0} s"
    }
    Text(text, style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun DevicePicker(devices: List<PairedReceiver>, onConnect: (String) -> Unit) {
    if (devices.isEmpty()) {
        Text("No paired devices. Pair your receiver in Android Bluetooth settings first, then come back.")
        return
    }
    Text("Paired devices", style = MaterialTheme.typography.titleMedium)
    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(devices, key = { it.address }) { d ->
            Card(onClick = { onConnect(d.address) }, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text(d.name, fontWeight = FontWeight.SemiBold)
                    Text(d.address, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

private fun fixColor(q: FixQuality): Color = when (q) {
    FixQuality.RTK_FIXED -> Color(0xFF1B7F3B)
    FixQuality.RTK_FLOAT -> Color(0xFFB26A00)
    FixQuality.INVALID, FixQuality.UNKNOWN -> Color(0xFFB3261E)
    else -> Color(0xFF5F6368)
}

@Composable
private fun Readouts(s: GnssState, stats: NmeaStreamParser.Stats) {
    fun f(v: Double?, digits: Int, unit: String = "") =
        v?.let { String.format(Locale.US, "%.${digits}f", it) + unit } ?: "—"

    Text(
        s.fixQuality.label,
        color = fixColor(s.fixQuality),
        fontSize = 28.sp,
        fontWeight = FontWeight.Bold,
    )
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            ReadoutRow("Latitude", f(s.latitude, 9, "°"))
            ReadoutRow("Longitude", f(s.longitude, 9, "°"))
            ReadoutRow("Ellipsoid ht", f(s.ellipsoidHeight, 3, " m"))
            HorizontalDivider()
            ReadoutRow("H precision (1σ)", f(s.horizontalSigma, 3, " m") + if (s.precisionMatchesEpoch) "" else " (stale)")
            ReadoutRow("V precision (1σ)", f(s.sigmaHeight, 3, " m"))
            ReadoutRow("PDOP / HDOP", "${f(s.pdop, 1)} / ${f(s.hdop, 1)}")
            ReadoutRow("Satellites used", s.satellitesUsed?.toString() ?: "—")
            ReadoutRow("Correction age", f(s.correctionAgeSeconds, 1, " s"))
            ReadoutRow("Base ID", s.baseStationId ?: "—")
            ReadoutRow("UTC", s.epochTime?.toString() ?: "—")
        }
    }
    Text(
        "Sentences ok ${stats.accepted} · bad checksum ${stats.badChecksum} · dropped ${stats.droppedFragments}",
        style = MaterialTheme.typography.bodySmall,
    )
}

@Composable
private fun ReadoutRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        Text(value, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium)
    }
}
