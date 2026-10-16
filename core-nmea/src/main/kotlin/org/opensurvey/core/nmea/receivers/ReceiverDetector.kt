// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.nmea.receivers

/** What the stream says about the receiver: who made it, and whether the NMEA the app needs is there. */
public data class ReceiverReport(
    /** Best guess from the data, or null until something tells. */
    public val commands: CommandSet? = null,
    /** A maker that can't be configured but identifies itself (Trimble, Leica, Spectra…). */
    public val maker: String? = null,
    public val evidence: String? = null,
    /** Septentrio: the receiver's name for the port the app is on (from its "COM1>" prompt). */
    public val septentrioPort: String? = null,
    /** NMEA sentence types seen (GGA, GST, …) and how many. */
    public val sentences: Map<String, Int> = emptyMap(),
    /** GGA per second over the last few seconds; null before two epochs. */
    public val ggaRateHz: Double? = null,
    /** Binary data that isn't NMEA or RTCM (UBX, SBF, GSOF…), in bytes. */
    public val binaryBytes: Long = 0,
) {
    public val hasPosition: Boolean get() = (sentences["GGA"] ?: 0) > 0
    public val hasPrecision: Boolean get() = (sentences["GST"] ?: 0) > 0

    /** What's missing for survey work, in words; empty when the stream has it all. */
    public fun problems(): List<String> = buildList {
        if (sentences.isEmpty()) add("No NMEA yet. The receiver may need NMEA output switched on for this port.")
        else {
            if (!hasPosition) add("No GGA: no positions. Switch GGA on.")
            if (!hasPrecision) add("No GST: precision (σ) unknown, so styles that check precision won't accept shots. Switch GST on.")
            if ((sentences["RMC"] ?: 0) == 0 && (sentences["ZDA"] ?: 0) == 0) add("No RMC or ZDA: no date for the epoch time.")
            if ((sentences["GSA"] ?: 0) == 0) add("No GSA: PDOP unknown.")
        }
    }
}

/**
 * Watches the bytes from a receiver and recognises it by what only it sends: u-blox UBX frames
 * and \$PUBX, Septentrio SBF and its command prompt, NovAtel and Unicore ASCII and binary logs,
 * Hemisphere \$PSAT/\$J replies, Topcon \$PTPS, Trimble \$PTNL, Leica \$PLEI, Spectra/Ashtech
 * \$PASHR. Also counts NMEA sentence types and the GGA rate. Not thread-safe: one reader.
 */
