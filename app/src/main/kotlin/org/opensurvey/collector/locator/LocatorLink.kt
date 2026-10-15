// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: GPL-3.0-or-later

package org.opensurvey.collector.locator

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Context
import androidx.annotation.RequiresPermission
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.opensurvey.core.io.LocatorFormat
import org.opensurvey.core.io.LocatorReading
import org.opensurvey.platform.gnss.transport.BluetoothSppTransport
import java.time.Instant

sealed interface LocatorState {
    data object Idle : LocatorState
    data class Connecting(val name: String) : LocatorState
    data class Connected(val name: String) : LocatorState
    data class Failed(val reason: String) : LocatorState
}

data class TimedReading(val reading: LocatorReading, val at: Instant)

/**
 * A cable and pipe locator on its own Bluetooth serial link, next to the GNSS receiver. Each
 * line it sends is read with the chosen [LocatorFormat]; the latest reading can be attached to
 * the next shot as attributes (depth, current, frequency, signal). Raw lines are kept so the
 * crew can see what the locator sends while setting the format up.
 */
object LocatorLink {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    @Volatile private var transport: BluetoothSppTransport? = null

    private val _state = MutableStateFlow<LocatorState>(LocatorState.Idle)
    val state: StateFlow<LocatorState> = _state.asStateFlow()

    private val _latest = MutableStateFlow<TimedReading?>(null)
    val latest: StateFlow<TimedReading?> = _latest.asStateFlow()

    private val _raw = MutableStateFlow<List<String>>(emptyList())
    val raw: StateFlow<List<String>> = _raw.asStateFlow()

    @Volatile var format: LocatorFormat = LocatorFormat.Labelled

    /** Readings older than this are not attached to a shot. */
    const val FRESH_SECONDS = 15L

    fun freshReading(now: Instant = Instant.now()): LocatorReading? =
        _latest.value?.takeIf { now.epochSecond - it.at.epochSecond <= FRESH_SECONDS }?.reading

    @SuppressLint("MissingPermission")
    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    fun connect(context: Context, address: String, name: String) {
        disconnect()
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
            ?: run { _state.value = LocatorState.Failed("No Bluetooth on this device"); return }
        val device = runCatching { adapter.getRemoteDevice(address) }.getOrElse {
            _state.value = LocatorState.Failed("Unknown device $address"); return
        }
        val t = BluetoothSppTransport(adapter, device, name)
        transport = t
        _state.value = LocatorState.Connecting(name)
        job = scope.launch {
            try {
                t.connect()
                _state.value = LocatorState.Connected(name)
                val buf = ByteArray(1024)
                val line = StringBuilder()
                while (isActive) {
                    val n = t.read(buf)
                    if (n < 0) break
                    for (i in 0 until n) {
                        val c = (buf[i].toInt() and 0xFF).toChar()
                        if (c == '\n' || c == '\r') {
                            if (line.isNotEmpty()) handle(line.toString())
                            line.clear()
                        } else if (line.length < 512) line.append(c)
                    }
                }
                if (_state.value is LocatorState.Connected) _state.value = LocatorState.Failed("Locator link closed")
            } catch (e: Exception) {
                if (transport === t) _state.value = LocatorState.Failed(e.message ?: "Could not connect")
            } finally {
                t.close()
            }
        }
    }

    private fun handle(line: String) {
        val clean = line.filter { it >= ' ' }.trim()
        if (clean.isEmpty()) return
        _raw.value = (_raw.value + clean).takeLast(8)
        format.parse(clean)?.let { _latest.value = TimedReading(it, Instant.now()) }
    }

    fun disconnect() {
        val t = transport
        transport = null
        t?.close()
        job?.cancel()
        job = null
        _state.value = LocatorState.Idle
    }
}
