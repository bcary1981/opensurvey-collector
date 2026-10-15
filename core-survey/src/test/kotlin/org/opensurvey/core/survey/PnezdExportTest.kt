// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.survey

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.opensurvey.core.geodesy.GeoidGrid
import java.time.Instant

class PnezdExportTest {

    private fun point(name: String, code: String = "EP", attrs: Map<String, String> = emptyMap(), sec: Long = 0, lat: Double = 39.7392, lon: Double = -104.9903, h: Double = 1600.0) =
        SurveyPoint(
            name = name, code = code, attributes = attrs, latitude = lat, longitude = lon, ellipsoidHeight = h,
            horizontalSigma = 0.01, verticalSigma = 0.015, observationCount = 1,
            lastObservedAt = Instant.parse("2026-10-13T17:28:00Z").plusSeconds(sec), source = PointSource.GNSS,
        )

    /** Geoid surface of a constant −17.000 m around Denver. */
    private fun flatGeoid(): GeoidGrid {
        val rows = 11; val cols = 11
        return GeoidGrid.parse(GeoidGrid.encode(39.5, 360 - 105.25, 0.05, 0.05, rows, cols, FloatArray(rows * cols) { -17.0f }), "flat")
    }

    @Test
    fun `PNEZD in US survey feet matches PROJ, with geoid elevations`() {
        // PROJ: NAD83 / Colorado Central (ftUS), EPSG:2232, for 39.7392 N, 104.9903 W.
        val conv = GridConverter(CoordinateSystem("SPCS83_COLORADO_CENTRAL", LengthUnit.US_SURVEY_FOOT), flatGeoid())
        val out = CsvExport.pnezd(listOf(point("100")), conv)
        val f = out.text.trim().split(',')
        assertEquals("100", f[0])
        assertEquals(1694535.4597, f[1].toDouble(), 0.00015)
        assertEquals(3143339.8066, f[2].toDouble(), 0.00015)
        assertEquals(LengthUnit.US_SURVEY_FOOT.fromMeters(1617.0), f[3].toDouble(), 0.00006)
        assertEquals("EP", f[4])
        assertTrue(out.ellipsoidHeightPoints.isEmpty())
    }

    @Test
    fun `every foot-unit State Plane zone matches its EPSG definition`() {
        // feet_reference.csv: PROJ values for the "(ftUS)" and "(ft)" versions of each zone
        // (tools/gen_feet_reference.py).
        val lines = javaClass.getResourceAsStream("/feet_reference.csv")!!.bufferedReader().readLines().drop(1)
        assertTrue(lines.size > 300)
        var worst = 0.0
        var worstId = ""
        for (line in lines) {
            val f = line.split(',')
            val conv = GridConverter(CoordinateSystem(f[0], LengthUnit.valueOf(f[1])), null)
            val g = conv.convert(f[2].toDouble(), f[3].toDouble(), 0.0)
            val d = maxOf(Math.abs(g.easting - f[4].toDouble()), Math.abs(g.northing - f[5].toDouble()))
            if (d > worst) { worst = d; worstId = f[0] }
        }
        assertTrue(worst < 1e-5, "worst difference ${"%.6f".format(worst)} ft in $worstId")
    }

    @Test
    fun `metres match PROJ too`() {
        val conv = GridConverter(CoordinateSystem("SPCS83_COLORADO_CENTRAL", LengthUnit.METER), null)
        val f = CsvExport.pnezd(listOf(point("100")), conv).text.trim().split(',')
        assertEquals(516495.4411, f[1].toDouble(), 0.00006)
        assertEquals(958091.8893, f[2].toDouble(), 0.00006)
    }

    @Test
    fun `without geoid coverage the ellipsoid height is used and the point is reported`() {
        val conv = GridConverter(CoordinateSystem("SPCS83_COLORADO_CENTRAL", LengthUnit.METER), flatGeoid())
        val out = CsvExport.pnezd(listOf(point("100"), point("101", lat = 40.5, sec = 1)), conv)
        assertEquals(listOf("101"), out.ellipsoidHeightPoints)
        val noGeoid = CsvExport.pnezd(listOf(point("100")), GridConverter(CoordinateSystem("UTM_GRS80_13N", LengthUnit.METER), null))
        assertEquals(listOf("100"), noGeoid.ellipsoidHeightPoints)
        assertEquals("1600.0000", noGeoid.text.trim().split(',')[3])
    }

    @Test
    fun `attribute column carries code and attributes, quoted when needed`() {
        val conv = GridConverter(CoordinateSystem("UTM_GRS80_13N", LengthUnit.METER), null)
        val p = point("V1", code = "VALVE", attrs = mapOf("Size" to "8in", "Material" to "Steel, coated"))
        val line = CsvExport.pnezd(listOf(p), conv).text.trim()
        assertTrue(line.endsWith(",\"VALVE Material=Steel, coated Size=8in\""), line)
    }

    @Test
    fun `no header by default, optional header, measured order, CRLF lines`() {
        val conv = GridConverter(CoordinateSystem("UTM_GRS80_13N", LengthUnit.METER), null)
        val pts = listOf(point("B", sec = 5), point("A", sec = 1))
        val plain = CsvExport.pnezd(pts, conv).text
        assertEquals(listOf("A", "B"), plain.trimEnd().split("\r\n").map { it.substringBefore(',') })
        val withHeader = CsvExport.pnezd(pts, conv, decimals = 3, header = true).text.split("\r\n")
        assertEquals("Point Number,Northing,Easting,Elevation,Attribute", withHeader[0])
        assertEquals(3, withHeader[1].split(',')[1].substringAfter('.').length)
    }

    @Test
    fun `coordinate system setting round-trips and rejects junk`() {
        val cs = CoordinateSystem("SPCS83_COLORADO_CENTRAL", LengthUnit.US_SURVEY_FOOT, "g2018u0")
        assertEquals(cs, CoordinateSystem.decode(cs.encode()))
        assertEquals(cs.copy(geoidId = null), CoordinateSystem.decode(cs.copy(geoidId = null).encode()))
        assertNull(CoordinateSystem.decode("v1|NOT_A_ZONE|METER|"))
        assertNull(CoordinateSystem.decode("garbage"))
        assertNull(CoordinateSystem.decode(null))
    }
}
