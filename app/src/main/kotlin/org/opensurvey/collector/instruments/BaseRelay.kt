// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: GPL-3.0-or-later

package org.opensurvey.collector.instruments

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.opensurvey.platform.gnss.GnssHub
import org.opensurvey.platform.gnss.SecretBox
import org.opensurvey.platform.ntrip.NtripServer
import org.opensurvey.platform.ntrip.NtripServerConfig
import org.opensurvey.platform.ntrip.NtripServerStats
import org.opensurvey.platform.ntrip.NtripState
import org.opensurvey.platform.ntrip.NtripVersion
import org.opensurvey.platform.ntrip.Rtcm3Framer

/**
 * Base station relay: the receiver on the Receiver tab is a base sending RTCM 3; every frame
 * it sends is pushed to an NTRIP caster, where rovers anywhere can pick it up.
 */
object BaseRelay {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var server: NtripServer? = null
    private var watch: Job? = null

    private val _state = MutableStateFlow<NtripState>(NtripState.Idle)
    val state: StateFlow<NtripState> = _state.asStateFlow()
    private val _stats = MutableStateFlow(NtripServerStats())
    val stats: StateFlow<NtripServerStats> = _stats.asStateFlow()

    @Synchronized
    fun start(config: NtripServerConfig) {
        stop()
        val s = NtripServer(scope, config)
        server = s
        watch = scope.launch {
            launch { s.state.collect { _state.value = it } }
            launch { s.stats.collect { _stats.value = it } }
            // Re-attach to each receiver connection (the manager changes on reconnect).
            GnssHub.manager.collect { m ->
                val framer = Rtcm3Framer()
                m?.rawTap = { b, o, n -> synchronized(framer) { framer.feed(b, o, n) }.forEach(s::send) }
            }
        }
        s.start()
    }

    @Synchronized
    fun stop() {
        GnssHub.manager.value?.rawTap = null
        watch?.cancel()
        watch = null
        server?.stop()
        server = null
        _state.value = NtripState.Idle
    }

    private const val PREFS = "base_relay"

    fun saved(context: Context): NtripServerConfig? {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val host = p.getString("host", null) ?: return null
        return runCatching {
            NtripServerConfig(
                host, p.getInt("port", 2101), p.getString("mount", "").orEmpty(),
                p.getString("password", null)?.let { SecretBox.decrypt(it) }.orEmpty(),
                p.getString("user", "").orEmpty(),
                if (p.getString("version", "V1") == "V2") NtripVersion.V2 else NtripVersion.V1,
            )
        }.getOrNull()
    }

    fun save(context: Context, c: NtripServerConfig) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("host", c.host).putInt("port", c.port).putString("mount", c.mountpoint)
            .putString("password", SecretBox.encrypt(c.password)).putString("user", c.username)
            .putString("version", c.version.name).apply()
    }
}

@Composable
fun BaseRelayPanel() {
    val context = LocalContext.current
    val state by BaseRelay.state.collectAsStateWithLifecycle()
    val stats by BaseRelay.stats.collectAsStateWithLifecycle()
    val saved = remember { BaseRelay.saved(context) }
    var host by remember { mutableStateOf(saved?.host.orEmpty()) }
    var port by remember { mutableStateOf((saved?.port ?: 2101).toString()) }
    var mount by remember { mutableStateOf(saved?.mountpoint.orEmpty()) }
    var password by remember { mutableStateOf(saved?.password.orEmpty()) }
    var user by remember { mutableStateOf(saved?.username.orEmpty()) }
    var v2 by remember { mutableStateOf(saved?.version == NtripVersion.V2) }
    var error by remember { mutableStateOf<String?>(null) }
    var open by remember { mutableStateOf(state !is NtripState.Idle) }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Base station relay", fontWeight = FontWeight.SemiBold)
            if (!open && state is NtripState.Idle) {
                Text("Use the connected receiver as a base and send its corrections to an NTRIP caster.", style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = { open = true }) { Text("Set up relay") }
                return@Column
            }
            val running = state !is NtripState.Idle
            Text(
                when (val s = state) {
                    NtripState.Idle -> "Not relaying"
                    is NtripState.Connecting -> "Connecting to the caster…"
                    is NtripState.Streaming -> "Relaying to ${s.mountpoint}: ${stats.framesSent} frames, ${stats.bytesSent / 1024} KB" +
                        if (stats.framesDropped > 0) " (${stats.framesDropped} dropped)" else ""
                    is NtripState.Waiting -> "${s.reason}. Retrying in ${s.retryInMillis / 1000} s"
                    is NtripState.Stopped -> s.reason
                },
                fontFamily = FontFamily.Monospace,
            )
            if (!running) {
                OutlinedTextField(host, { host = it }, Modifier.fillMaxWidth(), label = { Text("Caster host") }, singleLine = true)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(port, { port = it }, Modifier.weight(0.4f), label = { Text("Port") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    OutlinedTextField(mount, { mount = it }, Modifier.weight(0.6f), label = { Text("Mountpoint") }, singleLine = true)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(!v2, { v2 = false }, { Text("NTRIP 1 (password)") })
                    FilterChip(v2, { v2 = true }, { Text("NTRIP 2 (user + password)") })
                }
                if (v2) OutlinedTextField(user, { user = it }, Modifier.fillMaxWidth(), label = { Text("User") }, singleLine = true)
                OutlinedTextField(password, { password = it }, Modifier.fillMaxWidth(), label = { Text("Password") }, singleLine = true, visualTransformation = PasswordVisualTransformation())
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                Button(onClick = {
                    error = null
                    val c = runCatching {
                        NtripServerConfig(host.trim(), port.toIntOrNull() ?: 0, mount.trim(), password, user.trim(), if (v2) NtripVersion.V2 else NtripVersion.V1)
                    }.getOrElse { error = it.message; return@Button }
                    BaseRelay.save(context, c)
                    BaseRelay.start(c)
                }) { Text("Start relay") }
                Text("Set the receiver to output RTCM 3 (e.g. 1005, 1074/1084/1094/1124 or 1077…, 1230) on its Bluetooth port.", style = MaterialTheme.typography.bodySmall)
            } else {
                OutlinedButton(onClick = { BaseRelay.stop() }) { Text("Stop relay") }
            }
        }
    }
}
