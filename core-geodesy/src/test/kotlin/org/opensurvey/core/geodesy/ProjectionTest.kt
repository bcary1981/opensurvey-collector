// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.geodesy

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs
import kotlin.math.max

/**
 * Checks every built-in projection against reference values computed by PROJ 9
 * (src/test/resources/proj_reference.csv, made by tools/gen_spcs83.py).
 */
class ProjectionTest {

    private data class Ref(val id: String, val lat: Double, val lon: Double, val e: Double, val n: Double, val k: Double, val gamma: Double)

    private val refs: List<Ref> by lazy {
        val text = javaClass.getResourceAsStream("/proj_reference.csv")!!.bufferedReader().readText()
        text.lineSequence().drop(1).filter { it.isNotBlank() }.map { line ->
            val f = line.split(',')
            Ref(f[0], f[1].toDouble(), f[2].toDouble(), f[3].toDouble(), f[4].toDouble(), f[5].toDouble(), f[6].toDouble())
        }.toList()
    }

    /** Longitude difference wrapped to ±180° (zone 60 reference points go past 180°). */
    private fun lonDiff(a: Double, b: Double): Double = Math.IEEEremainder(a - b, 360.0)

    private fun projection(id: String): Projection = ProjectionCatalog.find(id)!!.create()

    @Test
    fun `reference data covers every State Plane zone and both UTM hemispheres`() {
        assertEquals(122, Spcs83.zones.size)
        val ids = refs.map { it.id }.toSet()
        Spcs83.zones.forEach { assertTrue(it.id in ids, "no reference points for ${it.id}") }
        assertEquals(120, ids.count { it.startsWith("UTM_") })
    }

    @Test
    fun `forward projection matches PROJ to a tenth of a millimetre`() {
        var worst = 0.0
        var worstId = ""
        for (r in refs) {
            val g = projection(r.id).forward(r.lat, r.lon)
            val d = max(abs(g.easting - r.e), abs(g.northing - r.n))
            if (d > worst) { worst = d; worstId = r.id }
        }
        assertTrue(worst < 1e-4, "worst forward difference ${"%.6f".format(worst)} m in $worstId")
    }

    @Test
    fun `inverse projection matches PROJ to a few micro-arcseconds`() {
        var worstM = 0.0
        var worstId = ""
        for (r in refs) {
            val g = projection(r.id).inverse(r.e, r.n)
            // Express the angular error as metres on the ground.
            val dLat = abs(g.latitude - r.lat) * 111_320.0
            val dLon = abs(lonDiff(g.longitude, r.lon)) * 111_320.0 * Math.cos(Math.toRadians(r.lat))
            val d = max(dLat, dLon)
            if (d > worstM) { worstM = d; worstId = r.id }
        }
        assertTrue(worstM < 1e-4, "worst inverse difference ${"%.6f".format(worstM)} m in $worstId")
    }

    @Test
    fun `round trip returns the starting point`() {
        for (r in refs) {
            val p = projection(r.id)
            val g = p.forward(r.lat, r.lon)
            val back = p.inverse(g.easting, g.northing)
            assertEquals(r.lat, back.latitude, 1e-10, r.id)
            assertEquals(0.0, lonDiff(back.longitude, r.lon), 1e-10, r.id)
        }
    }

    @Test
    fun `scale factor matches PROJ to 0_02 ppm`() {
        var worst = 0.0
        var worstId = ""
        for (r in refs) {
            val k = projection(r.id).factors(r.lat, r.lon).scale
            val d = abs(k - r.k)
            if (d > worst) { worst = d; worstId = r.id }
        }
        assertTrue(worst < 2e-8, "worst scale difference ${worst * 1e6} ppm in $worstId")
    }

    @Test
    fun `convergence matches PROJ to 0_01 arc-second`() {
        var worst = 0.0
        var worstId = ""
        for (r in refs) {
            val g = projection(r.id).factors(r.lat, r.lon).convergenceDeg
            val d = abs(g - r.gamma)
            if (d > worst) { worst = d; worstId = r.id }
        }
        assertTrue(worst * 3600 < 0.01, "worst convergence difference ${worst * 3600} arc-seconds in $worstId")
    }

    @Test
    fun `utm zones and lookups`() {
        assertEquals(13, Utm.zoneFor(-104.99))
        assertEquals(1, Utm.zoneFor(-180.0))
        assertEquals(60, Utm.zoneFor(179.9))
        assertEquals(26913, ProjectionCatalog.find("UTM_GRS80_13N")!!.epsg)
        assertEquals(32613, ProjectionCatalog.find("UTM_WGS84_13N")!!.epsg)
        assertEquals(null, ProjectionCatalog.find("UTM_WGS84_61N"))
    }

    @Test
    fun `zone suggestion finds Colorado Central for Denver`() {
        val ids = ProjectionCatalog.spcsZonesAt(39.7392, -104.9903).map { it.id }
        assertTrue("SPCS83_COLORADO_CENTRAL" in ids, ids.toString())
        assertNotNull(ProjectionCatalog.find("SPCS83_COLORADO_CENTRAL"))
    }

    @Test
    fun `elevation and combined factors`() {
        // Denver, ~1,600 m: elevation factor about 0.99975 (250 ppm short).
        val ef = ScaleFactors.elevationFactor(39.74, 1600.0)
        assertEquals(1 - 1600.0 / 6_370_000.0, ef, 2e-6)
        val p = projection("SPCS83_COLORADO_CENTRAL")
        val cf = ScaleFactors.combinedFactor(p, 39.74, -104.99, 1600.0)
        assertEquals(p.factors(39.74, -104.99).scale * ef, cf, 1e-15)
    }
}
