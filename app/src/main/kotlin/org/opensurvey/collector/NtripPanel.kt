// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: GPL-3.0-or-later

package org.opensurvey.collector

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.opensurvey.core.nmea.GnssState
import org.opensurvey.platform.gnss.GnssHub
import org.opensurvey.platform.ntrip.Ecef
import org.opensurvey.platform.ntrip.NtripConfig
import org.opensurvey.platform.ntrip.NtripState
import org.opensurvey.platform.ntrip.NtripStats
import org.opensurvey.platform.ntrip.NtripVersion
import org.opensurvey.platform.ntrip.Rtcm3Monitor
import org.opensurvey.platform.ntrip.SourceTable
import org.opensurvey.platform.ntrip.SourceTableEntry
import java.util.Locale

/** NTRIP corrections: caster settings, mountpoint finder, and live correction status. */
@Composable
fun NtripPanel(gnss: GnssState) {
    val context = LocalContext.current
    val state by GnssHub.ntripState.collectAsStateWithLifecycle(NtripState.Idle)
    val stats by GnssHub.ntripStats.collectAsStateWithLifecycle(NtripStats())
    var editing by remember { mutableStateOf(false) }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("RTK corrections (NTRIP)", style = MaterialTheme.typography.titleMedium)
            val running = state !is NtripState.Idle && state !is NtripState.Stopped
            if (running && !editing) {
                NtripStatus(state, stats, gnss)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { GnssHub.stopCorrections(context) }) { Text("Stop") }
                    TextButton(onClick = { editing = true }) { Text("Change settings") }
                }
            } else {
                (state as? NtripState.Stopped)?.let {
                    Text(it.reason, color = MaterialTheme.colorScheme.error)
                }
                NtripForm(
                    initial = remember { GnssHub.savedNtripConfig(context) },
                    rover = gnss,
                    onStart = { config ->
                        GnssHub.startCorrections(context, config)
                        editing = false
                    },
                    onCancel = if (running) ({ editing = false }) else null,
                )
            }
        }
    }
}

@Composable
private fun NtripForm(
    initial: NtripConfig?,
    rover: GnssState,
    onStart: (NtripConfig) -> Unit,
    onCancel: (() -> Unit)?,
) {
    var host by remember { mutableStateOf(initial?.host.orEmpty()) }
    var port by remember { mutableStateOf((initial?.port ?: 2101).toString()) }
    var mount by remember { mutableStateOf(initial?.mountpoint.orEmpty()) }
    var user by remember { mutableStateOf(initial?.username.orEmpty()) }
    var pass by remember { mutableStateOf(initial?.password.orEmpty()) }
    var v2 by remember { mutableStateOf(initial?.version != NtripVersion.V1) }
    var tls by remember { mutableStateOf(initial?.useTls ?: false) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    var mounts by remember { mutableStateOf<List<SourceTableEntry>>(emptyList()) }
    val scope = rememberCoroutineScope()

    fun build(mountpoint: String): NtripConfig? = try {
        NtripConfig(
            host = host.trim(),
            port = port.trim().toIntOrNull() ?: -1,
            mountpoint = mountpoint.trim(),
            username = user.trim(),
            password = pass,
            useTls = tls,
            version = if (v2) NtripVersion.V2 else NtripVersion.V1,
        ).also { error = null }
    } catch (e: IllegalArgumentException) {
        error = e.message
        null
    }

    OutlinedTextField(host, { host = it }, Modifier.fillMaxWidth(), label = { Text("Caster host") }, singleLine = true)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            port, { port = it }, Modifier.width(110.dp), label = { Text("Port") }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        )
        Text("v2")
        Switch(checked = v2, onCheckedChange = { v2 = it })
        Text("TLS")
        Switch(checked = tls, onCheckedChange = { tls = it })
    }
    OutlinedTextField(user, { user = it }, Modifier.fillMaxWidth(), label = { Text("Username") }, singleLine = true)
    OutlinedTextField(
        pass, { pass = it }, Modifier.fillMaxWidth(), label = { Text("Password") }, singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
    )
    OutlinedTextField(mount, { mount = it }, Modifier.fillMaxWidth(), label = { Text("Mountpoint") }, singleLine = true)

    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(
            enabled = !loading,
            onClick = {
                val cfg = build("") ?: return@OutlinedButton
                loading = true
                scope.launch {
                    val result = withContext(Dispatchers.IO) { runCatching { SourceTable.fetch(cfg) } }
                    loading = false
                    result.onSuccess { list ->
                        mounts = list
                        if (list.isEmpty()) error = "The caster returned no mountpoints"
                    }.onFailure { error = it.message ?: "Could not reach the caster" }
                }
            },
        ) { Text(if (loading) "Searching…" else "Find mountpoints") }
        Button(onClick = {
            if (mount.isBlank()) {
                error = "Choose a mountpoint"
                return@Button
            }
            build(mount)?.let(onStart)
        }) { Text("Start") }
        if (onCancel != null) TextButton(onClick = onCancel) { Text("Cancel") }
    }

    if (mounts.isNotEmpty()) {
        val lat = rover.latitude
        val lon = rover.longitude
        val sorted = if (lat != null && lon != null) {
            mounts.sortedBy { it.distanceKmTo(lat, lon) ?: Double.MAX_VALUE }
        } else mounts.sortedBy { it.mountpoint }
        Text(
            if (lat != null) "Nearest first (${mounts.size} total)" else "${mounts.size} mountpoints",
            style = MaterialTheme.typography.labelLarge,
        )
        sorted.take(25).forEach { e ->
            val km = if (lat != null && lon != null) e.distanceKmTo(lat, lon) else null
            Column(
                Modifier.fillMaxWidth().clickable {
                    mount = e.mountpoint
                    mounts = emptyList()
                }.padding(vertical = 6.dp),
            ) {
                Text(
                    e.mountpoint + (km?.let { String.format(Locale.US, "  ·  %.1f km", it) } ?: ""),
                    fontWeight = FontWeight.SemiBold,
                )
                val tags = listOfNotNull(
                    e.format.ifBlank { null },
                    e.navSystems.ifBlank { null },
                    if (e.isNetworkSolution) "network" else "single base",
                    if (e.requiresGga) "needs position" else null,
                )
                Text(tags.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
            }
            HorizontalDivider()
        }
    }
}

