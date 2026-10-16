// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: GPL-3.0-or-later

package org.opensurvey.platform.gnss.transport

/**
 * How the app reaches a receiver. Stored as a short string so the service can reopen the same
 * link after a restart: `spp:AA:BB:…`, `ble:AA:BB:…`, `tcp:host:port`, `usb:VVVV:PPPP|baud`, `loc:`.
 */
sealed interface ReceiverLink {
    val label: String
    fun encode(): String

    /** Bluetooth Classic serial (SPP/RFCOMM): most survey receivers. */
    data class Spp(val address: String) : ReceiverLink {
        override val label get() = "Bluetooth"
        override fun encode() = "spp:$address"
    }

    /** Bluetooth Low Energy with a serial ("UART") service. */
    data class Ble(val address: String) : ReceiverLink {
        override val label get() = "Bluetooth LE"
        override fun encode() = "ble:$address"
    }

    /** A TCP server on the receiver (its Wi-Fi hotspot or the same network). */
    data class Tcp(val host: String, val port: Int) : ReceiverLink {
        override val label get() = "Wi-Fi / TCP"
        override fun encode() = "tcp:$host:$port"
    }

    /** USB serial (OTG cable): CDC-ACM, FTDI, CP210x, CH34x, PL2303. [key] is "VVVV:PPPP"; empty = the first one found. */
    data class Usb(val key: String, val baud: Int) : ReceiverLink {
        override val label get() = "USB"
        override fun encode() = "usb:$key|$baud"
    }

    /** The phone's own location: its GNSS chip, or a vendor app's mock location (Trimble Mobile Manager, Leica Zeno Connect…). */
    data object PhoneLocation : ReceiverLink {
        override val label get() = "Phone or vendor app location"
        override fun encode() = "loc:"
    }

    companion object {
        fun decode(s: String?): ReceiverLink? {
            if (s.isNullOrBlank()) return null
            val kind = s.substringBefore(':', "")
            val rest = s.substringAfter(':', "")
            return when (kind) {
                "spp" -> Spp(rest)
                "ble" -> Ble(rest)
                "tcp" -> rest.substringAfterLast(':').toIntOrNull()?.let { Tcp(rest.substringBeforeLast(':'), it) }
                "usb" -> Usb(rest.substringBefore('|'), rest.substringAfter('|', "115200").toIntOrNull() ?: 115200)
                "loc" -> PhoneLocation
                // Before links had kinds, a bare Bluetooth address was stored.
                else -> if (Regex("^[0-9A-Fa-f]{2}(:[0-9A-Fa-f]{2}){5}$").matches(s)) Spp(s) else null
            }
        }
    }
}
