// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.platform.ntrip

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class Rtcm3MonitorTest {

    @Test
    fun `CRC-24Q matches the published check value`() {
        // Standard check input "123456789" -> 0xCDE703 for CRC-24Q (poly 0x864CFB, init 0).
        val data = "123456789".toByteArray()
        assertEquals(0xCDE703, Rtcm3Monitor.crc24q(data, 0, data.size))
    }

    @Test
    fun `decodes base position from 1005 split across reads`() {
        val frame = rtcm1005(2003, -1288398.1234, -4718466.5678, 3954870.0001)
        val m = Rtcm3Monitor()
        m.feed(frame, 0, 7)
        m.feed(frame, 7, frame.size - 7)
        val base = m.stats.base!!
        assertEquals(2003, base.stationId)
        assertEquals(-1288398.1234, base.antennaReferencePoint.x, 1e-6)
        assertEquals(-4718466.5678, base.antennaReferencePoint.y, 1e-6)
        assertEquals(3954870.0001, base.antennaReferencePoint.z, 1e-6)
        assertNull(base.antennaHeight)
        assertEquals(1L, m.stats.messageCounts[1005])
    }

    @Test
    fun `1006 carries antenna height`() {
        val m = Rtcm3Monitor()
        m.feed(rtcm1006())
        assertEquals(2.0, m.stats.base!!.antennaHeight!!, 1e-6)
    }

    private fun rtcm1006() = rtcm1005(17, 100.0, 200.0, 300.0, antennaHeight = 2.0)

    @Test
    fun `junk and corrupted frames are skipped without losing sync`() {
        val good1 = rtcmFiller(1074)
        val bad = rtcmFiller(1084).also { it[10] = (it[10].toInt() xor 0x55).toByte() }
        val good2 = rtcmFiller(1094)
        val junk = byteArrayOf(0x24, 0x47, 0xD3.toByte(), 0xFF.toByte(), 0x00, 0x13)
        val m = Rtcm3Monitor()
        m.feed(junk + good1 + bad + junk + good2)
        assertEquals(2L, m.stats.frames)
        assertEquals(1L, m.stats.messageCounts[1074])
        assertEquals(1L, m.stats.messageCounts[1094])
        assertNull(m.stats.messageCounts[1084])
        assertEquals(true, m.stats.badCrc >= 1)
    }

    @Test
    fun `byte-at-a-time stream counts every frame`() {
        val stream = (1..20).map { rtcmFiller(1074 + (it % 4)) }.reduce(ByteArray::plus)
        val m = Rtcm3Monitor()
        for (b in stream) m.feed(byteArrayOf(b))
        assertEquals(20L, m.stats.frames)
        assertEquals(0L, m.stats.badCrc)
    }

    @Test
    fun `ECEF from geodetic hits the GRS80 axes`() {
        val eq = Ecef.fromGeodetic(0.0, 0.0, 0.0)
        assertEquals(6378137.0, eq.x, 1e-6)
        val pole = Ecef.fromGeodetic(90.0, 0.0, 0.0)
        assertEquals(6356752.314140, pole.z, 1e-5) // GRS80 semi-minor axis
    }

    @Test
    fun `message labels`() {
        assertEquals("GPS MSM7", Rtcm3Monitor.describe(1077))
        assertEquals("BeiDou MSM4", Rtcm3Monitor.describe(1124))
        assertEquals("Base position", Rtcm3Monitor.describe(1006))
    }
}
