// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.nmea.receivers

import java.util.Locale
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * What a base receiver should do: hold a fixed antenna position (or survey one in) and
 * broadcast RTCM 3 on a port.
 *
 * [latitude]/[longitude] (degrees) and [ellipsoidHeight] (metres) are the antenna reference
 * point (ARP), not the mark: the caller adds the antenna height. Null position = survey-in.
 */
public data class BaseConfig(
    public val latitude: Double? = null,
    public val longitude: Double? = null,
    public val ellipsoidHeight: Double? = null,
    public val surveyInSeconds: Int = 300,
    public val surveyInAccuracyMeters: Double = 2.0,
    /** RTCM 3 message numbers, e.g. 1006, 1033, 1074, 1084, 1094, 1124, 1230. */
    public val messages: List<Int> = listOf(1006, 1033, 1074, 1084, 1094, 1124, 1230),
    public val rateHz: Int = 1,
    /** Interval for 1005/1006/1033/1230, seconds. */
    public val slowSeconds: Int = 10,
    /** Port for the corrections: COM1/COM2/COM3 (Unicore, Septentrio), UART1/UART2/USB (u-blox), or "current". */
    public val port: String = "COM2",
    public val stationId: Int = 0,
    /** RTCM antenna descriptor (NGS/IGS code with radome), sent where the receiver supports it. */
    public val antennaCode: String = "",
    public val save: Boolean = true,
) {
    public val fixed: Boolean get() = latitude != null && longitude != null && ellipsoidHeight != null

    init {
        require((latitude == null) == (longitude == null) && (latitude == null) == (ellipsoidHeight == null)) { "Give latitude, longitude and height together" }
        latitude?.let { require(it in -90.0..90.0) { "Latitude out of range" } }
        longitude?.let { require(it in -180.0..180.0) { "Longitude out of range" } }
        require(stationId in 0..4095) { "RTCM station ID must be 0–4095" }
        require(rateHz in 1..20) { "Rate must be 1–20 Hz" }
        require(slowSeconds in 1..255) { "Slow message interval must be 1–255 s" }
    }

    internal fun isSlow(m: Int) = m == 1005 || m == 1006 || m == 1033 || m == 1230
}

/**
 * Base station commands for receivers whose makers document them. Other makes are set up in
 * their own software; [supports] says which. Sources are listed in docs/static-and-opus.md.
 */
public object BaseSetup {
    public fun supports(set: CommandSet): Boolean = set == CommandSet.UBX || set == CommandSet.SEPTENTRIO || set == CommandSet.UNICORE

    /** Raw-data output the app can log for post-processing and OPUS (u-blox only). */
    public fun supportsRawOutput(set: CommandSet): Boolean = set == CommandSet.UBX

    /**
     * Base commands. [septentrioPort] is the port the app is on, from the receiver's prompt,
     * used when [BaseConfig.port] is "current".
     */
    public fun commands(set: CommandSet, c: BaseConfig, septentrioPort: String? = null): List<SetupCommand> = when (set) {
        CommandSet.UBX -> ubx(c)
        CommandSet.SEPTENTRIO -> septentrio(c, septentrioPort)
        CommandSet.UNICORE -> unicore(c)
        else -> throw IllegalArgumentException("${set.label}: set the base up in the receiver's own software")
    }

    // --- u-blox (F9 / X20): CFG-TMODE and CFG-MSGOUT-RTCM_3X keys ------------------------------

    private val UBX_PORTS = listOf("UART1", "UART2", "USB")
    private val UBX_RTCM_OUTPROT = mapOf("UART1" to 0x10740004L, "UART2" to 0x10760004L, "USB" to 0x10780004L)
    private val UBX_UBX_OUTPROT = mapOf("UART1" to 0x10740001L, "UART2" to 0x10760001L, "USB" to 0x10780001L)
    /** UART1 key per message; UART2 is +1 and USB +2. */
    private val UBX_RTCM_KEY = mapOf(
        1005 to 0x209102beL, 1074 to 0x2091035fL, 1077 to 0x209102cdL, 1084 to 0x20910364L, 1087 to 0x209102d2L,
        1094 to 0x20910369L, 1097 to 0x20910319L, 1124 to 0x2091036eL, 1127 to 0x209102d7L, 1230 to 0x20910304L,
    )
    private const val TMODE_MODE = 0x20030001L
    private const val TMODE_POS_TYPE = 0x20030002L
    private const val TMODE_LAT = 0x40030009L
    private const val TMODE_LON = 0x4003000aL
    private const val TMODE_HEIGHT = 0x4003000bL
    private const val TMODE_LAT_HP = 0x2003000cL
    private const val TMODE_LON_HP = 0x2003000dL
    private const val TMODE_HEIGHT_HP = 0x2003000eL
    private const val TMODE_FIXED_POS_ACC = 0x4003000fL
    private const val TMODE_SVIN_MIN_DUR = 0x40030010L
    private const val TMODE_SVIN_ACC_LIMIT = 0x40030011L
    private const val RATE_MEAS = 0x30210001L
    private const val RAWX_UART1 = 0x209102a5L
    private const val SFRBX_UART1 = 0x20910232L

