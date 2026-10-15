// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: GPL-3.0-or-later

package org.opensurvey.collector.instruments

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.Context
import androidx.annotation.RequiresPermission
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.opensurvey.platform.gnss.transport.BluetoothSppTransport
import java.io.IOException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

sealed interface LinkState {
    data object Idle : LinkState
    data class Connecting(val name: String) : LinkState
    data class Connected(val name: String) : LinkState
    data class Failed(val reason: String) : LinkState
}

/**
 * A line-based Bluetooth serial link to an instrument (total station, laser). Incoming lines
 * are published on [lines]; [exchange] sends a request and waits for the next line, for
 * request/reply protocols such as GeoCOM.
 */
class SerialLink(private val terminator: String = "\r\n") {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    @Volatile private var transport: BluetoothSppTransport? = null
    private val replies = LinkedBlockingQueue<String>(256)
    private val exchangeLock = Any()

    private val _state = MutableStateFlow<LinkState>(LinkState.Idle)
    val state: StateFlow<LinkState> = _state.asStateFlow()

    private val _lines = MutableSharedFlow<String>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val lines: SharedFlow<String> = _lines.asSharedFlow()

    val isConnected: Boolean get() = _state.value is LinkState.Connected

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    fun connect(context: Context, address: String, name: String) {
        disconnect()
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
            ?: run { _state.value = LinkState.Failed("No Bluetooth on this device"); return }
        val device = runCatching { adapter.getRemoteDevice(address) }.getOrElse { _state.value = LinkState.Failed("Unknown device"); return }
        val t = BluetoothSppTransport(adapter, device, name)
        transport = t
        _state.value = LinkState.Connecting(name)
        job = scope.launch {
            try {
                t.connect()
                _state.value = LinkState.Connected(name)
                val buf = ByteArray(1024)
                val line = StringBuilder()
                while (isActive) {
                    val n = t.read(buf)
                    if (n < 0) break
                    for (i in 0 until n) {
                        val c = (buf[i].toInt() and 0xFF).toChar()
                        if (c == '\n' || c == '\r') {
                            if (line.isNotEmpty()) {
                                val l = line.toString()
                                replies.offer(l)
                                _lines.tryEmit(l)
                            }
                            line.clear()
                        } else if (line.length < 1024) line.append(c)
                    }
                }
                if (_state.value is LinkState.Connected) _state.value = LinkState.Failed("Link closed")
            } catch (e: Exception) {
                if (transport === t) _state.value = LinkState.Failed(e.message ?: "Could not connect")
            } finally {
                t.close()
            }
        }
    }

    fun write(text: String) {
        val t = transport ?: throw IOException("Not connected")
        t.write((text + terminator).toByteArray(Charsets.US_ASCII))
    }

    /** Sends [request] and returns the next line received. Blocking; call off the main thread. */
    fun exchange(request: String, timeoutMillis: Long): String = synchronized(exchangeLock) {
        if (!isConnected) throw IOException("Instrument not connected")
        replies.clear()
        write(request)
        replies.poll(timeoutMillis, TimeUnit.MILLISECONDS) ?: throw IOException("No answer from the instrument")
    }

    fun disconnect() {
        val t = transport
        transport = null
        t?.close()
        job?.cancel()
        job = null
        _state.value = LinkState.Idle
    }
}
