// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.io

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.opensurvey.core.codes.FeatureCode
import org.opensurvey.core.codes.FeatureLibrary
import org.opensurvey.core.codes.FeatureType
import org.opensurvey.core.survey.HeightType
import org.opensurvey.core.survey.JobPoint
import org.opensurvey.core.survey.LengthUnit
import org.opensurvey.core.survey.PointSource
import java.time.Instant
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

class LineworkCurvesTest {
    private val lib = FeatureLibrary(
        "Roads",
        listOf(FeatureCode("EOP", "Edge of pavement", FeatureType.LINE), FeatureCode("FL", "Flowline", FeatureType.LINE)),
    )

    private var t = 0L
    private fun p(name: String, n: Double, e: Double, code: String) = JobPoint(
        name = name, code = code, attributes = emptyMap(), source = PointSource.GNSS,
        northing = n, easting = e, elevation = 100.0, heightType = HeightType.ORTHOMETRIC,
        latitude = n / 1e5, longitude = e / 1e5, ellipsoidHeight = 100.0,
        horizontalSigma = 0.01, verticalSigma = 0.02, observationCount = 1, storedAt = Instant.ofEpochSecond(t++),
    )

    private fun data(vararg pts: JobPoint) = ExportData.build("Curves", pts.toList(), lib, LengthUnit.METER, null, null)

    /** A 90° right curve of radius 50: POC at the origin heading north, centre (0, 50), PT at (50, 50). */
    private fun onCurve(deg: Double) = Pair(50 * sin(Math.toRadians(deg)), 50 - 50 * cos(Math.toRadians(deg)))

    @Test fun `PI between POC and PT gives the tangent curve, and is not drawn`() {
        val d = data(
            p("1", -50.0, 0.0, "EOP1 ST"), p("2", 0.0, 0.0, "EOP1 POC"), p("3", 50.0, 0.0, "EOP1 PI"),
            p("4", 50.0, 50.0, "EOP1 PT"), p("5", 50.0, 100.0, "EOP1 END"),
        )
        val line = d.linework.single()
        assertEquals(listOf("1", "2", "4", "5"), LineGeometry.drawn(line).map { it.point.name })
        val run = LineGeometry.arcs(line).single()
        assertEquals(CurveDefinition.PI, run.definedBy)
        assertEquals(1, run.startIndex); assertEquals(2, run.endIndex)
        assertEquals(50.0, run.arc.radius, 1e-9)
        assertEquals(0.0, run.arc.center.n, 1e-9); assertEquals(50.0, run.arc.center.e, 1e-9)
        assertTrue(run.arc.clockwise)
        val path = LineGeometry.path(line)
        assertEquals(-Math.tan(Math.toRadians(90.0 / 4)), path[1].bulge, 1e-12)
        assertTrue(LineGeometry.checks(line, 0.01).isEmpty())
        // The PI never shows up in the drawn geometry.
        val xml = LandXmlExport.write(d)
        val geom = xml.substringAfter("<PlanFeatures")
        assertFalse(geom.contains("pntRef=\"3\""))
        assertTrue(geom.contains("<Curve rot=\"cw\"><Start pntRef=\"2\"/>"))
        for (c in LineGeometry.densify(path, closed = false).filter { it.n > 1e-9 && it.e > 1e-9 && it.e < 50 - 1e-9 }) {
            assertEquals(50.0, hypot(c.n, c.e - 50.0), 1e-9)
        }
    }

    @Test fun `a PT off the tangent from the PI is flagged`() {
        val d = data(p("2", 0.0, 0.0, "EOP POC"), p("3", 50.0, 0.0, "EOP PI"), p("4", 50.0, 50.3, "EOP PT"))
        val issues = LineGeometry.checks(d.linework.single(), 0.05)
        assertEquals(1, issues.size, issues.toString())
        assertEquals("4", issues.single().point)
        assertEquals(0.3, issues.single().misclosure!!, 1e-6)
    }

