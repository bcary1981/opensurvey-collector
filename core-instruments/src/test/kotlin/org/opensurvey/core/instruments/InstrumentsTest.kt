// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.instruments

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GeoComTest {
    /** A scripted instrument: replies by request prefix, and records what was sent. */
    private class Fake(val replies: Map<String, String>) : GeoComLink {
        val sent = mutableListOf<String>()
        override fun exchange(request: String, timeoutMillis: Long): String {
            sent += request
            return replies.entries.first { request.startsWith(it.key) }.value
        }
    }

    @Test fun `measure converts radians and metres`() {
        val f = Fake(mapOf("%R1Q,17017:" to "%R1P,0,0:0,1.5707963267948966,1.5707963267948966,123.4567,2"))
        val m = GeoCom(f).measure()
        assertEquals(90.0, m.hz, 1e-9)
        assertEquals(90.0, m.zenith, 1e-9)
        assertEquals(123.4567, m.slopeDistance!!, 0.0)
        assertEquals("%R1Q,17017:2", f.sent.single())
    }

    @Test fun `orientation clears the distance first, turning sends radians`() {
        val f = Fake(mapOf("%R1Q,2008:" to "%R1P,0,0:0", "%R1Q,2113:" to "%R1P,0,0:0", "%R1Q,9027:" to "%R1P,0,0:0"))
        val g = GeoCom(f)
        g.setOrientation(180.0)
        g.turnTo(90.0, 90.0)
        assertEquals(listOf("%R1Q,2008:3,1", "%R1Q,2113:3.1415926536", "%R1Q,9027:1.5707963268,1.5707963268,0,0,0"), f.sent)
    }

    @Test fun `errors and warnings`() {
        val noDist = GeoCom(Fake(mapOf("%R1Q,17017:" to "%R1P,0,0:1285,0,0,0,2")))
        val e = assertThrows(GeoComException::class.java) { noDist.measure() }
        assertEquals(1285, e.code)
        val warn = GeoCom(Fake(mapOf("%R1Q,2108:" to "%R1P,0,0:1284,0.1,1.6,25.0"))).simpleMeasurement()
        assertEquals(1284, warn.warningCode)
        assertEquals("TS16", GeoCom(Fake(mapOf("%R1Q,5004:" to "%R1P,0,0:0,\"TS16\""))).instrumentName())
        assertThrows(GeoComException::class.java) { GeoCom(Fake(mapOf("%R1Q,5004:" to "%R1P,3,0:0"))).instrumentName() }
    }
}

class LaserTest {
    private fun withChecksum(body: String) = "$" + body + "*" + "%02X".format(body.fold(0) { a, c -> a xor c.code })

    @Test fun `horizontal vector sentence in feet with checksum`() {
        val s = LaserParser.parse(withChecksum("PLTIT,HV,32.80,F,123.4,D,-2.5,D,32.83,F"))!!
        assertEquals(32.80 * 0.3048, s.horizontalDistance!!, 1e-12)
        assertEquals(123.4, s.azimuth!!, 0.0)
        assertEquals(-2.5, s.inclination!!, 0.0)
        assertEquals(32.83 * 0.3048 * Math.sin(Math.toRadians(-2.5)), s.verticalDistance!!, 1e-12)
        assertNull(LaserParser.parse("\$PLTIT,HV,32.80,F,123.4,D,-2.5,D,32.83,F*00")) // bad checksum
    }

    @Test fun `no compass, metres, no checksum`() {
        val s = LaserParser.parse("\$PLTIT,HV,10.00,M,,,5.0,D,10.04,M")!!
        assertNull(s.azimuth)
        assertEquals(10.0, s.horizontal!!, 0.0)
        assertNull(LaserParser.parse("\$GPGGA,1,2"))
        assertTrue(LaserParser.parse("\$PLTIT,HV,,,,,,,,") == null)
    }
}
