// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.nmea

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.opensurvey.core.nmea.receivers.CommandSet
import org.opensurvey.core.nmea.receivers.LocationFix
import org.opensurvey.core.nmea.receivers.LocationNmea
import org.opensurvey.core.nmea.receivers.ReceiverDetector
import org.opensurvey.core.nmea.receivers.ReceiverMakes
import org.opensurvey.core.nmea.receivers.ReceiverSetup
import java.time.Instant

class ReceiverSetupTest {
    private fun text(c: org.opensurvey.core.nmea.receivers.SetupCommand) = c.bytes.toString(Charsets.US_ASCII)

    @Test fun `UBX frames carry the right header, length and Fletcher checksum`() {
        // UBX-MON-VER poll: B5 62 0A 04 00 00 0E 34 (from the u-blox interface description).
        val f = ReceiverSetup.ubxFrame(0x0A, 0x04, ByteArray(0))
        assertEquals(listOf(0xB5, 0x62, 0x0A, 0x04, 0x00, 0x00, 0x0E, 0x34), f.map { it.toInt() and 0xFF })
    }

    @Test fun `VALSET packs keys little-endian with each key's value size`() {
        val p = ReceiverSetup.valset(0x03, listOf(0x10930006L to 1L, 0x30210001L to 200L, 0x209100bbL to 5L))
        assertEquals(listOf(0x00, 0x03, 0x00, 0x00), p.take(4).map { it.toInt() and 0xFF })
        // L key: 4 key bytes + 1 value byte; U2: 4 + 2; U1: 4 + 1.
        assertEquals(4 + 5 + 6 + 5, p.size)
        assertEquals(listOf(0x06, 0x00, 0x93, 0x10, 0x01), p.slice(4..8).map { it.toInt() and 0xFF })
        assertEquals(listOf(0x01, 0x00, 0x21, 0x30, 0xC8, 0x00), p.slice(9..14).map { it.toInt() and 0xFF })
    }

    @Test fun `u-blox setup covers UART1, UART2 and USB, high-precision NMEA and the rate`() {
        val cmds = ReceiverSetup.commands(CommandSet.UBX, 5, save = false)
        val valset = cmds.last()
        assertTrue(valset.label.startsWith("UBX-CFG-VALSET"))
        assertEquals(0x8A, valset.bytes[3].toInt() and 0xFF)
        // 3 ports × (2 protocol flags + 6 messages) + high precision + rate.
        assertTrue(valset.label.contains("26 keys"))
        assertTrue(cmds.any { it.label == "UBX-CFG-MSG GST" })
        val saved = ReceiverSetup.commands(CommandSet.UBX, 1, save = true)
        assertEquals(0x07, saved.first { it.label.startsWith("UBX-CFG-VALSET") }.bytes[7].toInt()) // RAM + BBR + flash
        assertTrue(saved.last().label.contains("save"))
    }

    @Test fun `ASCII command sets follow each maker's documented syntax`() {
        assertEquals(
            listOf("gngga 0.2\r\n", "gpgst 0.2\r\n", "gnrmc 0.2\r\n", "gngsa 1\r\n", "gngsv 1\r\n", "gpzda 1\r\n", "saveconfig\r\n"),
            ReceiverSetup.commands(CommandSet.UNICORE, 5, save = true).map(::text),
        )
        assertEquals("LOG GPGGA ONTIME 0.1\r\n", text(ReceiverSetup.commands(CommandSet.NOVATEL, 10, false)[0]))
        assertEquals("\$JASC,GPGGA,10\r\n", text(ReceiverSetup.commands(CommandSet.HEMISPHERE, 10, false)[0]))
        assertEquals("\$JSAVE\r\n", text(ReceiverSetup.commands(CommandSet.HEMISPHERE, 1, true).last()))
        assertEquals("em,/cur/term,/msg/nmea/{GGA,GST,RMC}:1\r\n", text(ReceiverSetup.commands(CommandSet.GREIS, 1, false)[0]))
        val sep = ReceiverSetup.commands(CommandSet.SEPTENTRIO, 5, true, "BT01").map(::text)
        assertEquals(listOf("sdio, BT01, auto, +NMEA\r", "sno, Stream9, BT01, GGA+GST+RMC, msec200\r", "sno, Stream10, BT01, GSA+GSV+ZDA, sec1\r", "eccf, Current, Boot\r"), sep)
        assertThrows(IllegalArgumentException::class.java) { ReceiverSetup.commands(CommandSet.SEPTENTRIO, 1, false) }
        assertTrue(ReceiverSetup.commands(CommandSet.NONE, 1, false).isEmpty())
        assertEquals("0.5", ReceiverSetup.period(2))
    }

