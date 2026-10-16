// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.io.gnss

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Duration
import java.time.LocalDateTime
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class GnssFilesTest {
    // --- A RINEX 2.11 file built line by line --------------------------------------------------

    private fun hdr(body: String, label: String) = body.padEnd(60) + label + "\n"

    private fun rinex2(start: LocalDateTime, epochs: Int, stepSeconds: Long, types: List<String> = listOf("L1", "L2", "C1", "P2"), antenna: String = "TRM115000.00    NONE"): String {
        val sb = StringBuilder()
        sb.append(hdr("     2.11           OBSERVATION DATA    G (GPS)", "RINEX VERSION / TYPE"))
        sb.append(hdr("BASE1", "MARKER NAME"))
        sb.append(hdr("5234K12345          TRIMBLE R980        6.12", "REC # / TYPE / VERS"))
        sb.append(hdr("1441012345          $antenna", "ANT # / TYPE"))
        sb.append(hdr("  -1296596.7444 -4755861.7926  4036321.3231", "APPROX POSITION XYZ"))
        sb.append(hdr("        1.7295        0.0000        0.0000", "ANTENNA: DELTA H/E/N"))
        sb.append(hdr(String.format("%6d", types.size) + types.joinToString("") { "    $it" }, "# / TYPES OF OBSERV"))
        sb.append(hdr("    30.000", "INTERVAL"))
        sb.append(hdr(String.format("%6d%6d%6d%6d%6d%13.7f     GPS", start.year, start.monthValue, start.dayOfMonth, start.hour, start.minute, 0.0), "TIME OF FIRST OBS"))
        sb.append(hdr("", "END OF HEADER"))
        for (k in 0 until epochs) {
            val t = start.plusSeconds(k * stepSeconds)
            sb.append(String.format(" %02d %2d %2d %2d %2d %10.7f  0  2G05G12\n", t.year % 100, t.monthValue, t.dayOfMonth, t.hour, t.minute, t.second.toDouble()))
            repeat(2) { sb.append("  23619095.450 8  18404592.348 4  23619112.008    23619120.124\n") }
        }
        return sb.toString()
    }

    @Test fun `reads a RINEX 2 header and counts its epochs`() {
        val start = LocalDateTime.of(2026, 10, 14, 12, 15, 0)
        val text = rinex2(start, epochs = 2 * 120 + 1, stepSeconds = 30)
        val info = RinexReader.inspect("76552870.26o", text.toByteArray())
        assertEquals(2.11, info.version, 1e-9)
        assertEquals("BASE1", info.markerName)
        assertEquals("TRIMBLE R980", info.receiverType)
        assertEquals("TRM115000.00 NONE", info.antennaType)
        assertEquals(1.7295, info.antennaHeight!!, 1e-9)
        assertEquals(241, info.epochs)
        assertEquals(Duration.ofHours(2), info.duration)
        assertEquals(30.0, info.intervalSeconds!!, 1e-9)
        assertTrue(info.gpsDualFrequency && info.gpsHasP2 && info.gpsHasL1Code)
        assertEquals(0, info.midnightsCrossed)
        assertEquals(RawFileKind.RINEX_OBS, RinexReader.kind("76552870.26o", text.toByteArray()))
        assertEquals(RawFileKind.TRIMBLE_NATIVE, RinexReader.kind("76552870.T04", ByteArray(0)))
        assertEquals(RawFileKind.RINEX_NAV, RinexReader.kind("brdc2870.26n", ByteArray(0)))
    }

    @Test fun `gzip and zip are unpacked and navigation files are refused`() {
        val text = rinex2(LocalDateTime.of(2026, 10, 14, 0, 0), 10, 30).toByteArray()
        val gz = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(text) } }.toByteArray()
        assertEquals(Packing.GZIP, RinexReader.inspect("base.26o.gz", gz).packing)
        val zip = ByteArrayOutputStream().also { o -> ZipOutputStream(o).use { z -> z.putNextEntry(ZipEntry("base.26n")); z.write("nav".toByteArray()); z.putNextEntry(ZipEntry("base.26o")); z.write(text) } }.toByteArray()
        val zi = RinexReader.inspect("base.zip", zip)
        assertEquals(Packing.ZIP, zi.packing)
        assertEquals(10, zi.epochs)
        val nav = hdr("     2.11           N: GPS NAV DATA", "RINEX VERSION / TYPE") + hdr("", "END OF HEADER")
        assertThrows(IllegalArgumentException::class.java) { RinexReader.inspect("brdc.26n", nav.toByteArray()) }
    }

    @Test fun `OPUS rules choose the processor and catch what OPUS rejects`() {
        val email = "crew@example.com"
        val twoHours = RinexReader.inspect("a.26o", rinex2(LocalDateTime.of(2026, 10, 14, 12, 0), 241, 30).toByteArray())
        val plan = OpusRules.check(twoHours, "TRM115000.00 NONE", 1.7295, email, setOf("TRM115000.00 NONE"))
        assertEquals(OpusProcessor.STATIC, plan.processor)
        assertTrue(plan.canSubmit)
        assertTrue(plan.warnings.any { it.startsWith("Sessions of 4 hours") })

        val rs = RinexReader.inspect("b.26o", rinex2(LocalDateTime.of(2026, 10, 14, 12, 0), 61, 30).toByteArray())
        assertEquals(OpusProcessor.RAPID_STATIC, OpusRules.check(rs, "TRM115000.00 NONE", 1.7295, email).processor)

        val short = RinexReader.inspect("c.26o", rinex2(LocalDateTime.of(2026, 10, 14, 12, 0), 20, 30).toByteArray())
        assertTrue(OpusRules.check(short, "TRM115000.00 NONE", 1.5, email).errors.any { it.contains("at least 15 minutes") })

        val l1 = RinexReader.inspect("d.26o", rinex2(LocalDateTime.of(2026, 10, 14, 12, 0), 241, 30, types = listOf("L1", "C1")).toByteArray())
        assertTrue(OpusRules.check(l1, "TRM115000.00 NONE", 1.5, email).errors.any { it.contains("L1 and L2") })

        val noP2 = RinexReader.inspect("e.26o", rinex2(LocalDateTime.of(2026, 10, 14, 12, 0), 61, 30, types = listOf("L1", "L2", "C1")).toByteArray())
        assertTrue(OpusRules.check(noP2, "TRM115000.00 NONE", 1.5, email).warnings.any { it.contains("P2") })

        val midnights = RinexReader.inspect("f.26o", rinex2(LocalDateTime.of(2026, 10, 14, 23, 0), 26 * 60 + 1, 60).toByteArray())
        assertTrue(OpusRules.check(midnights, "TRM115000.00 NONE", 1.5, email).errors.any { it.contains("midnight 2 times") })

        val bad = OpusRules.check(twoHours, "NOTAREAL ANT", 12.0, "nope", setOf("TRM115000.00 NONE"))
        assertEquals(3, bad.errors.size)
        assertFalse(bad.canSubmit)
        assertTrue(OpusRules.check(twoHours, "TRM57971.00 NONE", 1.80, email).warnings.size >= 2)
    }

    @Test fun `ANTEX types skip satellites and search puts prefixes first`() {
        val atx = listOf(
            "BLOCK IIF           G01                 G063      2010-028A TYPE / SERIAL NO",
            "TRM115000.00    NONE                                        TYPE / SERIAL NO",
            "TRM57971.00     TZGD                                        TYPE / SERIAL NO",
            "LEIGS18         NONE                                        TYPE / SERIAL NO",
            "ASHTECH TRM115000.00                                        COMMENT",
        ).joinToString("\n")
        val codes = AntexTypes.parse(atx)
        assertEquals(listOf("LEIGS18 NONE", "TRM115000.00 NONE", "TRM57971.00 TZGD"), codes)
        assertEquals(listOf("TRM115000.00 NONE", "TRM57971.00 TZGD"), AntexTypes.search(codes, "trm"))
        assertEquals(listOf("LEIGS18 NONE"), AntexTypes.search(codes, "gs18"))
    }

    @Test fun `OPUS solution report gives NAD 83 and ITRF positions and quality flags`() {
        val report = """
            |      USER: crew@example.com                      DATE: October 15, 2026
            |RINEX FILE: 76552870.26o                          TIME: 17:28:17 UTC
            |
            |  SOFTWARE: page5  2008.25 master270.pl 160321      START: 2026/10/14  12:15:55
            | EPHEMERIS: igr24136.eph [rapid]                    STOP: 2026/10/14  14:16:33
            |  NAV FILE: brdc2870.26n                        OBS USED:  7338 /  8176   :  89%
            |  ANT NAME: TRM115000.00    NONE             # FIXED AMB:    41 /    95   :  43%
            |ARP HEIGHT: 1.7295                      OVERALL RMS: 0.018(m)
            |
            | REF FRAME: NAD_83(2011)(EPOCH:2010.0000)              ITRF2014 (EPOCH:2026.7861)
            |
            |         X:     -1296596.744(m)   0.012(m)          -1296597.701(m)   0.012(m)
            |       LAT:   39 30  0.00000      0.008(m)        39 30  0.02261      0.008(m)
            |     E LON:  254 45  0.00000      0.011(m)       254 44 59.95111      0.011(m)
            |     W LON:  105 15  0.00000      0.011(m)       105 15  0.04889      0.011(m)
            |    EL HGT:         1598.394(m)   0.062(m)              1597.329(m)   0.062(m)
            | ORTHO HGT:         1615.120(m)   0.071(m) [NAVD88 (Computed using GEOID18)]
        """.trimMargin()
        val s = OpusReport.parse(report)
        assertEquals("76552870.26o", s.rinexFile)
        assertEquals("TRM115000.00 NONE", s.antenna)
        assertEquals(1.7295, s.arpHeight!!, 1e-9)
        assertEquals("2026/10/14  12:15:55", s.start)
        assertEquals(89, s.obsUsedPercent)
        assertEquals(43, s.fixedAmbiguityPercent)
        assertEquals(0.018, s.rmsMeters!!, 1e-9)
        assertEquals("NAD_83(2011)(EPOCH:2010.0000)", s.primary.frame)
        assertEquals(39.5, s.primary.latitude, 1e-12)
        assertEquals(-105.25, s.primary.longitude, 1e-12)
        assertEquals(1598.394, s.primary.ellipsoidHeight, 1e-9)
        assertEquals(0.062, s.primary.sigmaHeight!!, 1e-9)
        assertEquals("ITRF2014 (EPOCH:2026.7861)", s.itrf!!.frame)
        assertEquals(-(105 + 15 / 60.0 + 0.04889 / 3600), s.itrf!!.longitude, 1e-12)
        assertEquals(1615.120, s.orthometricHeight!!, 1e-9)
        assertEquals("NAVD88 (Computed using GEOID18)", s.geoidNote)
        val q = s.qualityWarnings()
        assertEquals(3, q.size, q.toString()) // obs used, ambiguities, height uncertainty
        assertThrows(IllegalArgumentException::class.java) { OpusReport.parse("Hello") }
    }

    // --- u-blox RAWX to RINEX 3 ------------------------------------------------------------------

    private fun rawx(week: Int, tow: Double, meas: List<IntArray>, lockOverride: Int? = null): ByteArray {
        val p = ByteBuffer.allocate(16 + 32 * meas.size).order(ByteOrder.LITTLE_ENDIAN)
        p.putDouble(0, tow); p.putShort(8, week.toShort()); p.put(10, 18); p.put(11, meas.size.toByte()); p.put(13, 1)
        meas.forEachIndexed { k, m -> // gnss, sv, sig, cno, trkStat
            val o = 16 + 32 * k
            p.putDouble(o, 20_000_000.0 + m[1] * 1000 + m[2] * 0.5)
            p.putDouble(o + 8, 105_000_000.25 + m[1])
            p.putFloat(o + 16, -1234.5f)
            p.put(o + 20, m[0].toByte()); p.put(o + 21, m[1].toByte()); p.put(o + 22, m[2].toByte())
            p.putShort(o + 24, (lockOverride ?: 64000).toShort()); p.put(o + 26, m[3].toByte()); p.put(o + 30, m[4].toByte())
        }
        val payload = p.array()
        val head = byteArrayOf(0x02, 0x15, (payload.size and 0xFF).toByte(), (payload.size shr 8).toByte())
        var a = 0; var b = 0
        for (x in head + payload) { a = (a + (x.toInt() and 0xFF)) and 0xFF; b = (b + a) and 0xFF }
        return byteArrayOf(0xB5.toByte(), 0x62) + head + payload + byteArrayOf(a.toByte(), b.toByte())
    }

    @Test fun `u-blox raw measurements become a RINEX 3 GPS file OPUS can read`() {
        val meas = listOf(intArrayOf(0, 5, 0, 45, 0x07), intArrayOf(0, 5, 3, 40, 0x07), intArrayOf(0, 12, 0, 38, 0x03), intArrayOf(2, 7, 0, 40, 0x07))
        val log = ByteArrayOutputStream()
        log.write("\$GNGGA,junk*00\r\n".toByteArray())
        for (k in 0 until 241) log.write(rawx(2000, 43200.0 + k * 30, meas, lockOverride = if (k == 100) 10 else null))
        log.write(byteArrayOf(0xB5.toByte(), 0x62, 0x02, 0x15, 4, 0, 1, 2, 3, 4, 0, 0)) // bad checksum
        val conv = UbxRinex.convert(log.toByteArray(), RinexStation(markerName = "BASE1", antennaType = "TRM115000.00 NONE", antennaHeight = 1.7295), now = LocalDateTime.of(2026, 10, 15, 0, 0))
        assertEquals(241, conv.epochs)
        assertEquals(LocalDateTime.of(2018, 5, 6, 12, 0), conv.first) // GPS week 2000 began on 6 May 2018
        assertEquals(listOf("C1C", "L1C", "D1C", "S1C", "C2L", "L2L", "D2L", "S2L"), conv.obsTypes)
        assertEquals(1, conv.skippedFrames)
        val lines = conv.text.lines()
        assertEquals("> 2018 05 06 12 00  0.0000000  0  2", lines.first { it.startsWith(">") })
        val g05 = lines.first { it.startsWith("G05") }
        assertEquals("G05  20005000.000 7 105000005.250 7     -1234.500 7        45.000", g05.substring(0, 3 + 16 * 4).trimEnd())
        val g12 = lines.first { it.startsWith("G12") } // L1 only, half-cycle unresolved
        assertTrue(g12.substring(3 + 16, 3 + 32).endsWith("26"), g12)
        assertTrue(lines.filter { it.startsWith("G05") }.any { it.substring(3 + 16, 3 + 32)[14] == '1' }) // lock time dropped
        assertFalse(conv.text.contains("\nE07") || conv.text.contains("\nR07")) // GPS only

        val info = RinexReader.inspect("BASE1.rnx", conv.text.toByteArray())
        assertEquals(3.04, info.version, 1e-9)
        assertEquals("TRM115000.00 NONE", info.antennaType)
        assertEquals(1.7295, info.antennaHeight!!, 1e-9)
        assertEquals(241, info.epochs)
        assertEquals(Duration.ofHours(2), info.duration)
        assertEquals(30.0, info.intervalSeconds!!, 1e-9)
        assertTrue(info.gpsDualFrequency)
        assertFalse(info.gpsHasP2)
        val thinned = UbxRinex.convert(log.toByteArray(), RinexStation(), intervalSeconds = 60.0)
        assertEquals(121, thinned.epochs)
        assertNull(UbxRinex.convert(ByteArray(10), RinexStation()).first)
    }
}
