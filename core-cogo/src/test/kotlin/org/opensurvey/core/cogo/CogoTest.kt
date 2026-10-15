// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.cogo

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.PI
import kotlin.math.sqrt

private const val E = 1e-9
private fun assertCoord(n: Double, e: Double, c: Coord?, tol: Double = 1e-9) {
    requireNotNull(c) { "expected a point" }
    assertEquals(n, c.n, tol, "northing")
    assertEquals(e, c.e, tol, "easting")
}

class AnglesTest {
    @Test fun `parse the ways crews type angles`() {
        val v = 123 + 45 / 60.0 + 6 / 3600.0
        assertEquals(v, Angles.parse("123.4506")!!, E)
        assertEquals(v, Angles.parse("123°45'06\"")!!, E)
        assertEquals(v, Angles.parse("123 45 06")!!, E)
        assertEquals(v, Angles.parse("123-45-06")!!, E)
        assertEquals(123.7517, Angles.parse("123.7517d")!!, E)
        assertEquals(-v, Angles.parse("-123.4506")!!, E)
        assertEquals(10.0 + 30 / 60.0 + 15.25 / 3600, Angles.parse("10.301525")!!, E)
        assertNull(Angles.parse("123.6006")) // 60 minutes
        assertNull(Angles.parse("abc"))
    }

    @Test fun `format DMS without rolling 60 seconds`() {
        assertEquals("123°45'06.0\"", Angles.formatDms(123 + 45 / 60.0 + 6 / 3600.0))
        assertEquals("11°00'00.0\"", Angles.formatDms(10.99999999))
        assertEquals("0°00'00.50\"", Angles.formatDms(0.5 / 3600, 2))
    }

    @Test fun `quadrant bearings both ways`() {
        assertEquals("S 45°00'00.0\" E", Angles.formatBearing(135.0))
        assertEquals("N 30°00'00.0\" W", Angles.formatBearing(330.0))
        assertEquals(45 + 30 / 60.0 + 15 / 3600.0, Angles.parseBearing("N45-30-15E")!!, E)
        assertEquals(192.0, Angles.parseBearing("S 12°00'00\" W")!!, E)
        assertEquals(360.0 - 45.5, Angles.parseBearing("n45.3w")!!, E)
        assertNull(Angles.parseBearing("N95E"))
    }

    @Test fun `normalise and differences`() {
        assertEquals(350.0, Angles.normalize(-10.0), E)
        assertEquals(0.0, Angles.normalize(360.0), E)
        assertEquals(20.0, Angles.difference(350.0, 10.0), E)
        assertEquals(-20.0, Angles.difference(10.0, 350.0), E)
    }
}

class ComputePointTest {
    private val o = Coord(0.0, 0.0)

    @Test fun `inverse with elevations`() {
        val r = Cogo.inverse(Coord(0.0, 0.0, 10.0), Coord(100.0, 100.0, 20.0))
        assertEquals(45.0, r.azimuth, E)
        assertEquals(100 * sqrt(2.0), r.horizontalDistance, E)
        assertEquals(10.0, r.deltaZ!!, E)
        assertEquals(100 * 10 / (100 * sqrt(2.0)), r.gradePercent!!, E)
        assertEquals(sqrt(20000.0 + 100), r.slopeDistance!!, E)
    }

    @Test fun `bearing-distance and turned angle`() {
        assertCoord(1000 + 100 * sqrt(3.0) / 2, 1050.0, Cogo.bearingDistance(Coord(1000.0, 1000.0), 30.0, 100.0), 1e-9)
        // Standing at the origin, backsighting due south, turning 90° right points west.
        assertCoord(0.0, -50.0, Cogo.turnedAngle(Coord(-100.0, 0.0), o, 90.0, 50.0), 1e-9)
        assertEquals(15.0, Cogo.bearingDistance(Coord(0.0, 0.0, 12.0), 0.0, 10.0, dz = 3.0).z!!, E)
    }

