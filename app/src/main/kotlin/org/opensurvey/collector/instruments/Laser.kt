// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: GPL-3.0-or-later

package org.opensurvey.collector.instruments

import android.annotation.SuppressLint
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.opensurvey.core.instruments.LaserParser
import org.opensurvey.core.instruments.LaserShot
import java.util.Locale

/** A laser rangefinder on Bluetooth. Each valid shot is published once on [shots]. */
object LaserLink {
    val link = SerialLink()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _shots = MutableSharedFlow<LaserShot>(extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val shots: SharedFlow<LaserShot> = _shots.asSharedFlow()

    private val _last = MutableStateFlow<LaserShot?>(null)
    val last: StateFlow<LaserShot?> = _last.asStateFlow()

    init {
        scope.launch {
            link.lines.collect { line ->
                LaserParser.parse(line)?.let { _last.value = it; _shots.tryEmit(it) }
            }
        }
    }
}

@SuppressLint("MissingPermission") // listed only once BLUETOOTH_CONNECT is granted
@Composable
fun LaserPanel(devices: List<Pair<String, String>>) {
    val context = LocalContext.current
    val state by LaserLink.link.state.collectAsStateWithLifecycle()
    val last by LaserLink.last.collectAsStateWithLifecycle()
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Laser rangefinder", fontWeight = FontWeight.SemiBold)
            when (val s = state) {
                is LinkState.Connected -> {
                    Text("Connected: ${s.name}. Use Measure → Laser offset, then fire the laser.")
                    OutlinedButton(onClick = { LaserLink.link.disconnect() }) { Text("Disconnect") }
                }
                is LinkState.Connecting -> Text("Connecting to ${s.name}…")
                else -> {
                    (s as? LinkState.Failed)?.let { Text(it.reason, color = MaterialTheme.colorScheme.error) }
                    Text("For offsets to things you can't occupy. Reads the common \$PLTIT,HV output.", style = MaterialTheme.typography.bodySmall)
                    devices.forEach { (name, address) ->
                        OutlinedButton(onClick = { LaserLink.link.connect(context, address, name) }, modifier = Modifier.fillMaxWidth()) { Text("Connect $name") }
                    }
                }
            }
            last?.let { l ->
                Text(
                    "HD %s  AZ %s  INC %s".format(
                        Locale.US,
                        l.horizontal?.let { "%.2f m".format(Locale.US, it) } ?: "—",
                        l.azimuth?.let { "%.1f°".format(Locale.US, it) } ?: "—",
                        l.inclination?.let { "%.1f°".format(Locale.US, it) } ?: "—",
                    ),
                    fontFamily = FontFamily.Monospace,
                )
            }
        }
    }
}
