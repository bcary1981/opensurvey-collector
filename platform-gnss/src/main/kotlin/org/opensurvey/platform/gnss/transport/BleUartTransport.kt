// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: GPL-3.0-or-later

package org.opensurvey.platform.gnss.transport

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import android.util.Log
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/**
 * Bluetooth Low Energy link to a receiver with a serial ("UART over BLE") service: NMEA comes
 * in as notifications, RTCM and commands go out as writes.
 *
 * Known serial services are preferred (Nordic UART, u-blox SPS, Microchip/ISSC transparent
 * UART, TI/HM-10 FFE0); any other vendor service with a notify and a write characteristic is
 * used as a fallback, so receivers with their own BLE serial service still work.
 */
@SuppressLint("MissingPermission") // callers hold BLUETOOTH_CONNECT
class BleUartTransport(
    private val context: Context,
    private val device: BluetoothDevice,
    private val displayName: String,
) : GnssTransport {
    private val pipe = StreamPipe()
    private val ready = CountDownLatch(1)
    private val writeDone = Semaphore(0)
    @Volatile private var gatt: BluetoothGatt? = null
    @Volatile private var rx: BluetoothGattCharacteristic? = null
    @Volatile private var failure: String? = null
    @Volatile private var closed = false
    @Volatile private var mtu = 23
    @Volatile private var serviceName = "BLE"

    override val description: String get() = "$displayName ($serviceName ${device.address})"

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            when {
                newState == BluetoothProfile.STATE_CONNECTED -> if (!g.requestMtu(247)) g.discoverServices()
                newState == BluetoothProfile.STATE_DISCONNECTED -> {
                    failure = failure ?: "BLE link closed (status $status)"
                    ready.countDown()
                    pipe.close()
                }
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, newMtu: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) mtu = newMtu
            g.discoverServices()
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) return fail("Service discovery failed ($status)")
            val pick = choose(g.services.orEmpty()) ?: return fail("No serial (UART) service on this BLE device")
            val (svc, notify, write) = pick
            serviceName = KNOWN[svc.uuid] ?: "BLE serial"
            rx = write
            g.setCharacteristicNotification(notify, true)
            val cccd = notify.getDescriptor(CCCD) ?: run { ready.countDown(); return }
            val value = if (notify.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0) BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            else BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
            if (Build.VERSION.SDK_INT >= 33) g.writeDescriptor(cccd, value)
            else @Suppress("DEPRECATION") run { cccd.value = value; g.writeDescriptor(cccd) }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            if (d.uuid == CCCD) ready.countDown()
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            pipe.push(value.copyOf())
        }

        @Deprecated("Android 12 and lower")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            @Suppress("DEPRECATION")
            if (Build.VERSION.SDK_INT < 33) c.value?.let { pipe.push(it.copyOf()) }
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            writeDone.release()
        }
    }

    private fun fail(why: String) {
        failure = why
        ready.countDown()
    }

    @Throws(IOException::class)
    override fun connect() {
        if (closed) throw IOException("Transport closed")
        gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
            ?: throw IOException("Could not open a BLE connection")
        if (!ready.await(20, TimeUnit.SECONDS)) throw IOException("BLE device didn't answer in 20 s")
        failure?.let { throw IOException(it) }
        if (rx == null) throw IOException("No serial service found")
        Log.i(TAG, "BLE serial ready on ${device.address} via $serviceName, MTU $mtu")
    }

    override fun read(buffer: ByteArray): Int = pipe.read(buffer)

    @Throws(IOException::class)
    override fun write(bytes: ByteArray) {
        val g = gatt ?: throw IOException("Not connected")
        val c = rx ?: throw IOException("Not connected")
        val chunk = (mtu - 3).coerceAtLeast(20)
        val noResponse = c.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0
        val type = if (noResponse) BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE else BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        synchronized(this) {
            var off = 0
            while (off < bytes.size) {
                val part = bytes.copyOfRange(off, minOf(bytes.size, off + chunk))
                writeDone.drainPermits()
                val ok = if (Build.VERSION.SDK_INT >= 33) {
                    g.writeCharacteristic(c, part, type) == BluetoothStatusCodes.SUCCESS
                } else @Suppress("DEPRECATION") run {
                    c.writeType = type
                    c.value = part
                    g.writeCharacteristic(c)
                }
                if (!ok) throw IOException("BLE write refused")
                // One GATT operation at a time: wait for the stack before the next piece.
                if (!writeDone.tryAcquire(2, TimeUnit.SECONDS)) throw IOException("BLE write timed out")
                off += part.size
            }
        }
    }

    override fun close() {
        closed = true
        pipe.close()
        ready.countDown()
        runCatching { gatt?.disconnect() }
        runCatching { gatt?.close() }
        gatt = null
    }

    companion object {
        private const val TAG = "BleUartTransport"
        private val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        /** Serial-over-BLE services used by GNSS receivers and their Bluetooth modules. */
        val KNOWN: Map<UUID, String> = mapOf(
            UUID.fromString("6e400001-b5a3-f393-e0a9-e50e24dcca9e") to "Nordic UART",
            UUID.fromString("2456e1b9-26e2-8f83-e744-f34f01e9d701") to "u-blox SPS",
            UUID.fromString("49535343-fe7d-4ae5-8fa9-9fafd205e455") to "Microchip UART",
            UUID.fromString("0000ffe0-0000-1000-8000-00805f9b34fb") to "BLE serial (FFE0)",
        )

        /** Standard Bluetooth SIG services (0x18xx) are never the data channel. */
        private fun isStandard(u: UUID) = u.toString().let { it.startsWith("000018") && it.endsWith("-0000-1000-8000-00805f9b34fb") }

        private fun choose(services: List<BluetoothGattService>): Triple<BluetoothGattService, BluetoothGattCharacteristic, BluetoothGattCharacteristic>? {
            val ordered = services.filter { it.uuid in KNOWN } + services.filter { it.uuid !in KNOWN && !isStandard(it.uuid) }
            for (s in ordered) {
                val notify = s.characteristics.firstOrNull { it.properties and (BluetoothGattCharacteristic.PROPERTY_NOTIFY or BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0 } ?: continue
                val writes = s.characteristics.filter { it.properties and (BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0 }
                val write = writes.firstOrNull { it.uuid != notify.uuid } ?: writes.firstOrNull() ?: continue
                return Triple(s, notify, write)
            }
            return null
        }
    }
}
