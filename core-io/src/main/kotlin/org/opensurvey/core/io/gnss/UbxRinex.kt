// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.io.gnss

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Station details written into the RINEX header. */
public data class RinexStation(
    public val markerName: String = "BASE",
    public val observer: String = "",
    public val agency: String = "",
    public val receiverType: String = "U-BLOX",
    public val receiverNumber: String = "",
    /** NGS/IGS antenna code with radome, e.g. "TRM115000.00 NONE". */
    public val antennaType: String = "",
    public val antennaNumber: String = "",
    /** ARP height above the mark, metres. */
    public val antennaHeight: Double = 0.0,
    public val approxXyz: Triple<Double, Double, Double>? = null,
)

/** Result of a conversion: the RINEX text and what went into it. */
public class RinexConversion(
    public val text: String,
    public val epochs: Int,
    public val first: LocalDateTime?,
    public val last: LocalDateTime?,
    public val obsTypes: List<String>,
    public val skippedFrames: Int,
)

/**
 * Converts u-blox UBX-RXM-RAWX raw measurements (from a receiver's raw log, mixed with any
 * NMEA or RTCM) into a RINEX 3.04 GPS observation file, the format OPUS and post-processing
 * software read. Written from u-blox's public interface description; GPS only, because OPUS
 * uses only GPS.
 *
 * Observation codes: L1 C/A → C1C L1C D1C S1C; L2 CL → C2L L2L D2L S2L; L2 CM → C2S L2S D2S S2S.
 * The loss-of-lock indicator is set when the receiver's lock time drops, and the half-cycle
 * flag when the half-cycle ambiguity isn't resolved.
 */
public object UbxRinex {
    private class Meas(val sv: Int, val sig: Int, val pr: Double?, val cp: Double?, val dop: Double, val cno: Int, val lli: Int)
    private class Epoch(val time: LocalDateTime, val meas: List<Meas>)

    private val SIGNALS = linkedMapOf(0 to "1C", 3 to "2L", 4 to "2S")
    private val GPS_EPOCH: LocalDateTime = LocalDateTime.of(1980, 1, 6, 0, 0)

    public fun convert(raw: ByteArray, station: RinexStation, intervalSeconds: Double? = null, now: LocalDateTime = LocalDateTime.now(ZoneOffset.UTC)): RinexConversion {
        val epochs = ArrayList<Epoch>()
        val lastLock = HashMap<Int, Int>()
        var bad = 0
        var i = 0
        while (i + 8 <= raw.size) {
            if (raw[i] != 0xB5.toByte() || raw[i + 1] != 0x62.toByte()) { i++; continue }
            val cls = raw[i + 2].toInt() and 0xFF
            val id = raw[i + 3].toInt() and 0xFF
            val len = (raw[i + 4].toInt() and 0xFF) or ((raw[i + 5].toInt() and 0xFF) shl 8)
            if (i + 8 + len > raw.size) break
            var a = 0; var b = 0
            for (k in i + 2 until i + 6 + len) { a = (a + (raw[k].toInt() and 0xFF)) and 0xFF; b = (b + a) and 0xFF }
            if (a != (raw[i + 6 + len].toInt() and 0xFF) || b != (raw[i + 7 + len].toInt() and 0xFF)) { bad++; i += 2; continue }
            if (cls == 0x02 && id == 0x15 && len >= 16) {
                rawx(ByteBuffer.wrap(raw, i + 6, len).slice().order(ByteOrder.LITTLE_ENDIAN), lastLock)?.let { epochs += it }
            }
            i += 8 + len
        }
        val thinned = if (intervalSeconds != null && intervalSeconds > 0) thin(epochs, intervalSeconds) else epochs
        val sigs = SIGNALS.keys.filter { s -> thinned.any { e -> e.meas.any { it.sig == s } } }
        val types = sigs.flatMap { s -> SIGNALS.getValue(s).let { f -> listOf("C$f", "L$f", "D$f", "S$f") } }
        val text = StringBuilder()
        header(text, station, types, sigs, thinned.firstOrNull()?.time, thinned.lastOrNull()?.time, intervalSeconds ?: medianStep(thinned), now)
        for (e in thinned) epoch(text, e, sigs)
        return RinexConversion(text.toString(), thinned.size, thinned.firstOrNull()?.time, thinned.lastOrNull()?.time, types, bad)
    }

    private fun rawx(p: ByteBuffer, lastLock: HashMap<Int, Int>): Epoch? {
        val tow = p.getDouble(0)
        val week = p.getShort(8).toInt() and 0xFFFF
        val num = p.get(11).toInt() and 0xFF
        if (week == 0 || p.capacity() < 16 + 32 * num) return null
        val nanos = Math.round(tow * 1e9)
        val time = GPS_EPOCH.plusDays(week * 7L).plusNanos(nanos)
        val out = ArrayList<Meas>()
        for (k in 0 until num) {
            val o = 16 + 32 * k
            if (p.get(o + 20).toInt() != 0) continue // GPS only
            val sv = p.get(o + 21).toInt() and 0xFF
            val sig = p.get(o + 22).toInt() and 0xFF
            if (sig !in SIGNALS || sv !in 1..32) continue
            val lock = p.getShort(o + 24).toInt() and 0xFFFF
            val cno = p.get(o + 26).toInt() and 0xFF
            val trk = p.get(o + 30).toInt() and 0xFF
            val key = sv * 16 + sig
            val prev = lastLock[key]
            lastLock[key] = lock
            var lli = 0
            if (prev != null && lock < prev) lli = lli or 1
            if (trk and 0x04 == 0) lli = lli or 2 // half-cycle not resolved
            out += Meas(
                sv, sig,
                pr = if (trk and 0x01 != 0) p.getDouble(o) else null,
                cp = if (trk and 0x02 != 0) p.getDouble(o + 8) else null,
                dop = p.getFloat(o + 16).toDouble(),
                cno = cno, lli = lli,
            )
        }
        return if (out.isEmpty()) null else Epoch(time, out)
    }