    private fun ubxPorts(port: String) = when (port.uppercase(Locale.ROOT)) {
        "UART1", "UART2", "USB" -> listOf(port.uppercase(Locale.ROOT))
        else -> UBX_PORTS // "current" or unknown: the app can't tell which port its link is on, so all of them
    }

    private fun ubx(c: BaseConfig): List<SetupCommand> {
        val kv = ArrayList<Pair<Long, Long>>()
        if (c.fixed) {
            // Lat/lon in 1e-7 degrees plus a 1e-9 remainder; height in cm plus a 0.1 mm remainder.
            val (lat, latHp) = split(c.latitude!! * 1e7)
            val (lon, lonHp) = split(c.longitude!! * 1e7)
            val (h, hHp) = split(c.ellipsoidHeight!! * 100.0)
            kv += TMODE_MODE to 2L
            kv += TMODE_POS_TYPE to 1L
            kv += TMODE_LAT to lat; kv += TMODE_LAT_HP to latHp
            kv += TMODE_LON to lon; kv += TMODE_LON_HP to lonHp
            kv += TMODE_HEIGHT to h; kv += TMODE_HEIGHT_HP to hHp
            kv += TMODE_FIXED_POS_ACC to 100L // 10 mm, in 0.1 mm
        } else {
            kv += TMODE_MODE to 1L
            kv += TMODE_SVIN_MIN_DUR to c.surveyInSeconds.toLong()
            kv += TMODE_SVIN_ACC_LIMIT to Math.round(c.surveyInAccuracyMeters * 10_000.0)
        }
        kv += RATE_MEAS to (1000L / c.rateHz)
        val msgs = c.messages.map { if (it == 1006) 1005 else it }.filter { it in UBX_RTCM_KEY }.distinct()
        for (port in ubxPorts(c.port)) {
            val off = UBX_PORTS.indexOf(port).toLong()
            kv += UBX_RTCM_OUTPROT.getValue(port) to 1L
            for (m in msgs) {
                val every = if (c.isSlow(m)) (c.slowSeconds * c.rateHz).coerceAtMost(255) else 1
                kv += (UBX_RTCM_KEY.getValue(m) + off) to every.toLong()
            }
        }
        val layers = if (c.save) 0x07 else 0x03
        val what = if (c.fixed) "fixed base" else "survey-in ${c.surveyInSeconds} s"
        return listOf(SetupCommand(ReceiverSetup.ubxFrame(0x06, 0x8A, ReceiverSetup.valset(layers, kv)), "UBX-CFG-VALSET $what, RTCM ${msgs.joinToString(",")}", 400))
    }

    /** u-blox: UBX-RXM-RAWX and SFRBX every epoch at [intervalSeconds], for the app to log. */
    public fun ubxRawOutput(port: String, intervalSeconds: Double, save: Boolean = false): SetupCommand {
        val kv = ArrayList<Pair<Long, Long>>()
        kv += RATE_MEAS to Math.round(intervalSeconds * 1000.0).coerceIn(25L, 65_535L)
        for (p in ubxPorts(port)) {
            val off = UBX_PORTS.indexOf(p).toLong()
            kv += UBX_UBX_OUTPROT.getValue(p) to 1L
            kv += (RAWX_UART1 + off) to 1L
            kv += (SFRBX_UART1 + off) to 1L
        }
        return SetupCommand(ReceiverSetup.ubxFrame(0x06, 0x8A, ReceiverSetup.valset(if (save) 0x07 else 0x03, kv)), "UBX-CFG-VALSET raw data (RAWX, SFRBX) every ${intervalSeconds} s", 300)
    }

