// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.nmea

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class NmeaStreamParserTest {

    private val good = nmea("GNGGA,172814.00,3731.12345,N,10501.54321,W,4,18,0.6,1609.344,M,-17.234,M,1.0,0001")
    private val bad = good.dropLast(2) + "00"
    private val unchecked = good.substringBefore('*')

    @Test
    fun `counts bad and missing checksums`() {
        val p = NmeaStreamParser()
        val out = p.feed(good.crlf() + bad.crlf() + unchecked.crlf())
        assertEquals(1, out.size)
        assertEquals(NmeaStreamParser.Stats(1, 1, 1, 0, 0), p.stats)
    }

    @Test
    fun `missing checksum allowed when the equipment profile says so`() {
        val p = NmeaStreamParser(requireChecksum = false)
        val out = p.feed(unchecked.crlf())
        assertEquals(1, out.size)
        assertEquals(1, p.stats.missingChecksum)
    }

    @Test
    fun `replays a realistic one-second burst`() {
        val burst = listOf(
            good,
            nmea("GNGSA,A,3,05,07,13,15,18,20,23,24,,,,,1.2,0.6,1.0,1"),
            nmea("GNGST,172814.00,0.006,0.010,0.008,45.0,0.009,0.012,0.015"),
            nmea("GNRMC,172814.00,A,3731.12345,N,10501.54321,W,0.010,,131026,,,R,V"),
            nmea("GPGSV,1,1,04,05,45,120,48,07,30,250,44,13,60,010,50,15,12,300,40,1"),
        ).joinToString("\r\n", postfix = "\r\n").toByteArray()

        val p = NmeaStreamParser()
        val agg = GnssStateAggregator()
        // Deliver in uneven Bluetooth-sized chunks.
        var i = 0
        val sizes = intArrayOf(17, 64, 3, 128, 40, 500)
        var k = 0
        while (i < burst.size) {
            val n = minOf(sizes[k++ % sizes.size], burst.size - i)
            p.feed(burst, i, n).forEach { agg.accept(it, 0L) }
            i += n
        }
        val s = agg.state
        assertEquals(5L, p.stats.accepted)
        assertEquals(FixQuality.RTK_FIXED, s.fixQuality)
        assertEquals(1.2, s.pdop!!, EPS)
        assertEquals(true, s.precisionMatchesEpoch)
        assertEquals(4, s.satellitesInView.values.sumOf { it.size })
        assertEquals(java.time.LocalDate.of(2026, 10, 13), s.date)
    }
}
