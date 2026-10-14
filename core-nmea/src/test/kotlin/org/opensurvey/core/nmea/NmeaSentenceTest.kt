// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.nmea

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class NmeaSentenceTest {

    @Test
    fun `classic GGA example has a valid checksum`() {
        // The textbook example sentence, checksum *47 as published.
        val s = NmeaSentence.parse("\$GPGGA,123519,4807.038,N,01131.000,E,1,08,0.9,545.4,M,46.9,M,,*47")
        assertNotNull(s)
        assertEquals(ChecksumStatus.VALID, s!!.checksumStatus)
        assertEquals("GP", s.talker)
        assertEquals("GGA", s.type)
        assertEquals(14, s.fields.size)
    }

    @Test
    fun `wrong checksum is flagged, not thrown`() {
        val s = NmeaSentence.parse("\$GPGGA,123519,4807.038,N,01131.000,E,1,08,0.9,545.4,M,46.9,M,,*48")
        assertEquals(ChecksumStatus.INVALID, s!!.checksumStatus)
    }

    @Test
    fun `lowercase hex checksum is accepted`() {
        val body = "GPGGA,123519,4807.038,N,01131.000,E,1,08,0.9,545.4,M,46.9,M,,"
        val s = NmeaSentence.parse("$" + body + "*" + NmeaChecksum.hex(body).lowercase())
        assertEquals(ChecksumStatus.VALID, s!!.checksumStatus)
    }

    @Test
    fun `missing checksum is reported as missing`() {
        val s = NmeaSentence.parse("\$GPGGA,123519,4807.038,N,01131.000,E,1,08,0.9,545.4,M,46.9,M,,")
        assertEquals(ChecksumStatus.MISSING, s!!.checksumStatus)
    }

    @Test
    fun `proprietary sentences split into P talker`() {
        val s = NmeaSentence.parse(nmea("PTNL,GGK,172814.00,071296,3723.46587704,N,12202.26957864,W,3,06,1.7,EHT-6.777,M"))
        assertEquals("P", s!!.talker)
        assertEquals("TNL", s.type)
    }

    @Test
    fun `garbage is rejected`() {
        assertNull(NmeaSentence.parse("hello"))
        assertNull(NmeaSentence.parse("\$G,1,2,3*00"))
        assertNull(NmeaSentence.parse("\$GP\u0001GA,1,2*00"))
    }

    @Test
    fun `out-of-range field index returns empty string`() {
        val s = NmeaSentence.parse(nmea("GPGGA,123519"))!!
        assertEquals("", s.field(13))
    }
}
