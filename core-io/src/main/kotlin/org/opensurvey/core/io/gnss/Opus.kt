// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.io.gnss

import java.time.Duration
import java.util.Locale

/** NGS OPUS processors, chosen by session length. */
public enum class OpusProcessor(public val label: String) {
    /** OPUS-RS (rapid static): 15 minutes to 2 hours. */
    RAPID_STATIC("OPUS-RS (rapid static, 15 min – 2 h)"),
    /** OPUS-Static: 2 to 48 hours. */
    STATIC("OPUS-Static (2 – 48 h)"),
}

/** What OPUS will make of a file, before uploading it. */
public data class OpusPlan(
    public val processor: OpusProcessor?,
    /** Problems OPUS will reject the file for. */
    public val errors: List<String>,
    /** Things that weaken the solution or that the app couldn't check. */
    public val warnings: List<String>,
) {
    public val canSubmit: Boolean get() = errors.isEmpty() && processor != null
}

/**
 * OPUS submission rules, from NGS's published requirements: dual-frequency GPS carrier phase,
 * static data, 15 minutes to 48 hours, at most one UTC midnight crossed, a recording interval
 * of 1, 2, 3, 5, 10, 15 or 30 s, an NGS-calibrated antenna and the ARP height in metres.
 */
public object OpusRules {
    public val MIN: Duration = Duration.ofMinutes(15)
    public val RS_MAX: Duration = Duration.ofHours(2)
    public val MAX: Duration = Duration.ofHours(48)
    public val INTERVALS: List<Double> = listOf(1.0, 2.0, 3.0, 5.0, 10.0, 15.0, 30.0)
    private val EMAIL = Regex("""^[^@\s]+@[^@\s]+\.[^@\s]+$""")

    /**
     * [antennas] is the NGS calibration list when the app has it (null = not checked).
     * [antenna] and [arpHeight] are what will be sent, which may differ from the file header.
     */
    public fun check(info: RinexInfo, antenna: String, arpHeight: Double?, email: String, antennas: Set<String>? = null): OpusPlan {
        val errors = ArrayList<String>()
        val warnings = ArrayList<String>()
        var processor: OpusProcessor? = null

        val d = info.duration
        if (d == null) {
            warnings += "The file doesn't state its last epoch, so its length couldn't be checked; OPUS will check it."
            processor = OpusProcessor.STATIC
        } else {
            val text = minutes(d)
            when {
                d < MIN -> errors += "The session is $text; OPUS needs at least 15 minutes."
                d > MAX -> errors += "The session is $text; OPUS takes at most 48 hours. Split the file."
                d < RS_MAX -> processor = OpusProcessor.RAPID_STATIC
                else -> processor = OpusProcessor.STATIC
            }
            if (processor == OpusProcessor.STATIC && d < Duration.ofHours(4)) warnings += "Sessions of 4 hours or more give better OPUS-Static results and can be shared publicly."
        }
        info.midnightsCrossed?.let { if (it > 1) errors += "The data crosses UTC midnight $it times; OPUS allows one. Split the file." }
        info.intervalSeconds?.let { i ->
            if (INTERVALS.none { kotlin.math.abs(it - i) < 1e-3 }) warnings += "Recorded every ${fmt(i)} s; OPUS expects 1, 2, 3, 5, 10, 15 or 30 s."
        }
        if (!info.hasGps) errors += "The file has no GPS observations; OPUS uses GPS only."
        else {
            if (!info.gpsDualFrequency) errors += "OPUS needs GPS carrier phase on L1 and L2; this file has ${info.gpsObsTypes.filter { it.startsWith("L") }.joinToString().ifEmpty { "none" }}."
            if (processor == OpusProcessor.RAPID_STATIC && (!info.gpsHasP2 || !info.gpsHasL1Code)) {
                warnings += "Files under 2 hours need L2 P-code (P2) and L1 code; this file may be rejected by OPUS-RS. Log for 2 hours or more for OPUS-Static."
            }
        }
        val ant = antenna.trim().replace(Regex("\\s+"), " ")
        if (ant.isEmpty()) errors += "Choose the antenna type (NGS code with radome, e.g. TRM115000.00 NONE)."
        else if (antennas != null && ant.uppercase(Locale.ROOT) !in antennas) errors += "\"$ant\" isn't in the NGS antenna calibration list."
        else if (info.antennaType.isNotBlank() && !info.antennaType.equals(ant, true)) warnings += "The file header says ${info.antennaType}; ${ant} will be sent."
        when {
            arpHeight == null -> errors += "Enter the antenna height to the ARP, in metres."
            arpHeight < 0 || arpHeight > 10 -> errors += "An ARP height of ${fmt(arpHeight)} m looks wrong; it is metres from the mark to the antenna reference point."
            info.antennaHeight != null && kotlin.math.abs(info.antennaHeight - arpHeight) > 0.0005 ->
                warnings += "The file header says ${fmt(info.antennaHeight)} m; ${fmt(arpHeight)} m will be sent."
        }
        if (!EMAIL.matches(email.trim())) errors += "Enter the email address OPUS should send the solution to."
        return OpusPlan(processor, errors, warnings)
    }