    private fun thin(e: List<Epoch>, interval: Double): List<Epoch> {
        val step = Math.round(interval * 1000)
        return e.filter { val ms = (it.time.toLocalTime().toNanoOfDay() + 500_000) / 1_000_000; ms % step < 50 || step - ms % step < 50 }
    }

    private fun medianStep(e: List<Epoch>): Double? {
        if (e.size < 2) return null
        val d = e.zipWithNext { a, b -> java.time.Duration.between(a.time, b.time).toMillis() / 1000.0 }.filter { it > 0 }.sorted()
        return if (d.isEmpty()) null else Math.round(d[d.size / 2] * 1000) / 1000.0
    }

    private fun line(sb: StringBuilder, body: String, label: String) {
        sb.append(body.padEnd(60).take(60)).append(label.padEnd(20).trimEnd()).append('\n')
    }

    private fun header(sb: StringBuilder, st: RinexStation, types: List<String>, sigs: List<Int>, first: LocalDateTime?, last: LocalDateTime?, interval: Double?, now: LocalDateTime) {
        line(sb, String.format(Locale.US, "%9.2f%11s%-20s%-20s", 3.04, "", "OBSERVATION DATA", "G (GPS)"), "RINEX VERSION / TYPE")
        line(sb, "%-20s%-20s%-20s".format("OpenSurvey", "", now.format(DateTimeFormatter.ofPattern("yyyyMMdd HHmmss")) + " UTC"), "PGM / RUN BY / DATE")
        line(sb, st.markerName.take(60), "MARKER NAME")
        line(sb, "GEODETIC", "MARKER TYPE")
        line(sb, "%-20s%-40s".format(st.observer.take(20), st.agency.take(40)), "OBSERVER / AGENCY")
        line(sb, "%-20s%-20s%-20s".format(st.receiverNumber.take(20), st.receiverType.take(20), ""), "REC # / TYPE / VERS")
        val ant = st.antennaType.trim().split(Regex("\\s+"))
        val antField = if (ant.size >= 2) ant[0].take(16).padEnd(16) + ant[1].take(4) else ant.firstOrNull().orEmpty().take(16).padEnd(16) + "NONE"
        line(sb, "%-20s%-20s".format(st.antennaNumber.take(20), antField), "ANT # / TYPE")
        val xyz = st.approxXyz ?: Triple(0.0, 0.0, 0.0)
        line(sb, String.format(Locale.US, "%14.4f%14.4f%14.4f", xyz.first, xyz.second, xyz.third), "APPROX POSITION XYZ")
        line(sb, String.format(Locale.US, "%14.4f%14.4f%14.4f", st.antennaHeight, 0.0, 0.0), "ANTENNA: DELTA H/E/N")
        val chunks = types.chunked(13)
        chunks.forEachIndexed { k, c ->
            val head = if (k == 0) String.format(Locale.US, "G  %3d", types.size) else "      "
            line(sb, head + c.joinToString("") { " %3s".format(it) }, "SYS / # / OBS TYPES")
        }
        interval?.let { line(sb, String.format(Locale.US, "%10.3f", it), "INTERVAL") }
        first?.let { line(sb, timeField(it), "TIME OF FIRST OBS") }
        last?.let { line(sb, timeField(it), "TIME OF LAST OBS") }
        // No phase shifts are applied to the carrier phases.
        for (s in sigs) line(sb, "G L${SIGNALS.getValue(s)}  0.00000", "SYS / PHASE SHIFT")
        line(sb, "", "END OF HEADER")
    }

    private fun timeField(t: LocalDateTime): String =
        String.format(Locale.US, "%6d%6d%6d%6d%6d%13.7f     GPS", t.year, t.monthValue, t.dayOfMonth, t.hour, t.minute, t.second + t.nano / 1e9)

    private fun epoch(sb: StringBuilder, e: Epoch, sigs: List<Int>) {
        val t = e.time
        val bySv = e.meas.groupBy { it.sv }.toSortedMap()
        sb.append(String.format(Locale.US, "> %4d %02d %02d %02d %02d%11.7f  0%3d", t.year, t.monthValue, t.dayOfMonth, t.hour, t.minute, t.second + t.nano / 1e9, bySv.size)).append('\n')
        for ((sv, ms) in bySv) {
            val row = StringBuilder(String.format(Locale.US, "G%02d", sv))
            for (s in sigs) {
                val m = ms.firstOrNull { it.sig == s }
                if (m == null) { repeat(4) { row.append(" ".repeat(16)) }; continue }
                val ssi = (m.cno / 6).coerceIn(1, 9)
                row.append(obs(m.pr, 0, ssi))
                row.append(obs(m.cp, m.lli, ssi))
                row.append(obs(m.dop, 0, ssi))
                row.append(obs(m.cno.toDouble(), 0, 0))
            }
            sb.append(row.toString().trimEnd()).append('\n')
        }
    }

    private fun obs(v: Double?, lli: Int, ssi: Int): String {
        if (v == null || v.isNaN() || kotlin.math.abs(v) >= 1e10) return " ".repeat(16)
        return String.format(Locale.US, "%14.3f", v) + (if (lli == 0) " " else lli.toString()) + (if (ssi == 0) " " else ssi.toString())
    }
}
