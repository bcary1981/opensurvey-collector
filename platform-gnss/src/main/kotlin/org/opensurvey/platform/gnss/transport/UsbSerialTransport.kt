// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: GPL-3.0-or-later

package org.opensurvey.platform.gnss.transport

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import com.hoho.android.usbserial.driver.CdcAcmSerialDriver
import com.hoho.android.usbserial.driver.UsbSerialDriver
import com.hoho.android.usbserial.driver.UsbSerialPort
import com.hoho.android.usbserial.driver.UsbSerialProber
import java.io.IOException

/** USB serial devices plugged into the phone (OTG), for the connect screen. */
object UsbSerialDevices {
    const val ACTION_PERMISSION = "org.opensurvey.collector.USB_PERMISSION"

    data class Found(val key: String, val name: String, val driver: String, val hasPermission: Boolean, val device: UsbDevice)

    /** "VVVV:PPPP": stable across re-plugging, unlike the device path. */
    fun keyOf(d: UsbDevice): String = "%04X:%04X".format(d.vendorId, d.productId)

    fun list(context: Context): List<Found> {
        val manager = context.getSystemService(UsbManager::class.java) ?: return emptyList()
        return drivers(manager).map { drv ->
            val d = drv.device
            val name = listOfNotNull(d.manufacturerNameOrNull(), d.productNameOrNull()).joinToString(" ").ifBlank { keyOf(d) }
            Found(keyOf(d), name, drv.javaClass.simpleName.removeSuffix("SerialDriver"), manager.hasPermission(d), d)
        }
    }

    /** Asks Android for access; the system shows its own "Allow OpenSurvey to access…" dialog. */
    fun requestPermission(context: Context, device: UsbDevice) {
        val manager = context.getSystemService(UsbManager::class.java) ?: return
        val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        val intent = Intent(ACTION_PERMISSION).setPackage(context.packageName)
        manager.requestPermission(device, PendingIntent.getBroadcast(context, 0, intent, flags))
    }

    internal fun drivers(manager: UsbManager): List<UsbSerialDriver> {
        val known = UsbSerialProber.getDefaultProber().findAllDrivers(manager)
        val seen = known.map { it.device.deviceName }.toSet()
        // Receivers with their own vendor/product IDs usually still speak standard CDC-ACM.
        val acm = manager.deviceList.values
            .filter { it.deviceName !in seen && hasCdcData(it) }
            .map { CdcAcmSerialDriver(it) }
        return known + acm
    }

    private fun hasCdcData(d: UsbDevice) = (0 until d.interfaceCount).any { d.getInterface(it).interfaceClass == 0x0A }

    private fun UsbDevice.manufacturerNameOrNull() = runCatching { manufacturerName }.getOrNull()
    private fun UsbDevice.productNameOrNull() = runCatching { productName }.getOrNull()
}

/**
 * USB serial link (OTG cable) through usb-serial-for-android (MIT): CDC-ACM (u-blox, Septentrio,
 * most receivers' native USB), FTDI, Silicon Labs CP210x, WCH CH34x and Prolific PL2303 adapters.
 */
class UsbSerialTransport(
    private val context: Context,
    private val key: String,
    private val baud: Int,
) : GnssTransport {
    @Volatile private var port: UsbSerialPort? = null
    @Volatile private var closed = false
    @Volatile private var name = "USB"
    private val writeLock = Any()

    override val description: String get() = "$name (USB, $baud baud)"

    @Throws(IOException::class)
    override fun connect() {
        if (closed) throw IOException("Transport closed")
        val manager = context.getSystemService(UsbManager::class.java) ?: throw IOException("No USB host support")
        val all = UsbSerialDevices.drivers(manager)
        if (all.isEmpty()) throw IOException("No USB serial device plugged in")
        val drv = all.firstOrNull { key.isNotBlank() && UsbSerialDevices.keyOf(it.device) == key } ?: all.first()
        if (!manager.hasPermission(drv.device)) throw IOException("USB permission not granted: tap Connect again and allow access")
        val connection = manager.openDevice(drv.device) ?: throw IOException("Can't open the USB device")
        val p = drv.ports.firstOrNull() ?: run { connection.close(); throw IOException("USB device has no serial port") }
        try {
            p.open(connection)
            p.setParameters(baud, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE)
            runCatching { p.setDTR(true) }
            runCatching { p.setRTS(true) }
        } catch (e: Exception) {
            runCatching { p.close() }
            throw IOException("USB serial open failed: ${e.message}", e)
        }
        name = runCatching { drv.device.productName }.getOrNull() ?: UsbSerialDevices.keyOf(drv.device)
        port = p
        if (closed) { close(); throw IOException("Transport closed") }
    }

    override fun read(buffer: ByteArray): Int {
        val p = port ?: return -1
        return try {
            p.read(buffer, 500)
        } catch (e: IOException) {
            if (closed) -1 else throw e
        }
    }

    override fun write(bytes: ByteArray) {
        val p = port ?: throw IOException("Not connected")
        synchronized(writeLock) { p.write(bytes, 2_000) }
    }

    override fun close() {
        closed = true
        runCatching { port?.close() }
        port = null
    }
}