    @Test fun `intersections`() {
        assertCoord(50.0, 50.0, Cogo.bearingBearing(o, 45.0, Coord(0.0, 100.0), 315.0))
        assertNull(Cogo.bearingBearing(o, 0.0, Coord(0.0, 10.0), 0.0)) // parallel
        assertNull(Cogo.bearingBearing(o, 225.0, Coord(0.0, 100.0), 135.0)) // rays diverge

        val bd = Cogo.bearingDistance(o, 90.0, Coord(0.0, 50.0), 30.0)
        assertEquals(2, bd.size); assertCoord(0.0, 20.0, bd[0]); assertCoord(0.0, 80.0, bd[1])
        assertTrue(Cogo.bearingDistance(o, 90.0, Coord(100.0, 50.0), 30.0).isEmpty())

        val dd = Cogo.distanceDistance(o, 5.0, Coord(0.0, 6.0), 5.0)
        assertCoord(4.0, 3.0, dd[0]); assertCoord(-4.0, 3.0, dd[1]) // left of the baseline first
        assertEquals(1, Cogo.distanceDistance(o, 3.0, Coord(0.0, 6.0), 3.0).size) // tangent circles
        assertTrue(Cogo.distanceDistance(o, 1.0, Coord(0.0, 6.0), 1.0).isEmpty())

        assertCoord(5.0, 5.0, Cogo.fourPoint(o, Coord(10.0, 10.0), Coord(0.0, 10.0), Coord(10.0, 0.0)))
        assertNull(Cogo.fourPoint(o, Coord(10.0, 0.0), Coord(0.0, 5.0), Coord(10.0, 5.0)))
    }

    @Test fun `baseline offsets and projections`() {
        val s = Coord(0.0, 0.0, 100.0); val e = Coord(100.0, 0.0, 110.0)
        val p = Cogo.fromBaseline(s, e, 30.0, 5.0, vertical = 1.5)
        assertCoord(30.0, 5.0, p); assertEquals(101.5, p.z!!, E)
        assertCoord(70.0, 5.0, Cogo.fromBaseline(s, e, 30.0, 5.0, from = Cogo.BaselineFrom.END))
        val pr = Cogo.projectToLine(Coord(30.0, 5.0), s, e)
        assertEquals(30.0, pr.along, E); assertEquals(5.0, pr.offset, E); assertEquals(103.0, pr.foot.z!!, E)
        assertEquals(-5.0, Cogo.projectToLine(Coord(30.0, -5.0), s, e).offset, E)
    }

    @Test fun `azimuth helpers`() {
        assertEquals(45.0, Cogo.bisectAzimuths(0.0, 90.0), E)
        assertEquals(0.0, Cogo.bisectAzimuths(350.0, 10.0), E)
        assertEquals(45.0, Cogo.bisectCorner(Coord(10.0, 0.0), o, Coord(0.0, 10.0)), E)
        assertEquals(10.0, Cogo.azimuthPlusAngle(350.0, 20.0), E)
    }

    @Test fun `subdivide lines and rotate-scale-translate`() {
        val pts = Cogo.subdivide(LineSegment(o, Coord(100.0, 0.0)), 4)
        assertEquals(listOf(25.0, 50.0, 75.0), pts.map { it.n })
        assertEquals(3, Cogo.subdivideByLength(LineSegment(o, Coord(100.0, 0.0)), 30.0).size)
        // 90° clockwise turns north into east.
        assertCoord(0.0, 2.0, Cogo.rotateScaleTranslate(listOf(Coord(1.0, 0.0)), o, 90.0, scale = 2.0).single(), 1e-12)
    }
}

class ArcAndPolylineTest {
    // Right-hand curve: starts north at the origin, radius 100, quarter circle, ends heading east.
    private val arc = ArcSegment.fromTangent(Coord(0.0, 0.0, 100.0), 0.0, 100.0, 50 * PI, clockwise = true)

    @Test fun `arc geometry`() {
        assertCoord(0.0, 100.0, arc.center, 1e-9)
        assertCoord(100.0, 100.0, arc.end, 1e-9)
        assertEquals(90.0, arc.delta, 1e-9)
        assertEquals(50 * PI, arc.length, 1e-9)
        assertCoord(100 * sqrt(0.5), 100 - 100 * sqrt(0.5), arc.pointAt(25 * PI), 1e-9)
        assertEquals(45.0, arc.azimuthAt(25 * PI), 1e-9)
    }