    private fun minutes(d: Duration): String = if (d.toMinutes() < 120) "${d.toMinutes()} min" else String.format(Locale.US, "%.1f h", d.toMinutes() / 60.0)
    private fun fmt(v: Double) = String.format(Locale.US, "%.4f", v).trimEnd('0').trimEnd('.')
}

/** Antenna codes from an ANTEX file (e.g. NGS's antenna calibrations). */
public object AntexTypes {
    /** Receiver antenna codes with radome ("TRM115000.00 NONE"), sorted; satellites are skipped. */
    public fun parse(text: String): List<String> {
        val out = sortedSetOf<String>()
        for (line in text.lineSequence()) {
            if (line.length < 61 || line.substring(60).trim() != "TYPE / SERIAL NO") continue
            val type = line.substring(0, 20)
            if (type.startsWith("BLOCK") || type.startsWith("GLONASS") || type.startsWith("GALILEO") || type.startsWith("BEIDOU") || type.startsWith("QZSS") || type.startsWith("IRNSS")) continue
            val code = RinexReader.normaliseAntenna(type).uppercase(Locale.ROOT)
            if (code.isNotEmpty()) out += code
        }
        return out.toList()
    }

    /** Matches a query against codes by substring, best (prefix) matches first. */
    public fun search(codes: List<String>, query: String, limit: Int = 50): List<String> {
        val q = query.trim().uppercase(Locale.ROOT)
        if (q.isEmpty()) return codes.take(limit)
        return codes.filter { it.contains(q) }.sortedWith(compareBy({ !it.startsWith(q) }, { it })).take(limit)
    }
}

/** A position from an OPUS solution report, in one reference frame. */
public data class OpusPosition(
    public val frame: String,
    public val latitude: Double,
    public val longitude: Double,
    public val ellipsoidHeight: Double,
    /** Uncertainties OPUS reports (peak-to-peak for OPUS-Static, standard errors for OPUS-RS), metres. */
    public val sigmaLat: Double?,
    public val sigmaLon: Double?,
    public val sigmaHeight: Double?,
)

/** The useful parts of an emailed OPUS solution report. */
public data class OpusSolution(
    public val rinexFile: String?,
    public val antenna: String?,
    public val arpHeight: Double?,
    public val start: String?,
    public val stop: String?,
    public val obsUsedPercent: Int?,
    public val fixedAmbiguityPercent: Int?,
    public val rmsMeters: Double?,
    /** First column: NAD 83 (or the frame named first). */
    public val primary: OpusPosition,
    /** Second column: ITRF, when present. */
    public val itrf: OpusPosition?,
    public val orthometricHeight: Double?,
    public val orthometricSigma: Double?,
    public val geoidNote: String?,
) {
    /** Commonly used quality checks for an OPUS solution, in words; empty when it passes them all. */
    public fun qualityWarnings(): List<String> = buildList {
        obsUsedPercent?.let { if (it < 90) add("Only $it% of observations were used (aim for 90% or more).") }
        fixedAmbiguityPercent?.let { if (it < 50) add("Only $it% of ambiguities were fixed (aim for 50% or more).") }
        rmsMeters?.let { if (it > 0.03) add("Overall RMS is ${it} m (aim for 0.03 m or less).") }
        listOfNotNull(primary.sigmaLat, primary.sigmaLon).maxOrNull()?.let { if (it > 0.05) add("Horizontal uncertainty is $it m (aim for 0.05 m or less).") }
        primary.sigmaHeight?.let { if (it > 0.05) add("Height uncertainty is $it m (aim for 0.05 m or less).") }
    }
}

/** Reads the standard (or extended) OPUS solution report from the email text. */
public object OpusReport {
    private val DMS = Regex("""(-?\d+)\s+(\d+)\s+(\d+(?:\.\d+)?)\s+(\d+(?:\.\d+)?)\(m\)""")
    private val METRES = Regex("""(-?\d+(?:\.\d+)?)\(m\)\s+(\d+(?:\.\d+)?)\(m\)""")