    @Test fun `MP defines the curve and other curve shots are checked against it`() {
        val (mn, me) = onCurve(45.0)
        val (gn, ge) = onCurve(70.0)
        val (bn, be) = onCurve(20.0)
        val good = data(p("1", 0.0, 0.0, "FL POC"), p("2", mn, me, "FL MP"), p("3", gn, ge, "FL"), p("4", 50.0, 50.0, "FL PT"))
        val run = LineGeometry.arcs(good.linework.single()).single()
        assertEquals(CurveDefinition.MIDPOINT, run.definedBy)
        assertEquals(50.0, run.arc.radius, 1e-9)
        assertTrue(LineGeometry.checks(good.linework.single(), 0.01).isEmpty())
        // A shot 0.1 outside the circle.
        val off = data(p("1", 0.0, 0.0, "FL POC"), p("2", bn, be, "FL"), p("3", mn, me, "FL MP"), p("4", 50.0, 50.0, "FL PT"))
        val shifted = off.linework.single().let { l ->
            l.copy(vertices = l.vertices.map { v ->
                if (v.point.name != "2") v else {
                    // Push point 2 radially outwards by 0.1 from the centre (0, 50).
                    val dn = v.point.n - 0.0; val de = v.point.e - 50.0; val r = hypot(dn, de)
                    v.copy(point = v.point.copy(n = v.point.n + 0.1 * dn / r, e = v.point.e + 0.1 * de / r))
                }
            })
        }
        val issues = LineGeometry.checks(shifted, 0.02)
        assertEquals(listOf("2"), issues.map { it.point })
        assertEquals(0.1, issues.single().misclosure!!, 1e-9)
    }

    @Test fun `points on line are checked for straightness`() {
        val d = data(
            p("1", 0.0, 0.0, "FL ST"), p("2", 50.0, 0.004, "FL POL"), p("3", 100.0, 0.0, "FL"),
            p("4", 150.0, 0.05, "FL POL"), p("5", 200.0, 0.0, "FL"),
        )
        val issues = LineGeometry.checks(d.linework.single(), 0.01)
        assertEquals(listOf("4"), issues.map { it.point })
        assertEquals(0.05, issues.single().misclosure!!, 1e-9) // right of travel
        // A PI outside a curve is an ordinary drawn angle point.
        val corner = data(p("1", 0.0, 0.0, "FL"), p("2", 10.0, 0.0, "FL PI"), p("3", 10.0, 10.0, "FL")).linework.single()
        assertEquals(3, LineGeometry.drawn(corner).size)
        assertTrue(LineGeometry.arcs(corner).isEmpty())
    }

    @Test fun `compound curves, curves with no defining shot, and unfinished curves`() {
        val (an, ae) = onCurve(20.0)
        val (bn, be) = onCurve(45.0)
        val (cn, ce) = onCurve(70.0)
        val compound = data(
            p("1", 0.0, 0.0, "EOP POC"), p("2", an, ae, "EOP"), p("3", bn, be, "EOP POC"), p("4", cn, ce, "EOP"), p("5", 50.0, 50.0, "EOP PT"),
        ).linework.single()
        val runs = LineGeometry.arcs(compound)
        assertEquals(listOf(0 to 2, 2 to 4), runs.map { it.startIndex to it.endIndex })
        assertTrue(runs.all { kotlin.math.abs(it.arc.radius - 50.0) < 1e-9 })

        val bare = data(p("1", 0.0, 0.0, "EOP POC"), p("2", 50.0, 50.0, "EOP PT")).linework.single()
        assertTrue(LineGeometry.arcs(bare).isEmpty())
        assertEquals(1, LineGeometry.checks(bare, 0.01).size)

        val open = data(p("1", 0.0, 0.0, "EOP POC"), p("2", an, ae, "EOP"), p("3", bn, be, "EOP")).linework.single()
        assertEquals(1, LineGeometry.arcs(open).size)
        assertTrue(LineGeometry.checks(open, 0.01).single().message.contains("no PT"))
    }
}
