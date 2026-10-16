// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.io.gnss

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.time.Duration
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit
import java.util.Locale
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream

/** How a GNSS data file is packed. */
public enum class Packing(public val label: String) {
    PLAIN("RINEX"),
    GZIP("RINEX, gzip"),
    ZIP("RINEX, zip"),
    UNIX_COMPRESS("RINEX, UNIX compress (.Z)"),
    HATANAKA("Hatanaka compact RINEX"),
}

/** What a raw GNSS file is, judged from its name and first bytes. */
public enum class RawFileKind(public val label: String) {
    RINEX_OBS("RINEX observations"),
    RINEX_NAV("RINEX navigation"),
    TRIMBLE_NATIVE("Trimble native (.T01/.T02/.T04/.dat)"),
    UBX("u-blox UBX raw log"),
    OTHER("Unknown"),
}

/**
 * The parts of a RINEX observation file that OPUS and post-processing care about.
 * Times are in the file's time system (GPS for almost all receivers).
 */
public data class RinexInfo(
    public val fileName: String,
    public val packing: Packing,
    public val version: Double,
    /** 'G' GPS, 'M' mixed, 'R' GLONASS…; blank in RINEX 2 means GPS. */
    public val satelliteSystem: Char,
    public val markerName: String,
    public val receiverType: String,
    public val receiverNumber: String,
    /** Antenna code with radome, normalised to single spaces, e.g. "TRM115000.00 NONE". */
    public val antennaType: String,
    public val antennaNumber: String,
    /** Header ANTENNA: DELTA H — the height of the ARP above the marker, metres. */
    public val antennaHeight: Double?,
    public val intervalSeconds: Double?,
    public val firstObs: LocalDateTime?,
    public val lastObs: LocalDateTime?,
    /** Epochs counted in the body; null when the body could not be read (Hatanaka, .Z). */
    public val epochs: Int?,
    /** GPS observation codes: RINEX 2 types (L1, P2…) or RINEX 3 codes (L1C, C2W…). */
    public val gpsObsTypes: List<String>,
    public val approxXyz: Triple<Double, Double, Double>?,
) {
    public val duration: Duration? get() = if (firstObs != null && lastObs != null) Duration.between(firstObs, lastObs) else null

    /** UTC midnights between the first and last epoch. */
    public val midnightsCrossed: Int?
        get() = if (firstObs != null && lastObs != null) ChronoUnit.DAYS.between(firstObs.toLocalDate(), lastObs.toLocalDate()).toInt() else null

    public val hasGps: Boolean get() = satelliteSystem in setOf(' ', 'G', 'M') && gpsObsTypes.isNotEmpty()

    /** Carrier phase on L1 and L2 for GPS: what OPUS requires. */
    public val gpsDualFrequency: Boolean
        get() = if (version < 3) "L1" in gpsObsTypes && "L2" in gpsObsTypes
        else gpsObsTypes.any { it.startsWith("L1") } && gpsObsTypes.any { it.startsWith("L2") }

    /** L2 P-code (P2 / C2W / C2P), which OPUS needs for files under 2 hours. */
    public val gpsHasP2: Boolean
        get() = if (version < 3) "P2" in gpsObsTypes else gpsObsTypes.any { it == "C2W" || it == "C2P" || it == "C2Y" || it == "C2D" }

    /** L1 code (P1 / C1, or C1C / C1W / C1P in RINEX 3). */
    public val gpsHasL1Code: Boolean
        get() = if (version < 3) "P1" in gpsObsTypes || "C1" in gpsObsTypes else gpsObsTypes.any { it.startsWith("C1") }
}

/** Reads RINEX observation headers and counts epochs; unpacks gzip and zip in memory. */
public object RinexReader {
    /** Guesses the kind of file from its name and first bytes. */
    public fun kind(fileName: String, head: ByteArray): RawFileKind {
        val n = fileName.lowercase(Locale.ROOT)
        if (Regex(""".*\.t0[0-9]$""").matches(n) || n.endsWith(".dat") || n.endsWith(".t04") || n.endsWith(".tgd")) return RawFileKind.TRIMBLE_NATIVE
        if (n.endsWith(".ubx") || (head.size > 2 && head[0] == 0xB5.toByte() && head[1] == 0x62.toByte())) return RawFileKind.UBX
        if (Regex(""".*\.\d\d[nglhcfq](\.gz|\.z|\.zip)?$""").matches(n) || n.contains("_mn.") || n.contains("_gn.") || n.contains("_rn.")) return RawFileKind.RINEX_NAV
        if (Regex(""".*\.\d\d[od](\.gz|\.z|\.zip)?$""").matches(n) || Regex(""".*\.(rnx|crx)(\.gz|\.z|\.zip)?$""").matches(n) || n.endsWith(".obs") || n.endsWith(".zip")) return RawFileKind.RINEX_OBS
        val text = String(head.copyOfRange(0, minOf(head.size, 200)), Charsets.ISO_8859_1)
        if (text.contains("RINEX VERSION / TYPE") || text.contains("CRINEX VERS")) return RawFileKind.RINEX_OBS
        return RawFileKind.OTHER
    }

