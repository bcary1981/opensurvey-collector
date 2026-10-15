// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.design

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.opensurvey.core.cogo.Coord
import kotlin.math.cos
import kotlin.math.sin

class AlignmentTest {
    /** Tangent north 100, a 90° right curve of radius 100, tangent east 100. */
    private val h = Alignment.fromPis(listOf(Coord(0.0, 0.0), Coord(200.0, 0.0), Coord(200.0, 200.0)), listOf(100.0), startStation = 1000.0)

    @Test fun `line arc line stationing and points`() {
        assertEquals(3, h.elements.size)
        assertEquals(100.0 + Math.PI * 50 + 100.0, h.length, 1e-9)
        val pc = h.pointAt(1100.0)
        assertEquals(100.0, pc.n, 1e-9); assertEquals(0.0, pc.e, 1e-9)
        // Mid-curve: 45° round a centre at (100, 100).
        val mid = h.pointAt(1100.0 + Math.PI * 25)
        assertEquals(100 + 100 * sin(Math.toRadians(45.0)), mid.n, 1e-9)
        assertEquals(100 - 100 * cos(Math.toRadians(45.0)), mid.e, 1e-9)
        assertEquals(45.0, h.azimuthAt(1100.0 + Math.PI * 25), 1e-9)
        // 2 to the right of the end tangent's start = 2 south of it.
        val right = h.pointAt(1100.0 + Math.PI * 50 + 10, 2.0)
        assertEquals(198.0, right.n, 1e-9); assertEquals(110.0, right.e, 1e-9)
    }

    @Test fun `station and offset of a point, on every element and off the ends`() {
        val a = h.locate(Coord(50.0, -3.0))
        assertEquals(1050.0, a.station, 1e-9); assertEquals(-3.0, a.offset, 1e-9); assertTrue(a.onAlignment)
        // Inside the curve (towards the centre) is right of travel for a right curve.
        val p = h.pointAt(1100.0 + Math.PI * 25, 5.0)
        val b = h.locate(p)
        assertEquals(1100.0 + Math.PI * 25, b.station, 1e-6); assertEquals(5.0, b.offset, 1e-6)
        val c = h.locate(Coord(-10.0, 1.0))
        assertEquals(990.0, c.station, 1e-9); assertEquals(1.0, c.offset, 1e-9); assertTrue(!c.onAlignment)
    }

    @Test fun `clothoid matches the series solution`() {
        val r = 300.0; val l = 120.0
        val sp = HElement.Spiral(Coord(0.0, 0.0), 0.0, l, null, r, clockwise = true)
        val th = l / (2 * r)
        val x = l * (1 - th * th / 10 + th * th * th * th / 216 - Math.pow(th, 6.0) / 9360)
        val y = l * (th / 3 - th * th * th / 42 + Math.pow(th, 5.0) / 1320 - Math.pow(th, 7.0) / 75600)
        val end = sp.end
        assertEquals(x, end.n, 1e-6) // along the initial tangent (north)
        assertEquals(y, end.e, 1e-6) // turned right (east)
        assertEquals(Math.toDegrees(th), sp.azimuthAt(l), 1e-9)
        // A point 1.5 left of the spiral at s = 70 locates back to it.
        val q = sp.pointAt(70.0, -1.5)
        val (s, o) = sp.locate(q)
        assertEquals(70.0, s, 1e-6); assertEquals(-1.5, o, 1e-6)
    }

    @Test fun `vertical curves`() {
        // +2 % to −1 % with a 100 m curve at 500.
        val v = VerticalProfile(listOf(Pvi(0.0, 100.0), Pvi(500.0, 110.0, 100.0), Pvi(1000.0, 105.0)))
        assertEquals(108.0, v.elevationAt(400.0), 1e-9)
        assertEquals(109.0, v.elevationAt(450.0), 1e-9) // BVC
        assertEquals(109.5, v.elevationAt(550.0), 1e-9) // EVC
        // Middle of the curve: PVI elevation minus external e = (g2 − g1)·L/8.
        assertEquals(110.0 + (-0.01 - 0.02) * 100 / 8, v.elevationAt(500.0), 1e-9)
        assertEquals(0.005, v.gradeAt(500.0), 1e-12)
        assertEquals(106.0, v.elevationAt(900.0), 1e-9)
        assertEquals("12+34.56", Alignment.formatStation(1234.56, metric = false))
        assertEquals("1+234.500", Alignment.formatStation(1234.5, metric = true))
    }
}