    public fun parse(text: String): OpusSolution {
        val lines = text.lines()
        // Report lines often hold two fields side by side ("ARP HEIGHT: 2.2501   OVERALL RMS: 0.015(m)").
        val next = Regex("""\s{2,}[A-Z#][A-Z0-9#/]*(?: [A-Z0-9#/]+)*:""")
        fun field(label: String): String? {
            val at = Regex("(^|\\s)" + Regex.escape(label) + ":")
            for (line in lines) {
                val m = at.find(line) ?: continue
                val rest = line.substring(m.range.last + 1)
                val cut = next.find(rest)
                return (if (cut != null) rest.substring(0, cut.range.first) else rest).trim()
            }
            return null
        }
        fun pct(label: String): Int? = field(label)?.let { Regex("""(\d+)\s*%""").find(it)?.groupValues?.get(1)?.toIntOrNull() }

        val frames = field("REF FRAME")?.let { f ->
            Regex("""[A-Z_0-9]+(?:\(\d{4}\))?\s*\(EPOCH:[\d.]+\)""").findAll(f).map { it.value.replace(Regex("\\s+"), " ") }.toList()
        }.orEmpty()
        val lat = field("LAT")?.let { DMS.findAll(it).toList() }.orEmpty()
        val wLon = field("W LON")?.let { DMS.findAll(it).toList() }.orEmpty()
        val eLon = field("E LON")?.let { DMS.findAll(it).toList() }.orEmpty()
        val h = field("EL HGT")?.let { METRES.findAll(it).toList() }.orEmpty()
        require(lat.isNotEmpty() && (wLon.isNotEmpty() || eLon.isNotEmpty()) && h.isNotEmpty()) { "This doesn't look like an OPUS solution report (no LAT, LON and EL HGT lines)." }

        fun dms(m: MatchResult): Double {
            val d = m.groupValues[1].toDouble()
            val v = kotlin.math.abs(d) + m.groupValues[2].toDouble() / 60 + m.groupValues[3].toDouble() / 3600
            return if (m.groupValues[1].startsWith("-")) -v else v
        }
        fun position(i: Int): OpusPosition? {
            val la = lat.getOrNull(i) ?: return null
            val lon = wLon.getOrNull(i)?.let { -dms(it) } ?: eLon.getOrNull(i)?.let { dms(it).let { v -> if (v > 180) v - 360 else v } } ?: return null
            val hh = h.getOrNull(i) ?: return null
            return OpusPosition(
                frame = frames.getOrNull(i) ?: if (i == 0) "NAD_83" else "ITRF",
                latitude = dms(la), longitude = lon, ellipsoidHeight = hh.groupValues[1].toDouble(),
                sigmaLat = la.groupValues[4].toDoubleOrNull(),
                sigmaLon = (wLon.getOrNull(i) ?: eLon.getOrNull(i))?.groupValues?.get(4)?.toDoubleOrNull(),
                sigmaHeight = hh.groupValues[2].toDoubleOrNull(),
            )
        }
        val ortho = field("ORTHO HGT")
        val orthoM = ortho?.let { METRES.find(it) }
        return OpusSolution(
            rinexFile = field("RINEX FILE")?.split(Regex("\\s+"))?.firstOrNull(),
            antenna = field("ANT NAME")?.let { Regex("""^(\S+)\s+(\S+)""").find(it)?.let { m -> "${m.groupValues[1]} ${m.groupValues[2]}" } },
            arpHeight = field("ARP HEIGHT")?.split(Regex("\\s+"))?.firstOrNull()?.toDoubleOrNull(),
            start = field("START")?.let { Regex("""\d{4}/\d\d/\d\d\s+\d\d:\d\d:\d\d""").find(it)?.value },
            stop = field("STOP")?.let { Regex("""\d{4}/\d\d/\d\d\s+\d\d:\d\d:\d\d""").find(it)?.value },
            obsUsedPercent = pct("OBS USED"),
            fixedAmbiguityPercent = pct("# FIXED AMB"),
            rmsMeters = (field("OVERALL RMS") ?: field("OVERALL PHASE RMS"))?.let { Regex("""(\d+(?:\.\d+)?)\(m\)""").find(it)?.groupValues?.get(1)?.toDoubleOrNull() },
            primary = position(0)!!,
            itrf = position(1),
            orthometricHeight = orthoM?.groupValues?.get(1)?.toDoubleOrNull(),
            orthometricSigma = orthoM?.groupValues?.get(2)?.toDoubleOrNull(),
            geoidNote = ortho?.let { Regex("""\[(.+?)]""").find(it)?.groupValues?.get(1) }
                ?: lines.firstOrNull { it.contains("Computed using GEOID") }?.let { Regex("""\[(.+?)]""").find(it)?.groupValues?.get(1) },
        )
    }
}