    @Test fun `makes from Bluetooth names`() {
        assertEquals("trimble", ReceiverMakes.fromName("R12i, 6131F00123")?.id)
        assertEquals("emlid", ReceiverMakes.fromName("Reach RS2+:3A:1F")?.id)
        assertEquals("topcon", ReceiverMakes.fromName("HiPer VR 1234")?.id)
        assertEquals("ublox", ReceiverMakes.fromName("SparkFun RTK Facet")?.id)
        assertEquals("unicore", ReceiverMakes.fromName("RTK Torch-AB12")?.id)
        assertEquals("hemisphere", ReceiverMakes.fromName("Geode GNS3M")?.id)
        assertEquals("leica", ReceiverMakes.fromName("GS18 T 3421")?.id)
        assertNull(ReceiverMakes.fromName("JBL Speaker"))
    }
}

class ReceiverDetectorTest {
    private var now = 0L
    private fun d() = ReceiverDetector { now }
    private fun nmeaLine(body: String) = "\$$body*${NmeaChecksum.hex(body)}\r\n"

    @Test fun `u-blox from UBX frames and the TXT banner, with the GGA rate`() {
        val det = d()
        val ubx = ReceiverSetup.ubxFrame(0x05, 0x01, byteArrayOf(0x06, 0x8A.toByte()))
        det.feed(ubx)
        for (i in 0 until 6) {
            now = i * 200L
            det.feed(nmeaLine("GNGGA,120000.${i * 2}0,3730.0,N,10500.0,W,4,20,0.6,1600.0,M,-17.0,M,1.0,0001").toByteArray())
        }
        val r = det.feed(nmeaLine("GNTXT,01,01,02,u-blox AG - www.u-blox.com").toByteArray())
        assertEquals(CommandSet.UBX, r.commands)
        assertEquals(5.0, r.ggaRateHz!!, 1e-9)
        assertEquals(6, r.sentences["GGA"])
        assertTrue(r.problems().any { it.startsWith("No GST") })
    }

    @Test fun `Septentrio prompt gives the port`() {
        val r = d().feed("\r\nBT01>".toByteArray())
        assertEquals(CommandSet.SEPTENTRIO, r.commands)
        assertEquals("BT01", r.septentrioPort)
        assertEquals("COM1", d().feed("\$R: sno, Stream1\r\n  NMEAOutput...\r\nCOM1>".toByteArray()).septentrioPort)
    }

    @Test fun `Unicore, NovAtel, Hemisphere, Topcon and makers that only identify themselves`() {
        assertEquals(CommandSet.UNICORE, d().feed("#BESTNAVA,COM1,0,55.0,FINESTEERING;SOL_COMPUTED\r\n".toByteArray()).commands)
        assertEquals(CommandSet.UNICORE, d().feed("\$command,gngga 1,response: OK*45\r\n".toByteArray()).commands)
        assertEquals(CommandSet.NOVATEL, d().feed("<OK\r\n#BESTPOSA,COM1,0,72.5;SOL_COMPUTED\r\n".toByteArray()).commands)
        assertEquals(CommandSet.HEMISPHERE, d().feed(nmeaLine("PSAT,HPR,120000.00,1.0,2.0,,N").toByteArray()).commands)
        assertEquals(CommandSet.GREIS, d().feed(nmeaLine("PTPS,STATUS,1").toByteArray()).commands)
        val trimble = d().feed(nmeaLine("PTNL,GGK,120000.00,101526,3730.0,N,10500.0,W,3,12,1.1,EHT1600.0,M").toByteArray())
        assertNull(trimble.commands)
        assertEquals("Trimble", trimble.maker)
        val bin = d().feed(byteArrayOf(0xAA.toByte(), 0x44, 0x12, 0x1C, 0, 0x12))
        assertEquals(CommandSet.NOVATEL, bin.commands)
        assertEquals(CommandSet.UNICORE, d().feed(byteArrayOf(0xAA.toByte(), 0x44, 0xB5.toByte(), 0, 0)).commands)
        val empty = d().feed(ByteArray(0))
        assertEquals(1, empty.problems().size)
    }
}

class LocationNmeaTest {
    @Test fun `a phone or vendor-app location becomes GGA, GST and RMC the parser accepts`() {
        val fix = LocationFix(Instant.parse("2026-10-15T19:30:05.250Z"), 39.7392358, -104.9902510, 1600.123, 0.014, 0.025, 21, fixQuality = 1, speedMetersPerSecond = 0.0, bearingDeg = 0.0)
        val text = LocationNmea.sentences(fix).joinToString("")
        val p = NmeaStreamParser()
        val msgs = p.feed(text.toByteArray())
        assertEquals(3, msgs.size)
        val agg = GnssStateAggregator()
        msgs.forEach { agg.accept(it, 0) }
        val s = agg.state
        assertEquals(39.7392358, s.latitude!!, 1e-9)
        assertEquals(-104.9902510, s.longitude!!, 1e-9)
        assertEquals(1600.123, s.ellipsoidHeight!!, 1e-6)
        assertEquals(FixQuality.AUTONOMOUS, s.fixQuality)
        assertEquals(0.014, s.horizontalSigma!!, 1e-3)
        assertEquals(0.025, s.sigmaHeight!!, 1e-9)
        assertTrue(s.precisionMatchesEpoch)
        assertEquals(java.time.LocalDate.of(2026, 10, 15), s.date)
        assertEquals(21, s.satellitesUsed)
    }
}
