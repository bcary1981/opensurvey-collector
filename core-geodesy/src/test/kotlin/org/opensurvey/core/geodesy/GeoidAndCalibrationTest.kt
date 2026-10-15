// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.geodesy

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

class GeoidAndCalibrationTest {

    /** 1-arc-minute grid over part of Colorado with a simple linear surface N = -17 + 0.1·dLat − 0.05·dLon. */
    private fun syntheticGrid(order: ByteOrder = ByteOrder.LITTLE_ENDIAN): ByteBuffer {
        val south = 39.0; val west = 360 - 106.0; val d = 1.0 / 60; val rows = 61; val cols = 121
        val values = FloatArray(rows * cols) { i ->
            val r = i / cols; val c = i % cols
            (-17.0 + 0.1 * r * d - 0.05 * c * d).toFloat()
        }
        val le = GeoidGrid.encode(south, west, d, d, rows, cols, values)
        if (order == ByteOrder.LITTLE_ENDIAN) return le
        // Re-encode big-endian, as older NGS files are.
        val be = ByteBuffer.allocate(le.capacity()).order(ByteOrder.BIG_ENDIAN)
        be.putDouble(le.getDouble(0)).putDouble(le.getDouble(8)).putDouble(le.getDouble(16)).putDouble(le.getDouble(24))
        be.putInt(le.getInt(32)).putInt(le.getInt(36)).putInt(le.getInt(40))
        for (i in 0 until rows * cols) be.putFloat(le.getFloat(44 + 4 * i))
        be.flip()
        return be
    }

    @Test
    fun `bilinear interpolation reproduces a linear surface`() {
        val g = GeoidGrid.parse(syntheticGrid(), "test")
        val lat = 39.4321; val lon = -105.6789
        val expected = -17.0 + 0.1 * (lat - 39.0) - 0.05 * (lon - (-106.0))
        assertEquals(expected, g.geoidHeight(lat, lon)!!, 1e-6)
        assertEquals(expected, g.geoidHeight(lat, lon + 360)!!, 1e-6)
        assertEquals(1600.0 - expected, g.orthometricHeight(lat, lon, 1600.0)!!, 1e-6)
    }

    @Test
    fun `big-endian files are read the same`() {
        val le = GeoidGrid.parse(syntheticGrid(ByteOrder.LITTLE_ENDIAN), "le")
        val be = GeoidGrid.parse(syntheticGrid(ByteOrder.BIG_ENDIAN), "be")
        assertEquals(le.geoidHeight(39.5, -105.5)!!, be.geoidHeight(39.5, -105.5)!!, 0.0)
    }

    @Test
    fun `outside the grid there is no answer`() {
        val g = GeoidGrid.parse(syntheticGrid(), "test")
        assertNull(g.geoidHeight(38.9, -105.5))
        assertNull(g.geoidHeight(39.5, -103.9))
        assertTrue(g.covers(40.0, -104.0)) // exactly on the north-east corner
    }

    @Test
    fun `missing values are never interpolated`() {
        val buf = syntheticGrid()
        buf.putFloat(44 + 4 * (10 * 121 + 10), -88.8888e3f) // NGS-style no-data in one node
        val g = GeoidGrid.parse(buf, "holes")
        assertNull(g.geoidHeight(39.0 + 10.5 / 60, -106.0 + 10.5 / 60))
    }

    @Test
    fun `memory-mapped file and garbage detection`() {
        val f = File.createTempFile("geoid", ".bin")
        try {
            val b = syntheticGrid()
            f.outputStream().channel.use { it.write(b) }
            assertEquals(61, GeoidGrid.open(f).rows)
            f.writeBytes(ByteArray(100) { 7 })
            assertThrows(IOException::class.java) { GeoidGrid.open(f) }
        } finally {
            f.delete()
        }
    }

    // --- Site calibration ------------------------------------------------------------------

    private val local = listOf(
        "CP1" to (5000.0 to 5000.0),
        "CP2" to (5800.0 to 5100.0),
        "CP3" to (5300.0 to 5900.0),
        "CP4" to (4600.0 to 5600.0),
    )