    @Test fun `arc through three points`() {
        val a = ArcSegment.throughThreePoints(Coord(0.0, 0.0), arc.pointAt(10.0), Coord(100.0, 100.0))!!
        assertTrue(a.clockwise)
        assertCoord(0.0, 100.0, a.center, 1e-9)
        assertNull(ArcSegment.throughThreePoints(Coord(0.0, 0.0), Coord(1.0, 1.0), Coord(2.0, 2.0)))
    }

    @Test fun `projection onto an arc gives station and signed offset`() {
        val outside = polar(arc.center, 315.0, 110.0)
        val pr = arc.project(outside)
        assertEquals(25 * PI, pr.along, 1e-9)
        assertEquals(-10.0, pr.offset, 1e-9) // outside a right-hand curve is to the left
        assertEquals(10.0, arc.project(polar(arc.center, 315.0, 90.0)).offset, 1e-9)
    }

    @Test fun `polyline stationing across a line and an arc`() {
        val line = LineSegment(Coord(0.0, 0.0), Coord(100.0, 0.0))
        val curve = ArcSegment.fromTangent(Coord(100.0, 0.0), 0.0, 100.0, 50 * PI, clockwise = true)
        val pl = Polyline(listOf(line, curve), startStation = 1000.0)
        val p = pl.pointAtStation(1150.0)
        val pr = pl.project(p)
        assertEquals(1150.0, pr.along, 1e-9)
        assertEquals(0.0, pr.offset, 1e-9)
        assertEquals(1050.0, pl.project(Coord(50.0, -3.0)).along, 1e-9)
        assertEquals(-3.0, pl.project(Coord(50.0, -3.0)).offset, 1e-9)
        val off = pl.pointAtStation(1050.0, offset = 2.0)
        assertCoord(50.0, 2.0, off, 1e-9)
    }
}

class AreasTest {
    private val square = listOf(Coord(0.0, 0.0), Coord(100.0, 0.0), Coord(100.0, 100.0), Coord(0.0, 100.0))

    @Test fun `polygon area and perimeter`() {
        val r = Areas.polygon(square)
        assertEquals(10_000.0, r.area, 1e-9); assertEquals(400.0, r.perimeter, 1e-9)
        assertTrue(r.clockwise) // north, east, south, west on a map
        assertEquals(10_000.0, Areas.polygon(square.reversed()).area, 1e-9)
    }

    @Test fun `arc edges add their circular segment`() {
        // Half disc: diameter west→east, then the arc back over the north side.
        val dia = LineSegment(Coord(0.0, -100.0), Coord(0.0, 100.0))
        val back = ArcSegment(Coord(0.0, 100.0), Coord(0.0, -100.0), Coord(0.0, 0.0), clockwise = false)
        val r = Areas.boundary(listOf(dia, back))
        assertEquals(PI * 100 * 100 / 2, r.area, 1e-6)
        assertEquals(200 + PI * 100, r.perimeter, 1e-9)
    }

    @Test fun `hinge and parallel subdivision`() {
        val h = Areas.subdivideFromHinge(square, 0, 2500.0)
        assertCoord(100.0, 50.0, h.newPoints.single(), 1e-9)
        assertEquals(2500.0, Areas.polygon(h.parcel).area, 1e-6)
        assertEquals(7500.0, Areas.polygon(h.remainder).area, 1e-6)

        val p = Areas.subdivideParallel(square, 0, 2500.0)
        assertEquals(2500.0, Areas.polygon(p.parcel).area, 1e-4)
        assertEquals(7500.0, Areas.polygon(p.remainder).area, 1e-4)
        assertTrue(p.newPoints.all { kotlin.math.abs(it.e - 25.0) < 1e-6 }, p.newPoints.toString())
    }
}

class SolutionsTest {
    @Test fun `curve elements match standard curve tables`() {
        val c = CurveElements(500.0, 40.0)
        assertEquals(349.0659, c.length, 1e-4)
        assertEquals(342.0201, c.chord, 1e-4)
        assertEquals(181.9851, c.tangent, 1e-4)
        assertEquals(32.0889, c.external, 1e-4)
        assertEquals(30.1537, c.middleOrdinate, 1e-4)
        assertEquals(11.4592, c.degreeOfCurveArc, 1e-4)
        assertEquals(11.4783, c.degreeOfCurveChord!!, 1e-4)
        assertEquals(40.0, CurveElements.fromRadiusChord(500.0, c.chord).delta, 1e-9)
        assertEquals(500.0, CurveElements.fromDeltaTangent(40.0, c.tangent).radius, 1e-9)
        assertEquals(500.0, CurveElements.fromDegreeOfCurveArc(c.degreeOfCurveArc, 40.0).radius, 1e-9)
    }