    public fun inspect(fileName: String, bytes: ByteArray): RinexInfo {
        val (packing, inner) = unpack(fileName, bytes)
        if (packing == Packing.UNIX_COMPRESS) throw IllegalArgumentException("UNIX .Z files can't be read here; OPUS accepts them as they are")
        val text = String(inner, Charsets.ISO_8859_1)
        val lines = text.lineSequence().iterator()
        var hatanaka = packing == Packing.HATANAKA
        var version = 0.0
        var system = ' '
        var type = ' '
        var marker = ""
        var rcvNum = ""; var rcvType = ""
        var antNum = ""; var antType = ""
        var deltaH: Double? = null
        var interval: Double? = null
        var first: LocalDateTime? = null
        var last: LocalDateTime? = null
        var xyz: Triple<Double, Double, Double>? = null
        val v2Types = ArrayList<String>()
        var v2Count = -1
        val v3Types = ArrayList<String>()
        var v3Count = -1
        var headerDone = false
        while (lines.hasNext()) {
            val line = lines.next()
            val label = if (line.length > 60) line.substring(60).trim() else ""
            when {
                label == "CRINEX VERS   / TYPE" -> hatanaka = true
                label == "CRINEX PROG / DATE" -> Unit
                label == "RINEX VERSION / TYPE" -> {
                    version = line.substring(0, 9).trim().toDoubleOrNull() ?: 0.0
                    type = line.getOrElse(20) { ' ' }
                    system = line.getOrElse(40) { ' ' }
                }
                label == "MARKER NAME" -> marker = line.substring(0, 60).trim()
                label == "REC # / TYPE / VERS" -> { rcvNum = line.substring(0, 20).trim(); rcvType = line.substring(20, 40).trim() }
                label == "ANT # / TYPE" -> { antNum = line.substring(0, 20).trim(); antType = normaliseAntenna(line.substring(20, 40)) }
                label == "ANTENNA: DELTA H/E/N" -> deltaH = line.substring(0, 14).trim().toDoubleOrNull()
                label == "APPROX POSITION XYZ" -> {
                    val v = line.substring(0, 42).trim().split(Regex("\\s+")).mapNotNull { it.toDoubleOrNull() }
                    if (v.size == 3) xyz = Triple(v[0], v[1], v[2])
                }
                label == "INTERVAL" -> interval = line.substring(0, 10).trim().toDoubleOrNull()
                label == "TIME OF FIRST OBS" -> first = headerTime(line)
                label == "TIME OF LAST OBS" -> last = headerTime(line)
                label == "# / TYPES OF OBSERV" -> {
                    if (v2Count < 0) v2Count = line.substring(0, 6).trim().toIntOrNull() ?: 0
                    v2Types += line.substring(6, 60).trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
                }
                label == "SYS / # / OBS TYPES" -> {
                    val sys = line[0]
                    if (sys == 'G') v3Count = line.substring(3, 6).trim().toIntOrNull() ?: 0
                    if (sys == 'G' || (sys == ' ' && v3Count > v3Types.size)) {
                        v3Types += line.substring(7, 60).trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
                    }
                }
                label == "END OF HEADER" -> { headerDone = true; break }
            }
        }
        require(headerDone && version > 0) { "Not a RINEX file (no RINEX header found)" }
        require(type == 'O') { "This is a RINEX ${if (type == 'N' || type == 'G') "navigation" else "'$type'"} file; OPUS needs the observation file (.o / _MO.rnx)" }

        // Count epochs from the body (not possible for Hatanaka without decompressing).
        var epochs: Int? = null
        var steps: MutableList<Double>? = null
        if (!hatanaka) {
            var count = 0
            var prev: LocalDateTime? = null
            val diffs = ArrayList<Double>()
            var bodyFirst: LocalDateTime? = null
            var bodyLast: LocalDateTime? = null
            while (lines.hasNext()) {
                val l = lines.next()
                val t = if (version >= 3) epochV3(l) else epochV2(l)
                if (t != null) {
                    count++
                    if (bodyFirst == null) bodyFirst = t
                    bodyLast = t
                    prev?.let { p -> Duration.between(p, t).toNanos().takeIf { it > 0 }?.let { if (diffs.size < 5000) diffs += it / 1e9 } }
                    prev = t
                }
            }
            epochs = count
            steps = diffs
            if (bodyFirst != null) { first = bodyFirst; last = bodyLast }
        }
        val median = steps?.sorted()?.let { if (it.isEmpty()) null else it[it.size / 2] }
        val gpsTypes = if (version >= 3) v3Types else v2Types
        return RinexInfo(
            fileName = fileName, packing = if (hatanaka && packing == Packing.PLAIN) Packing.HATANAKA else packing,
            version = version, satelliteSystem = system, markerName = marker,
            receiverType = rcvType, receiverNumber = rcvNum, antennaType = antType, antennaNumber = antNum,
            antennaHeight = deltaH, intervalSeconds = interval ?: median?.let { Math.round(it * 1000) / 1000.0 },
            firstObs = first, lastObs = last, epochs = epochs, gpsObsTypes = gpsTypes, approxXyz = xyz,
        )
    }