    /** Builds measured coordinates from local ones with a known transform, plus optional noise. */
    private fun pairs(noise: Map<String, Pair<Double, Double>> = emptyMap(), heights: Boolean = true): List<CalibrationPoint> {
        // Local → grid: inverse of a 1.000120 scale, 0.75° rotation and a State Plane-sized shift.
        val s = 1.000120; val rot = 0.75
        return local.mapIndexed { i, (name, en) ->
            val (e, n) = en
            val g = similarity(e - 5000, n - 5000, 1 / s, -rot, 0.0, 0.0)
            val (ne, nn) = noise[name] ?: (0.0 to 0.0)
            CalibrationPoint(
                name = name,
                measuredEasting = g.easting + 950_000.0 + ne,
                measuredNorthing = g.northing + 520_000.0 + nn,
                measuredHeight = if (heights) 1600.0 + i * 3 else null,
                localEasting = e,
                localNorthing = n,
                // Local heights = measured + 0.25 m, tilted 10 ppm toward north.
                localHeight = if (heights) 1600.0 + i * 3 + 0.25 + 1e-5 * (n - 5000) else null,
            )
        }
    }

    @Test
    fun `exact data gives back the scale, rotation and zero residuals`() {
        val cal = SiteCalibration.solve(pairs())
        assertEquals(1.000120, cal.scale, 1e-9)
        assertEquals(0.75, cal.rotationDeg, 1e-9)
        assertEquals(120.0, cal.scalePpm, 1e-3)
        assertTrue(cal.maxHorizontalResidual!! < 1e-6)
        assertTrue(cal.maxVerticalResidual!! < 1e-6)
        val p = pairs()[2]
        val t = cal.toLocal(p.measuredEasting, p.measuredNorthing)
        assertEquals(5300.0, t.easting, 1e-6)
        assertEquals(5900.0, t.northing, 1e-6)
        val back = cal.toGrid(5300.0, 5900.0)
        assertEquals(p.measuredEasting, back.easting, 1e-6)
        assertEquals(p.measuredNorthing, back.northing, 1e-6)
    }

    @Test
    fun `a bad point shows up in its residual`() {
        val cal = SiteCalibration.solve(pairs(noise = mapOf("CP3" to (0.05 to 0.0))))
        val worst = cal.residuals.maxBy { it.horizontal!! }
        assertEquals("CP3", worst.name)
        assertTrue(worst.horizontal!! > 0.02)
    }

    @Test
    fun `excluding a point removes it from the solution but still reports it`() {
        val pts = pairs(noise = mapOf("CP3" to (0.05 to 0.0))).map { if (it.name == "CP3") it.copy(useHorizontal = false) else it }
        val cal = SiteCalibration.solve(pts)
        assertEquals(3, cal.horizontalPointCount)
        assertTrue(cal.residuals.filter { it.name != "CP3" }.all { it.horizontal!! < 1e-6 })
        assertNull(cal.residuals.first { it.name == "CP3" }.horizontal)
    }

    @Test
    fun `one point gives a shift only, two points give no tilt`() {
        val one = SiteCalibration.solve(pairs().take(1))
        assertEquals(1.0, one.scale, 0.0)
        assertEquals(0.0, one.rotationDeg, 0.0)
        assertEquals(0.25, one.verticalShift, 1e-9)

        val two = SiteCalibration.solve(pairs().take(2))
        assertEquals(1.000120, two.scale, 1e-9)
        assertEquals(0.0, two.slopeNorth, 0.0)
    }

    @Test
    fun `inclined plane recovers the vertical tilt`() {
        // The tilt is 10 ppm along local north; the grid is rotated 0.75°, so on the grid it
        // splits into north and east components of the scaled, rotated gradient.
        val cal = SiteCalibration.solve(pairs())
        val r = Math.toRadians(0.75)
        assertEquals(1e-5 * 1.000120 * Math.cos(r), cal.slopeNorth, 1e-12)
        assertEquals(1e-5 * 1.000120 * Math.sin(r), cal.slopeEast, 1e-12)
    }

    @Test
    fun `invalid input is refused`() {
        assertThrows(IllegalArgumentException::class.java) { SiteCalibration.solve(emptyList()) }
        val same = pairs().take(2).map { it.copy(measuredEasting = 1.0, measuredNorthing = 1.0) }
        assertThrows(IllegalArgumentException::class.java) { SiteCalibration.solve(same) }
        val dup = pairs().take(2).map { it.copy(name = "X") }
        assertThrows(IllegalArgumentException::class.java) { SiteCalibration.solve(dup) }
    }
}