    @Test fun `deflection table`() {
        val t = CurveElements(500.0, 40.0).deflectionTable(1000.0, 100.0)
        assertEquals(listOf(1100.0, 1200.0, 1300.0), t.dropLast(1).map { it.first })
        assertEquals(Math.toDegrees(0.1), t[0].second, 1e-9)
        assertEquals(20.0, t.last().second, 1e-9) // half the central angle at the PT
        assertEquals(342.0201, t.last().third, 1e-4)
    }

    @Test fun `triangles`() {
        val t = Triangle.sss(3.0, 4.0, 5.0)!!
        assertEquals(90.0, t.angleC, 1e-9); assertEquals(6.0, t.area, 1e-9)
        assertEquals(5.0, Triangle.sas(4.0, 90.0, 3.0)!!.a, 1e-9)
        val asa = Triangle.asa(60.0, 10.0, 60.0)!!
        assertEquals(10.0, asa.b, 1e-9); assertEquals(60.0, asa.angleA, 1e-9)
        val amb = Triangle.ssa(6.0, 8.0, 30.0)
        assertEquals(2, amb.size)
        assertEquals(41.8103, amb[0].angleB, 1e-4); assertEquals(138.1897, amb[1].angleB, 1e-4)
        assertTrue(Triangle.ssa(3.0, 8.0, 30.0).isEmpty())
        assertNull(Triangle.sss(1.0, 2.0, 3.0))
    }
}

class AdjustmentsTest {
    @Test fun `weighted and unweighted averages`() {
        val inputs = listOf(
            AveragedInput("1", Coord(100.000, 200.000, 50.00), 0.01, 0.02),
            AveragedInput("2", Coord(100.020, 200.000, 50.04), 0.02, 0.04),
            AveragedInput("3", Coord(105.0, 205.0, 55.0), include = false),
        )
        val w = Averaging.average(inputs)
        assertEquals(100.004, w.position.n, 1e-9) // weights 4:1
        assertEquals(50.008, w.position.z!!, 1e-9)
        assertEquals(2, w.count)
        assertEquals(-0.004, w.residuals[0].second.n, 1e-9)
        val u = Averaging.average(inputs, weighted = false)
        assertEquals(100.010, u.position.n, 1e-9)
        assertEquals(0.01, u.standardErrorN!!, 1e-9) // two values 0.02 apart
        assertNull(Averaging.average(inputs.take(1)).standardErrorN)
    }

    // Square loop A(0,0) → B(100,0) → C(100,100) → D(0,100) → A, angles right of 270°.
    private val a = Coord(0.0, 0.0, 10.0)
    private fun loop(angleErrorAtB: Double = 0.0, extraOnBC: Double = 0.0) = TraverseInput(
        start = a,
        startBacksightAzimuth = 90.0, // to D
        angles = listOf(270.0, 270.0 + angleErrorAtB, 270.0, 270.0),
        distances = listOf(100.0, 100.0 + extraOnBC, 100.0, 100.0),
        heightDifferences = listOf(1.0, 0.0, -1.0, 0.0),
        end = a,
        closingAngle = 270.0, // at A, from D round to B
        closingAzimuth = 0.0,
    )

    @Test fun `a perfect loop closes`() {
        val r = Traverse.compute(loop())
        assertEquals(0.0, r.angularMisclosure!!, 1e-9)
        assertEquals(0.0, r.linearMisclosure!!, 1e-9)
        assertNull(r.precisionRatio)
        assertCoord(100.0, 0.0, r.adjusted[0], 1e-9)
        assertCoord(100.0, 100.0, r.adjusted[1], 1e-9)
    }

