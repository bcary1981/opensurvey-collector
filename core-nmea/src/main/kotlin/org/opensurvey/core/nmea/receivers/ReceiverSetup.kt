// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.nmea.receivers

import java.util.Locale

/** One thing to send to the receiver, and how long to give it before the next. */
public class SetupCommand(public val bytes: ByteArray, public val label: String, public val pauseMillis: Long = 150) {
    override fun toString(): String = label
}

/**
 * Commands that switch on the NMEA the app needs (GGA position, GST precision, GSA DOP, GSV
 * satellites, RMC date, ZDA time) at [rateHz] on the port the app is connected to, and keep
 * RTCM corrections coming in on it. Every command here is from the maker's public
 * documentation (docs/receivers.md lists them). Nothing is sent unless the crew asks.
 */
public object ReceiverSetup {
    /** Rates the app offers. */
    public val RATES: List<Int> = listOf(1, 2, 5, 10)

    public fun commands(set: CommandSet, rateHz: Int, save: Boolean, septentrioPort: String? = null): List<SetupCommand> {
        require(rateHz in 1..20) { "Rate must be 1 to 20 Hz" }
        val period = period(rateHz)
        return when (set) {
            CommandSet.NONE -> emptyList()
            CommandSet.UBX -> ubx(rateHz, save)
            CommandSet.SEPTENTRIO -> septentrio(rateHz, save, septentrioPort ?: throw IllegalArgumentException("Septentrio: the receiver's port isn't known yet"))
            CommandSet.UNICORE -> listOfNotNull(
                ascii("gngga $period"), ascii("gpgst $period"), ascii("gnrmc $period"),
                ascii("gngsa 1"), ascii("gngsv 1"), ascii("gpzda 1"),
                if (save) ascii("saveconfig", pause = 600) else null,
            )
            CommandSet.NOVATEL -> listOfNotNull(
                ascii("LOG GPGGA ONTIME $period"), ascii("LOG GPGST ONTIME $period"), ascii("LOG GPRMC ONTIME $period"),
                ascii("LOG GPGSA ONTIME 1"), ascii("LOG GPGSV ONTIME 1"), ascii("LOG GPZDA ONTIME 1"),
                if (save) ascii("SAVECONFIG", pause = 600) else null,
            )
            CommandSet.HEMISPHERE -> listOfNotNull(
                ascii("\$JASC,GPGGA,$rateHz"), ascii("\$JASC,GPGST,$rateHz"), ascii("\$JASC,GPRMC,$rateHz"),
                ascii("\$JASC,GPGSA,1"), ascii("\$JASC,GPGSV,1"), ascii("\$JASC,GPZDA,1"),
                if (save) ascii("\$JSAVE", pause = 1000) else null,
            )
            CommandSet.GREIS -> listOf(
                // Empty target = the port the command arrives on (/cur/term).
                ascii("em,/cur/term,/msg/nmea/{GGA,GST,RMC}:$period"),
                ascii("em,/cur/term,/msg/nmea/{GSA,GSV,ZDA}:1"),
            )
        }
    }

    /** The period in seconds as receivers write it: 1, 0.5, 0.2, 0.1. */
    public fun period(rateHz: Int): String {
        val p = 1.0 / rateHz
        return if (p == Math.rint(p)) p.toLong().toString() else "%.3f".format(Locale.US, p).trimEnd('0')
    }

    /** Puts a Septentrio receiver in command mode; it answers with its prompt, e.g. "COM1>", which names the port. */
    public val SEPTENTRIO_WAKE: SetupCommand = SetupCommand("\rSSSSSSSSSS\r\r".toByteArray(Charsets.US_ASCII), "Septentrio: command mode", 500)

    private fun septentrio(rateHz: Int, save: Boolean, cd: String): List<SetupCommand> {
        val interval = when {
            rateHz >= 10 -> "msec100"
            rateHz >= 5 -> "msec200"
            rateHz >= 2 -> "msec500"
            else -> "sec1"
        }
        return listOfNotNull(
            septentrioLine("sdio, $cd, auto, +NMEA"),
            septentrioLine("sno, Stream9, $cd, GGA+GST+RMC, $interval"),
            septentrioLine("sno, Stream10, $cd, GSA+GSV+ZDA, sec1"),
            if (save) septentrioLine("eccf, Current, Boot", pause = 800) else null,
        )
    }

    private fun septentrioLine(s: String, pause: Long = 250) = SetupCommand("$s\r".toByteArray(Charsets.US_ASCII), s, pause)

    private fun ascii(s: String, pause: Long = 150) = SetupCommand("$s\r\n".toByteArray(Charsets.US_ASCII), s, pause)

    // --- u-blox -------------------------------------------------------------------------

    private const val NMEA_CLASS = 0xF0
    private val NMEA_IDS = linkedMapOf("GGA" to 0x00, "GSA" to 0x02, "GSV" to 0x03, "RMC" to 0x04, "GST" to 0x07, "ZDA" to 0x08)