    /** Splits a scaled value into the whole part and a two-decimal remainder (the u-blox "HP" field). */
    private fun split(scaled: Double): Pair<Long, Long> {
        val total = Math.round(scaled * 100.0)
        val whole = total / 100
        val rest = total - whole * 100
        return whole to rest
    }

    // --- Septentrio --------------------------------------------------------------------------

    private fun septentrio(c: BaseConfig, current: String?): List<SetupCommand> {
        val port = if (c.port.equals("current", true)) current ?: throw IllegalArgumentException("Septentrio: the receiver's port isn't known yet") else c.port.uppercase(Locale.ROOT)
        fun line(s: String, pause: Long = 250) = SetupCommand("$s\r".toByteArray(Charsets.US_ASCII), s, pause)
        val out = ArrayList<SetupCommand>()
        // Coordinates below are the ARP, so the marker-to-ARP offset is zero.
        val type = c.antennaCode.takeIf { it.isNotBlank() }?.let { ", \"${it.take(20)}\"" }.orEmpty()
        out += line("setAntennaOffset, Main, 0, 0, 0$type")
        if (c.fixed) {
            out += line(String.format(Locale.US, "setStaticPosGeodetic, Geodetic1, %.9f, %.9f, %.4f", c.latitude, c.longitude, c.ellipsoidHeight))
            out += line("setPVTMode, Static, , Geodetic1")
        } else {
            out += line("setPVTMode, Static, , auto")
        }
        out += line("setRTCMv3Formatting, ${c.stationId}")
        val msgs = c.messages.filter { it != 1230 && it != 1005 }.distinct()
        for (m in msgs.filter { c.isSlow(it) }) out += line("setRTCMv3Interval, RTCM$m, ${c.slowSeconds}")
        out += line("setRTCMv3Output, $port, " + msgs.joinToString("+") { "RTCM$it" })
        out += line("setDataInOut, $port, , +RTCMv3")
        if (c.save) out += line("eccf, Current, Boot", 800)
        return out
    }

    // --- Unicore N4 (UM980/UM982) ----------------------------------------------------------------

    private fun unicore(c: BaseConfig): List<SetupCommand> {
        val port = c.port.uppercase(Locale.ROOT)
        require(port in setOf("COM1", "COM2", "COM3")) { "Unicore: choose COM1, COM2 or COM3 for the corrections" }
        fun line(s: String, pause: Long = 200) = SetupCommand("$s\r\n".toByteArray(Charsets.US_ASCII), s, pause)
        val out = ArrayList<SetupCommand>()
        if (c.fixed) {
            // ECEF leaves no doubt about which height the receiver expects.
            val (x, y, z) = ecef(c.latitude!!, c.longitude!!, c.ellipsoidHeight!!)
            out += line(String.format(Locale.US, "MODE BASE %d %.4f %.4f %.4f", c.stationId, x, y, z), 400)
        } else {
            out += line("MODE BASE ${c.stationId} TIME ${c.surveyInSeconds}", 400)
        }
        val period = if (c.rateHz == 1) "1" else String.format(Locale.US, "%.2f", 1.0 / c.rateHz).trimEnd('0').trimEnd('.')
        for (m in c.messages.map { if (it == 1005) 1006 else it }.distinct()) {
            out += line("RTCM$m $port ${if (c.isSlow(m)) c.slowSeconds.toString() else period}")
        }
        if (c.save) out += line("SAVECONFIG", 600)
        return out
    }

    /** WGS84/GRS80 geodetic to Earth-centred XYZ, metres. */
    public fun ecef(latDeg: Double, lonDeg: Double, h: Double): Triple<Double, Double, Double> {
        val a = 6_378_137.0
        val f = 1.0 / 298.257222101
        val e2 = f * (2 - f)
        val lat = Math.toRadians(latDeg)
        val lon = Math.toRadians(lonDeg)
        val n = a / sqrt(1 - e2 * sin(lat) * sin(lat))
        return Triple((n + h) * cos(lat) * cos(lon), (n + h) * cos(lat) * sin(lon), (n * (1 - e2) + h) * sin(lat))
    }
}