class SurfaceTest {
    private fun plane(n: Double, e: Double) = 50.0 + 0.01 * n - 0.02 * e

    @Test fun `triangulated plane gives exact elevations, area and volumes`() {
        val pts = ArrayList<Coord>()
        for (i in 0..10) for (j in 0..10) {
            val n = i * 10.0 + (j % 2) * 0.37 // slightly irregular
            val e = j * 10.0
            pts += Coord(1_700_000 + n, 3_100_000 + e, plane(n, e))
        }
        val s = Surface.fromPoints("EG", pts)
        assertEquals(plane(42.0, 37.0), s.elevationAt(1_700_042.0, 3_100_037.0)!!, 1e-6)
        assertNull(s.elevationAt(1_600_000.0, 3_100_000.0))
        // Above z = 49: the plane spans 49.05..51.0 over the 100 × 100 area.
        val v = s.volumesAgainstElevation(40.0)
        assertEquals(0.0, v.fill, 1e-9)
        // Volume over 40 = area × mean height above 40 (plane: mean at the centroid).
        assertEquals(s.area * (plane(50.0, 50.0) + 0.0 - 40.0), v.cut, s.area * 0.01)
        val mixed = s.volumesAgainstElevation(50.0)
        assertTrue(mixed.cut > 0 && mixed.fill > 0)
        assertEquals(s.area, mixed.cutArea + mixed.fillArea, 1e-6)
    }

    @Test fun `surface against design surface`() {
        val pts = (0..4).flatMap { i -> (0..4).map { j -> Coord(i * 10.0, j * 10.0, 10.0) } }
        val eg = Surface.fromPoints("EG", pts)
        val design = Surface.fromPoints("FG", pts.map { it.copy(z = 9.5) })
        val v = eg.volumesAgainst(design, 1.0)
        assertEquals(40.0 * 40.0 * 0.5, v.cut, 1e-6)
        assertEquals(0.0, v.fill, 0.0)
    }
}

class LandXmlDesignTest {
    @Test fun `alignment with spiral and profile, and a surface with faces`() {
        val r = 300.0; val l = 120.0
        val sp = HElement.Spiral(Coord(100.0, 0.0), 0.0, l, null, r, clockwise = true)
        val e = sp.end
        val xml = """<?xml version="1.0"?>
            <LandXML xmlns="http://www.landxml.org/schema/LandXML-1.2" version="1.2">
              <CgPoints><CgPoint name="A">0 0</CgPoint></CgPoints>
              <Alignments><Alignment name="CL" staStart="0" length="220">
                <CoordGeom>
                  <Line><Start pntRef="A"/><End>100 0</End></Line>
                  <Spiral length="$l" radiusStart="INF" radiusEnd="$r" rot="cw" spiType="clothoid">
                    <Start>100 0</Start><PI>140 0</PI><End>${e.n} ${e.e}</End></Spiral>
                </CoordGeom>
                <Profile><ProfAlign name="FG"><PVI>0 100</PVI><ParaCurve length="40">100 102</ParaCurve><PVI>220 101</PVI></ProfAlign></Profile>
              </Alignment></Alignments>
              <Surfaces><Surface name="EG"><Definition surfType="TIN">
                <Pnts><P id="1">0 0 10</P><P id="2">0 10 11</P><P id="3">10 0 12</P><P id="4">10 10 13</P></Pnts>
                <Faces><F>1 2 3</F><F>2 4 3</F></Faces>
              </Definition></Surface></Surfaces>
            </LandXML>"""
        val d = LandXmlDesign.read(xml.byteInputStream())
        assertTrue(d.warnings.isEmpty(), d.warnings.toString())
        val a = d.alignments.single()
        assertEquals(220.0, a.horizontal.length, 1e-9)
        assertEquals(102.0 - 0.0, a.elevationAt(100.0)!! + (0.02 - (-1.0 / 120)) * 40 / 8, 1e-9)
        assertEquals(e.n, a.horizontal.pointAt(220.0).n, 1e-9)
        val s = d.surfaces.single()
        assertEquals(10.5, s.elevationAt(0.0, 5.0)!!, 1e-9)
        assertEquals(11.5, s.elevationAt(5.0, 5.0)!!, 1e-9)
    }
}