    /** Configuration keys (u-blox interface description; also SparkFun's public key table). */
    internal object Keys {
        const val NMEA_HIGHPREC = 0x10930006L
        const val RATE_MEAS = 0x30210001L
        val OUTPROT_NMEA = mapOf("UART1" to 0x10740002L, "UART2" to 0x10760002L, "USB" to 0x10780002L)
        val INPROT_RTCM3X = mapOf("UART1" to 0x10730004L, "UART2" to 0x10750004L, "USB" to 0x10770004L)
        val MSG = mapOf(
            "GGA" to mapOf("UART1" to 0x209100bbL, "UART2" to 0x209100bcL, "USB" to 0x209100bdL),
            "GSA" to mapOf("UART1" to 0x209100c0L, "UART2" to 0x209100c1L, "USB" to 0x209100c2L),
            "GSV" to mapOf("UART1" to 0x209100c5L, "UART2" to 0x209100c6L, "USB" to 0x209100c7L),
            "RMC" to mapOf("UART1" to 0x209100acL, "UART2" to 0x209100adL, "USB" to 0x209100aeL),
            "GST" to mapOf("UART1" to 0x209100d4L, "UART2" to 0x209100d5L, "USB" to 0x209100d6L),
            "ZDA" to mapOf("UART1" to 0x209100d9L, "UART2" to 0x209100daL, "USB" to 0x209100dbL),
        )
    }

    /**
     * The Bluetooth module of a u-blox board can sit on UART1 or UART2 (or USB), so all three
     * get the same settings. M8-era receivers take the legacy CFG-MSG/CFG-RATE messages, F9/X20
     * the CFG-VALSET; each ignores (NAKs) the other.
     */
    private fun ubx(rateHz: Int, save: Boolean): List<SetupCommand> {
        val out = ArrayList<SetupCommand>()
        val measMs = (1000 / rateHz).coerceAtLeast(25)
        // Slow messages once a second whatever the rate.
        fun every(msg: String) = if (msg in setOf("GSA", "GSV", "ZDA")) rateHz else 1
        // Legacy (M8): CFG-RATE then CFG-MSG per message (rates for I2C, UART1, UART2, USB, SPI, reserved).
        out += SetupCommand(ubxFrame(0x06, 0x08, le16(measMs) + le16(1) + le16(1)), "UBX-CFG-RATE ${measMs} ms")
        for ((name, id) in NMEA_IDS) {
            val r = every(name).toByte()
            out += SetupCommand(ubxFrame(0x06, 0x01, byteArrayOf(NMEA_CLASS.toByte(), id.toByte(), 0, r, r, r, 0, 0)), "UBX-CFG-MSG $name", 80)
        }
        // F9 / X20: one CFG-VALSET (RAM + battery-backed RAM, and flash when saving).
        val kv = ArrayList<Pair<Long, Long>>()
        for (port in listOf("UART1", "UART2", "USB")) {
            kv += Keys.OUTPROT_NMEA.getValue(port) to 1L
            kv += Keys.INPROT_RTCM3X.getValue(port) to 1L
            for ((msg, ports) in Keys.MSG) kv += ports.getValue(port) to every(msg).toLong()
        }
        kv += Keys.NMEA_HIGHPREC to 1L
        kv += Keys.RATE_MEAS to measMs.toLong()
        val layers = if (save) 0x07 else 0x03
        out += SetupCommand(ubxFrame(0x06, 0x8A, valset(layers, kv)), "UBX-CFG-VALSET (${kv.size} keys)", 300)
        if (save) {
            // Legacy save of the current configuration to every non-volatile store (M8).
            val all = le32(0) + le32(0x0000FFFF) + le32(0) + byteArrayOf(0x17)
            out += SetupCommand(ubxFrame(0x06, 0x09, all), "UBX-CFG-CFG save", 600)
        }
        return out
    }

    public fun valset(layers: Int, kv: List<Pair<Long, Long>>): ByteArray {
        val body = ArrayList<Byte>()
        body += 0x00 // version
        body += layers.toByte()
        body += 0; body += 0
        for ((key, value) in kv) {
            body += le32(key.toInt()).toList()
            val size = when (((key ushr 28) and 0x7).toInt()) {
                1, 2 -> 1 // L (one bit, stored as a byte) and U1
                3 -> 2
                4 -> 4
                5 -> 8
                else -> throw IllegalArgumentException("Unknown key size in 0x${key.toString(16)}")
            }
            for (i in 0 until size) body += ((value ushr (8 * i)) and 0xFF).toByte()
        }
        return body.toByteArray()
    }

    /** A UBX frame: sync, class, id, length, payload, 8-bit Fletcher checksum over class..payload. */
    public fun ubxFrame(cls: Int, id: Int, payload: ByteArray): ByteArray {
        val head = byteArrayOf(cls.toByte(), id.toByte()) + le16(payload.size)
        var a = 0
        var b = 0
        for (x in head + payload) { a = (a + (x.toInt() and 0xFF)) and 0xFF; b = (b + a) and 0xFF }
        return byteArrayOf(0xB5.toByte(), 0x62) + head + payload + byteArrayOf(a.toByte(), b.toByte())
    }

    private fun le16(v: Int) = byteArrayOf((v and 0xFF).toByte(), ((v ushr 8) and 0xFF).toByte())
    private fun le32(v: Int) = byteArrayOf((v and 0xFF).toByte(), ((v ushr 8) and 0xFF).toByte(), ((v ushr 16) and 0xFF).toByte(), ((v ushr 24) and 0xFF).toByte())
}
