// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.nmea

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.LocalTime

class NmeaDecoderTest {

    private fun decode(line: String) = NmeaDecoder.decode(NmeaSentence.parse(line)!!)

    @Test
    fun `GGA RTK fixed in the western hemisphere`() {
        val m = decode(nmea("GNGGA,172814.50,3731.12345,N,10501.54321,W,4,18,0.6,1609.344,M,-17.234,M,1.0,0001")) as GgaMessage
        assertEquals(LocalTime.of(17, 28, 14, 500_000_000), m.utcTime)
        assertEquals(37.0 + 31.12345 / 60.0, m.latitude!!, EPS)
        assertEquals(-(105.0 + 1.54321 / 60.0), m.longitude!!, EPS)
        assertEquals(FixQuality.RTK_FIXED, m.fixQuality)
        assertTrue(m.fixQuality.isRtk)
        assertEquals(18, m.satellitesUsed)
        assertEquals(0.6, m.hdop!!, EPS)
        assertEquals(1609.344 - 17.234, m.ellipsoidHeight!!, EPS)
        assertEquals(1.0, m.correctionAgeSeconds!!, EPS)
        assertEquals("0001", m.baseStationId)
        assertTrue(m.hasPosition)
    }

    @Test
    fun `GGA southern and eastern hemispheres`() {
        val m = decode(nmea("GPGGA,000000,3352.5000,S,15112.7500,E,5,10,0.9,20.0,M,22.0,M,,")) as GgaMessage
        assertEquals(-(33.0 + 52.5 / 60.0), m.latitude!!, EPS)
        assertEquals(151.0 + 12.75 / 60.0, m.longitude!!, EPS)
        assertEquals(FixQuality.RTK_FLOAT, m.fixQuality)
        assertNull(m.correctionAgeSeconds)
        assertNull(m.baseStationId)
    }

    @Test
    fun `GGA with no fix has empty fields and no position`() {
        val m = decode(nmea("GPGGA,172814.00,,,,,0,00,99.99,,,,,,")) as GgaMessage
        assertNull(m.latitude)
        assertNull(m.ellipsoidHeight)
        assertEquals(FixQuality.INVALID, m.fixQuality)
        assertFalse(m.hasPosition)
    }

    @Test
    fun `GGA preserves full receiver precision`() {
        // 8 decimal places of minutes is about 0.02 mm; nothing may be rounded away.
        val m = decode(nmea("GNGGA,172814.00,3731.12345678,N,10501.54321098,W,4,18,0.6,1609.3441,M,-17.2340,M,1.0,0001")) as GgaMessage
        assertEquals(37.0 + 31.12345678 / 60.0, m.latitude!!, 1e-12)
        assertEquals(-(105.0 + 1.54321098 / 60.0), m.longitude!!, 1e-12)
    }

    @Test
    fun `unknown fix quality maps to UNKNOWN`() {
        val m = decode(nmea("GPGGA,172814.00,3731.1,N,10501.5,W,9,10,0.9,1.0,M,1.0,M,,")) as GgaMessage
        assertEquals(FixQuality.UNKNOWN, m.fixQuality)
    }

    @Test
    fun `invalid coordinates decode to null instead of bad numbers`() {
        val m = decode(nmea("GPGGA,172814.00,9131.1,N,10560.5,W,1,10,0.9,1.0,M,1.0,M,,")) as GgaMessage
        assertNull(m.latitude) // 91 degrees
        assertNull(m.longitude) // 60 minutes
    }

    @Test
    fun `GST precisions`() {
        val m = decode(nmea("GNGST,172814.00,0.006,0.010,0.008,45.0,0.009,0.012,0.015")) as GstMessage
        assertEquals(0.009, m.sigmaLatitude!!, EPS)
        assertEquals(0.012, m.sigmaLongitude!!, EPS)
        assertEquals(0.015, m.sigmaHeight!!, EPS)
        assertEquals(0.015, m.horizontalSigma!!, EPS) // 3-4-5 triangle
    }

    @Test
    fun `GSA with NMEA 4_10 system id`() {
        val m = decode(nmea("GNGSA,A,3,05,07,13,15,18,20,23,24,,,,,1.2,0.6,1.0,1")) as GsaMessage
        assertEquals(GsaFixType.FIX_3D, m.fixType)
        assertEquals(listOf(5, 7, 13, 15, 18, 20, 23, 24), m.satelliteIds)
        assertEquals(1.2, m.pdop!!, EPS)
        assertEquals(1.0, m.vdop!!, EPS)
        assertEquals(1, m.systemId)
    }

    @Test
    fun `GSA without system id`() {
        val m = decode(nmea("GPGSA,A,3,05,07,,,,,,,,,,,2.1,1.1,1.8")) as GsaMessage
        assertNull(m.systemId)
        assertEquals(2.1, m.pdop!!, EPS)
    }

    @Test
    fun `RMC date speed and mode`() {
        val m = decode(nmea("GNRMC,172814.00,A,3731.12345,N,10501.54321,W,1.944,90.0,131026,,,R,V")) as RmcMessage
        assertTrue(m.valid)
        assertEquals(LocalDate.of(2026, 10, 13), m.date)
        assertEquals(1.0, m.speedMetersPerSecond!!, 1e-3)
        assertEquals('R', m.modeIndicator)
    }

    @Test
    fun `GSV parses satellite groups and 4_10 signal id`() {
        val m = decode(nmea("GPGSV,3,1,11,05,45,120,48,07,30,250,44,13,60,010,50,15,12,300,,1")) as GsvMessage
        assertEquals(3, m.totalMessages)
        assertEquals(1, m.messageNumber)
        assertEquals(11, m.satellitesInView)
        assertEquals(4, m.satellites.size)
        assertEquals(SatelliteInView(15, 12, 300, null), m.satellites[3])
        assertEquals("1", m.signalId)
    }

    @Test
    fun `unsupported sentence types pass through`() {
        val m = decode(nmea("GPZDA,172814.00,13,10,2026,00,00"))
        assertTrue(m is UnsupportedMessage)
    }
}