    /** "TRM115000.00     NONE" → "TRM115000.00 NONE"; a blank radome becomes NONE. */
    public fun normaliseAntenna(field: String): String {
        val f = field.padEnd(20)
        val model = f.substring(0, 16).trim()
        val radome = f.substring(16, 20).trim().ifEmpty { "NONE" }
        return if (model.isEmpty()) "" else "$model $radome"
    }

    /** Unpacks gzip or zip (first observation file inside) in memory. */
    public fun unpack(fileName: String, bytes: ByteArray): Pair<Packing, ByteArray> {
        val n = fileName.lowercase(Locale.ROOT)
        if (bytes.size >= 2 && bytes[0] == 0x1F.toByte() && bytes[1] == 0x8B.toByte()) {
            val inner = GZIPInputStream(ByteArrayInputStream(bytes)).use { it.readBytes() }
            val hat = isHatanaka(inner)
            return (if (hat) Packing.HATANAKA else Packing.GZIP) to inner
        }
        if (bytes.size >= 2 && bytes[0] == 0x1F.toByte() && bytes[1] == 0x9D.toByte()) return Packing.UNIX_COMPRESS to bytes
        if (bytes.size >= 4 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()) {
            ZipInputStream(ByteArrayInputStream(bytes)).use { z ->
                while (true) {
                    val e = z.nextEntry ?: break
                    if (e.isDirectory) continue
                    val out = ByteArrayOutputStream()
                    z.copyTo(out)
                    val data = out.toByteArray()
                    val head = String(data.copyOfRange(0, minOf(data.size, 4000)), Charsets.ISO_8859_1)
                    if (head.contains("OBSERVATION DATA") || head.contains("CRINEX VERS")) return Packing.ZIP to data
                }
            }
            throw IllegalArgumentException("No RINEX observation file inside $fileName")
        }
        if (n.endsWith(".z")) return Packing.UNIX_COMPRESS to bytes
        return (if (isHatanaka(bytes)) Packing.HATANAKA else Packing.PLAIN) to bytes
    }

    private fun isHatanaka(b: ByteArray) = String(b.copyOfRange(0, minOf(b.size, 200)), Charsets.ISO_8859_1).contains("CRINEX VERS")

    private fun headerTime(line: String): LocalDateTime? = runCatching {
        val v = line.substring(0, 43).trim().split(Regex("\\s+"))
        val sec = v[5].toDouble()
        LocalDateTime.of(v[0].toInt(), v[1].toInt(), v[2].toInt(), v[3].toInt(), v[4].toInt(), sec.toInt(), ((sec - sec.toInt()) * 1e9).toLong().toInt())
    }.getOrNull()

    private val V2_EPOCH = Regex("""^ ([ \d]\d) ([ \d]\d) ([ \d]\d) ([ \d]\d) ([ \d]\d) ([ \d]\d\.\d{7})  ([0-6])([ \d]{3})""")
    private val V3_EPOCH = Regex("""^> (\d{4}) ([ \d]\d) ([ \d]\d) ([ \d]\d) ([ \d]\d) ([ \d]\d\.\d{7})  ([0-6])""")

    internal fun epochV2(l: String): LocalDateTime? {
        val m = V2_EPOCH.find(l) ?: return null
        if (m.groupValues[7] != "0" && m.groupValues[7] != "1") return null // event records, not observations
        val yy = m.groupValues[1].trim().toInt()
        return time(if (yy < 80) 2000 + yy else 1900 + yy, m.groupValues.subList(2, 7))
    }

    internal fun epochV3(l: String): LocalDateTime? {
        if (!l.startsWith(">")) return null
        val m = V3_EPOCH.find(l) ?: return null
        if (m.groupValues[7] != "0" && m.groupValues[7] != "1") return null
        return time(m.groupValues[1].toInt(), m.groupValues.subList(2, 7))
    }

    private fun time(year: Int, v: List<String>): LocalDateTime? = runCatching {
        val sec = v[4].trim().toDouble()
        val whole = sec.toInt()
        LocalDateTime.of(year, v[0].trim().toInt(), v[1].trim().toInt(), v[2].trim().toInt(), v[3].trim().toInt(), whole, Math.round((sec - whole) * 1e7).toInt() * 100)
    }.getOrNull()
}