@Composable
private fun NtripStatus(state: NtripState, stats: NtripStats, gnss: GnssState) {
    val now by produceState(System.nanoTime() / 1_000_000) {
        while (true) {
            delay(1_000)
            value = System.nanoTime() / 1_000_000
        }
    }
    val (text, color) = when (state) {
        is NtripState.Connecting -> "Connecting to caster (attempt ${state.attempt})…" to Color(0xFF5F6368)
        is NtripState.Streaming ->
            if (state.waitingForGga) "Connected: waiting for a rover position to send" to Color(0xFFB26A00)
            else "Receiving ${state.mountpoint}" to Color(0xFF1B7F3B)
        is NtripState.Waiting -> "${state.reason}. Retrying in ${state.retryInMillis / 1000} s" to Color(0xFFB3261E)
        is NtripState.Stopped -> state.reason to Color(0xFFB3261E)
        NtripState.Idle -> "Off" to Color(0xFF5F6368)
    }
    Text(text, color = color, fontWeight = FontWeight.SemiBold)

    val base = stats.rtcm.base
    val baselineKm = if (base != null && gnss.latitude != null && gnss.longitude != null && gnss.ellipsoidHeight != null) {
        Ecef.fromGeodetic(gnss.latitude!!, gnss.longitude!!, gnss.ellipsoidHeight!!)
            .distanceTo(base.antennaReferencePoint) / 1000.0
    } else null

    StatusRow("Last data", stats.dataAgeSeconds(now)?.let { String.format(Locale.US, "%.0f s ago", it) } ?: "—")
    StatusRow("Received", String.format(Locale.US, "%.1f kB", stats.bytesReceived / 1024.0))
    StatusRow("Base station", base?.stationId?.toString() ?: "—")
    StatusRow("Baseline", baselineKm?.let { String.format(Locale.US, "%.2f km", it) } ?: "—")
    StatusRow("Positions sent", stats.ggaSent.toString())
    val types = stats.rtcm.messageCounts.keys.sorted()
    if (types.isNotEmpty()) {
        Text(
            types.joinToString(" · ") { "$it ${Rtcm3Monitor.describe(it)}" },
            style = MaterialTheme.typography.bodySmall,
        )
    }
    if (stats.rtcm.badCrc > 0) {
        Text("${stats.rtcm.badCrc} corrupted messages", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun StatusRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        Text(value, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium)
    }
}
