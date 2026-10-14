// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: GPL-3.0-or-later

package org.opensurvey.platform.gnss.transport

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import android.util.Log
import androidx.annotation.RequiresPermission
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

/**
 * Bluetooth Classic Serial Port Profile (RFCOMM) link to a paired receiver.
 *
 * Receivers vary in how they advertise SPP, so [connect] tries, in order:
 * 1. secure RFCOMM via SDP lookup of the SPP UUID (the normal path),
 * 2. insecure RFCOMM via the same UUID (some receivers pair without bonding keys),
 * 3. RFCOMM channel 1 directly (older receivers with broken SDP records).
 *
 * Single-use: after [close], create a new instance to reconnect.
 */
class BluetoothSppTransport(
    private val adapter: BluetoothAdapter,
    private val device: BluetoothDevice,
    private val displayName: String,
) : GnssTransport {

    @Volatile private var socket: BluetoothSocket? = null
    @Volatile private var input: InputStream? = null
    @Volatile private var output: OutputStream? = null
    @Volatile private var closed = false
    private val writeLock = Any()

    override val description: String
        get() = "$displayName (SPP ${device.address})"

    // Callers must hold BLUETOOTH_CONNECT (API 31+); the socket factories inside the
    // lambdas below are covered by this requirement, which lint can't see through.
    @SuppressLint("MissingPermission")
    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    @Throws(IOException::class)
    override fun connect() {
        if (closed) throw IOException("Transport closed")
        // Discovery slows RFCOMM connects badly; stop it if it's running.
        try {
            adapter.cancelDiscovery()
        } catch (_: SecurityException) {
            // BLUETOOTH_SCAN not granted: connect still works, only slower if discovery is active.
        }

        val attempts: List<Pair<String, () -> BluetoothSocket>> = listOf(
            "secure SPP" to { device.createRfcommSocketToServiceRecord(SPP_UUID) },
            "insecure SPP" to { device.createInsecureRfcommSocketToServiceRecord(SPP_UUID) },
            "RFCOMM channel 1" to { rfcommChannel(device, 1) },
        )

        var lastError: IOException? = null
        for ((label, factory) in attempts) {
            if (closed) throw IOException("Transport closed")
            val s = try {
                factory()
            } catch (e: Exception) {
                lastError = IOException("$label: ${e.message}", e)
                continue
            }
            socket = s
            try {
                s.connect() // blocks; close() from another thread aborts it
                input = s.inputStream
                output = s.outputStream
                Log.i(TAG, "Connected to ${device.address} via $label")
                return
            } catch (e: IOException) {
                Log.w(TAG, "Connect via $label failed: ${e.message}")
                lastError = e
                runCatching { s.close() }
                socket = null
            }
        }
        throw lastError ?: IOException("Could not open an SPP socket")
    }

    @Throws(IOException::class)
    override fun read(buffer: ByteArray): Int {
        val stream = input ?: throw IOException("Not connected")
        return stream.read(buffer)
    }

    @Throws(IOException::class)
    override fun write(bytes: ByteArray) {
        val stream = output ?: throw IOException("Not connected")
        synchronized(writeLock) {
            stream.write(bytes)
            stream.flush()
        }
    }

    override fun close() {
        closed = true
        runCatching { input?.close() }
        runCatching { output?.close() }
        runCatching { socket?.close() }
        input = null
        output = null
        socket = null
    }

    companion object {
        private const val TAG = "SppTransport"

        /** Standard Serial Port Profile service UUID. */
        val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

        /** Hidden but long-stable API; the fallback many survey receivers need. */
        private fun rfcommChannel(device: BluetoothDevice, channel: Int): BluetoothSocket {
            val method = device.javaClass.getMethod("createRfcommSocket", Int::class.javaPrimitiveType)
            return method.invoke(device, channel) as BluetoothSocket
        }
    }
}