    @Test fun `angular misclosure is shared equally, then the loop closes exactly`() {
        val r = Traverse.compute(loop(angleErrorAtB = 20.0 / 3600))
        assertEquals(20.0 / 3600, r.angularMisclosure!!, 1e-12)
        assertEquals(-4.0 / 3600, r.angularCorrectionPerAngle!!, 1e-12) // 5 angles
        assertCoord(0.0, 0.0, r.adjusted.last(), 1e-9)
    }

    @Test fun `compass and transit distribute a distance error differently`() {
        val compass = Traverse.compute(loop(extraOnBC = 0.05), TraverseAdjustment.COMPASS)
        assertEquals(0.05, compass.misclosureE!!, 1e-9)
        assertEquals(0.0, compass.misclosureN!!, 1e-9)
        assertEquals(400.05 / 0.05, compass.precisionRatio!!, 1e-6)
        assertEquals(-0.05 * 100 / 400.05, compass.adjusted[0].e - compass.unadjusted[0].e, 1e-12)
        assertCoord(0.0, 0.0, compass.adjusted.last(), 1e-9)
        assertEquals(10.0, compass.adjusted.last().z!!, 1e-9)

        val transit = Traverse.compute(loop(extraOnBC = 0.05), TraverseAdjustment.TRANSIT)
        assertEquals(0.0, transit.adjusted[0].e - transit.unadjusted[0].e, 1e-12) // first leg has no ΔE
        assertEquals(-0.05 * 100.05 / 200.05, transit.adjusted[1].e - transit.unadjusted[1].e, 1e-12)
        assertCoord(0.0, 0.0, transit.adjusted.last(), 1e-9)
    }
}

class StakeoutTest {
    @Test fun `point deltas in grid and relative to the direction of travel`() {
        val d = Stakeout.toPoint(Coord(0.0, 0.0, 10.0), Coord(3.0, 4.0, 8.0), referenceAzimuth = 90.0)
        assertEquals(3.0, d.goNorth, E); assertEquals(4.0, d.goEast, E)
        assertEquals(5.0, d.horizontalDistance, E)
        assertEquals(Math.toDegrees(Math.atan2(4.0, 3.0)), d.azimuthToTarget, E)
        assertEquals(4.0, d.goForward!!, E)
        assertEquals(-3.0, d.goRight!!, E) // facing east, north is to the left
        assertEquals(2.0, d.cutFill!!, E) // ground is 2 high: cut
        assertTrue(d.isOnTarget(5.0))
    }

    @Test fun `stake to a line with design elevations`() {
        val line = Polyline(listOf(LineSegment(Coord(0.0, 0.0, 100.0), Coord(100.0, 0.0, 110.0))))
        val d = Stakeout.toItem(Coord(40.0, 3.0, 105.0), line)
        assertEquals(40.0, d.station, E); assertEquals(3.0, d.offset, E); assertEquals(-3.0, d.goRightToLine, E)
        assertEquals(104.0, d.designElevation!!, E); assertEquals(1.0, d.cutFill!!, E)
        assertEquals(-100.0 / 3, d.gradeToLinePercent!!, 1e-9)
        assertEquals(60.0, d.distanceToEnd, E)
        assertTrue(Stakeout.toItem(Coord(-5.0, 0.0), line).outsideItem)
    }

    @Test fun `station offset and skew targets`() {
        val line = Polyline(listOf(LineSegment(Coord(0.0, 0.0), Coord(100.0, 0.0))))
        assertCoord(50.0, -2.0, Stakeout.stationOffsetTarget(line, 50.0, -2.0))
        assertCoord(50.0, 10.0, Stakeout.skewOffsetTarget(line, 50.0, 90.0, 10.0), 1e-9)
        assertCoord(50 + 10 * sqrt(0.5), 10 * sqrt(0.5), Stakeout.skewOffsetTarget(line, 50.0, 45.0, 10.0), 1e-9)
    }

    @Test fun `travel direction ignores jitter`() {
        assertNull(Stakeout.travelAzimuth(listOf(Coord(0.0, 0.0), Coord(0.05, 0.0))))
        assertEquals(0.0, Stakeout.travelAzimuth(listOf(Coord(0.0, 0.0), Coord(0.1, 0.0), Coord(1.0, 0.0)))!!, E)
    }
}