public class ReceiverDetector(private val clockMillis: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private val line = StringBuilder()
    private val counts = LinkedHashMap<String, Int>()
    private val ggaTimes = ArrayDeque<Long>()
    private val votes = HashMap<CommandSet, Int>()
    private var maker: String? = null
    private var evidence: String? = null
    private var septentrioPort: String? = null
    private var binary = 0L
    private var prev = -1

    public var report: ReceiverReport = ReceiverReport()
        private set

    public fun feed(buf: ByteArray, off: Int = 0, len: Int = buf.size - off): ReceiverReport {
        for (i in off until off + len) {
            val b = buf[i].toInt() and 0xFF
            // Binary sync words.
            when {
                prev == 0xB5 && b == 0x62 -> vote(CommandSet.UBX, "u-blox UBX frames")
                prev == 0x24 && b == 0x40 -> vote(CommandSet.SEPTENTRIO, "Septentrio SBF blocks") // "$@"
                prev == 0x44 && b == 0x12 && i >= off + 2 && (buf[i - 2].toInt() and 0xFF) == 0xAA -> vote(CommandSet.NOVATEL, "NovAtel binary logs")
                prev == 0x44 && b == 0xB5 && i >= off + 2 && (buf[i - 2].toInt() and 0xFF) == 0xAA -> vote(CommandSet.UNICORE, "Unicore binary logs")
            }
            prev = b
            if (b == '\n'.code || b == '\r'.code) { endLine(); continue }
            if (b in 0x20..0x7E) {
                if (line.length < 512) line.append(b.toChar())
                // Septentrio's prompt has no line end after it.
                if (b == '>'.code) prompt()
            } else {
                binary++
                if (line.isNotEmpty() && line.length < 3) line.clear()
            }
        }
        report = ReceiverReport(
            commands = votes.maxByOrNull { it.value }?.key,
            maker = maker, evidence = evidence, septentrioPort = septentrioPort,
            sentences = LinkedHashMap(counts), ggaRateHz = rate(), binaryBytes = binary,
        )
        return report
    }

    private fun prompt() {
        val m = PROMPT.find(line.toString()) ?: return
        septentrioPort = m.groupValues[1]
        vote(CommandSet.SEPTENTRIO, "Septentrio command prompt ${m.value}", weight = 5)
        line.clear()
    }

    private fun endLine() {
        if (line.isEmpty()) return
        val s = line.toString().trim()
        line.clear()
        val start = s.indexOf('$').takeIf { it >= 0 } ?: s.indexOf('#')
        val t = if (start > 0) s.substring(start) else s
        when {
            t.startsWith("$") && t.length > 6 -> nmea(t)
            t.startsWith("#") -> {
                val name = t.drop(1).substringBefore(',').substringBefore(';').uppercase()
                if (name in UNICORE_LOGS || "UM98" in t || "UB4B0" in t) vote(CommandSet.UNICORE, "Unicore log #$name", 3)
                else vote(CommandSet.NOVATEL, "NovAtel-style log #$name")
            }
            t.startsWith("<OK") || t.startsWith("<ERROR") -> vote(CommandSet.NOVATEL, "NovAtel-style reply")
            t.startsWith("RE") && t.length > 3 && t[2].isDigit() -> vote(CommandSet.GREIS, "GRIL/GREIS reply")
        }
    }

    private fun nmea(t: String) {
        val head = t.substring(1).substringBefore(',').substringBefore('*').uppercase()
        when {
            head.startsWith("P") -> proprietary(head, t)
            head.length >= 5 && head != "COMMAND" -> {
                val type = head.substring(2)
                counts[type] = (counts[type] ?: 0) + 1
                if (type == "GGA") {
                    val now = clockMillis()
                    ggaTimes.addLast(now)
                    while (ggaTimes.size > 2 && now - ggaTimes.first() > 5_000) ggaTimes.removeFirst()
                }
                if (type == "TXT" && "u-blox" in t.lowercase()) vote(CommandSet.UBX, "u-blox \$GxTXT banner", 3)
            }
        }
        if (t.startsWith("\$command,", true) && "response" in t.lowercase()) vote(CommandSet.UNICORE, "Unicore command reply", 3)
        if (t.startsWith("\$R:") || t.startsWith("\$R?")) vote(CommandSet.SEPTENTRIO, "Septentrio command reply", 3)
    }

    private fun proprietary(head: String, t: String) {
        when {
            head.startsWith("PUBX") -> vote(CommandSet.UBX, "u-blox \$PUBX")
            head.startsWith("PSSN") -> vote(CommandSet.SEPTENTRIO, "Septentrio \$PSSN")
            head.startsWith("PSAT") || head.startsWith("PCSI") -> vote(CommandSet.HEMISPHERE, "Hemisphere \$PSAT")
            head.startsWith("PTPS") -> vote(CommandSet.GREIS, "Topcon \$PTPS")
            head.startsWith("PJPS") || head.startsWith("PJAV") -> vote(CommandSet.GREIS, "JAVAD proprietary NMEA")
            head.startsWith("PTNL") -> { maker = "Trimble"; evidence = evidence ?: "Trimble \$PTNL sentences" }
            head.startsWith("PLEI") -> { maker = "Leica"; evidence = evidence ?: "Leica \$PLEI sentences" }
            head.startsWith("PASH") -> { maker = "Spectra / Ashtech"; evidence = evidence ?: "Ashtech \$PASHR sentences" }
            head.startsWith("PEMLID") -> { maker = "Emlid"; evidence = evidence ?: "Emlid sentences" }
        }
        if (t.startsWith("\$J") || head.startsWith("J>")) vote(CommandSet.HEMISPHERE, "Hemisphere \$J reply")
    }

    private fun vote(c: CommandSet, why: String, weight: Int = 1) {
        val v = (votes[c] ?: 0) + weight
        votes[c] = v
        if (votes.maxByOrNull { it.value }?.key == c) evidence = why
    }

    private fun rate(): Double? {
        if (ggaTimes.size < 2) return null
        val span = ggaTimes.last() - ggaTimes.first()
        return if (span <= 0) null else (ggaTimes.size - 1) * 1000.0 / span
    }

    private companion object {
        val PROMPT = Regex("(?:^|\\s)((?:COM|USB|IPS|BT|IP|NTR|DSK|OTG)\\d{1,2})>")
        val UNICORE_LOGS = setOf("BESTNAVA", "AGRICA", "UNIHEADINGA", "VERSIONA", "OBSVMA", "BESTNAVXYZA", "PVTSLNA", "ADRNAVA", "SPPNAVA", "STADOPA")
    }
}
