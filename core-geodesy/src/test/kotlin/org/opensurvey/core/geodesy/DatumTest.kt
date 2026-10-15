// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.geodesy

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class DatumTest {
    /** PROJ 9.8 helmert pipeline with the EPSG:8265 parameters (position vector, epoch 2010). */
    private val reference = listOf(
        doubleArrayOf(39.7392, -104.9903, 1609.344, 2026.5, 39.73919535063144, -104.99028433087373, 1610.2034143405035),
        doubleArrayOf(35.0, -80.0, 100.0, 2020.0, 34.999992373567366, -79.99999316506725, 101.37050380557775),
        doubleArrayOf(47.6, -122.3, 10.0, 2010.0, 47.59999591155993, -122.29998238763359, 10.330736935138702),
        doubleArrayOf(25.8, -80.2, 0.0, 2024.25, 25.799994418338006, -80.1999939962685, 1.6104156132787466),
    )

    @Test fun `ITRF2014 to NAD83(2011) matches PROJ to a tenth of a millimetre`() {
        val h = Helmert.ITRF2014_TO_NAD83_2011
        val mLat = 111_000.0
        for (r in reference) {
            val out = h.forwardGeodetic(r[0], r[1], r[2], r[3])
            assertEquals(r[4], out.latitude, 1e-4 / mLat)
            assertEquals(r[5], out.longitude, 1e-4 / (mLat * Math.cos(Math.toRadians(r[0]))))
            assertEquals(r[6], out.height, 1e-4)
            val back = h.inverseGeodetic(out.latitude, out.longitude, out.height, r[3])
            assertEquals(r[0], back.latitude, 1e-11)
            assertEquals(r[1], back.longitude, 1e-11)
            assertEquals(r[2], back.height, 1e-6)
        }
    }

    @Test fun `geocentric round trip`() {
        for ((lat, lon, h) in listOf(Triple(0.0, 0.0, 0.0), Triple(89.9, 45.0, 3000.0), Triple(-45.0, -170.0, -50.0))) {
            val g = Geocentric.toGeodetic(Geocentric.toEcef(lat, lon, h))
            assertEquals(lat, g.latitude, 1e-11)
            assertEquals(lon, g.longitude, 1e-11)
            assertEquals(h, g.height, 1e-6)
        }
    }

    @Test fun `custom TM and LCC match PROJ`() {
        val tm = ProjectionCatalog.find("TM:39.0,-105.5,1.000045,50000,10000")!!.create().forward(39.7392, -104.9903)
        assertEquals(93692.45486351152, tm.easting, 1e-6)
        assertEquals(92195.8035999699, tm.northing, 1e-6)
        val lcc = ProjectionCatalog.find("LCC:38.0,-105.0,38.5,40.0,200000,50000")!!.create().forward(39.7392, -104.9903)
        assertEquals(200831.4221697115, lcc.easting, 1e-6)
        assertEquals(243069.00433733838, lcc.northing, 1e-6)
        assertNull(ProjectionCatalog.find("TM:39,-105,7,0,0")) // k0 out of range
        assertNull(ProjectionCatalog.find("LCC:1,2,3"))
    }
}
