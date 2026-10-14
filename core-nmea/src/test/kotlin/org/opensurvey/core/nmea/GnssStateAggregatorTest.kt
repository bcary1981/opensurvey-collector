// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.nmea

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GnssStateAggregatorTest {

    private val ggaT1 = nmea("GNGGA,172814.00,3731.12345,N,10501.54321,W,4,18,0.6,1609.344,M,-17.234,M,1.0,0001")
    private val gstT1 = nmea("GNGST,172814.00,0.006,0.010,0.008,45.0,0.009,0.012,0.015")
    private val ggaT2 = nmea("GNGGA,172815.00,3731.12346,N,10501.54322,W,5,17,0.7,1609.350,M,-17.234,M,2.0,0001")

    private fun run(vararg lines: String): Pair<GnssStateAggregator, List<GnssStateAggregator.Update>> {
        val parser = NmeaStreamParser()
        val agg = GnssStateAggregator()
        var t = 1000L
        val updates = lines.flatMap { parser.feed(it.crlf()) }.map { agg.accept(it, t++) }
        return agg to updates
    }

    @Test
    fun `GST after GGA pairs to the same epoch`() {
        val (agg, updates) = run(ggaT1, gstT1)
        assertTrue(updates[0].newEpoch)
        assertFalse(updates[1].newEpoch)
        val s = agg.state
        assertTrue(s.precisionMatchesEpoch)
        assertEquals(0.015, s.horizontalSigma!!, EPS)
        assertEquals(FixQuality.RTK_FIXED, s.fixQuality)
        assertEquals(1609.344 - 17.234, s.ellipsoidHeight!!, EPS)
        assertEquals(1000L, s.receivedAtMillis)
    }

    @Test
    fun `GST before GGA also pairs`() {
        val (agg, _) = run(gstT1, ggaT1)
        assertTrue(agg.state.precisionMatchesEpoch)
    }

    @Test
    fun `stale GST from a previous epoch is not trusted`() {
        val (agg, _) = run(ggaT1, gstT1, ggaT2)
        val s = agg.state
        assertFalse(s.precisionMatchesEpoch)
        assertEquals(FixQuality.RTK_FLOAT, s.fixQuality)
    }

    @Test
    fun `multi-constellation GSA keeps satellites per system`() {
        val (agg, _) = run(
            nmea("GNGSA,A,3,05,07,13,,,,,,,,,,1.2,0.6,1.0,1"),
            nmea("GNGSA,A,3,65,66,,,,,,,,,,,1.2,0.6,1.0,2"),
        )
        assertEquals(listOf(5, 7, 13), agg.state.usedSatelliteIds["SYS1"])
        assertEquals(listOf(65, 66), agg.state.usedSatelliteIds["SYS2"])
        assertEquals(1.2, agg.state.pdop!!, EPS)
    }

    @Test
    fun `GSV parts assemble into one satellite list`() {
        val (agg, _) = run(
            nmea("GPGSV,2,1,5,05,45,120,48,07,30,250,44,13,60,010,50,15,12,300,"),
            nmea("GPGSV,2,2,5,18,05,180,30"),
        )
        assertEquals(5, agg.state.satellitesInView["GP"]!!.size)
    }

    @Test
    fun `GSV cycle missing part 1 is ignored`() {
        val (agg, _) = run(nmea("GPGSV,2,2,5,18,05,180,30"))
        assertNull(agg.state.satellitesInView["GP"])
    }

    @Test
    fun `losing the fix clears the position`() {
        val (agg, _) = run(ggaT1, nmea("GNGGA,172816.00,,,,,0,00,99.99,,,,,,"))
        assertFalse(agg.state.hasPosition)
        assertNull(agg.state.latitude)
    }
}
