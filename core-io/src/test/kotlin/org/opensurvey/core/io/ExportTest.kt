// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.io

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.opensurvey.core.codes.FeatureCode
import org.opensurvey.core.codes.FeatureLibrary
import org.opensurvey.core.codes.FeatureType
import org.opensurvey.core.codes.Json
import org.opensurvey.core.survey.HeightType
import org.opensurvey.core.survey.JobPoint
import org.opensurvey.core.survey.LengthUnit
import org.opensurvey.core.survey.PointSource
import java.time.Instant
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

class ExportTest {
    private val lib = FeatureLibrary(
        "Topo",
        listOf(
            FeatureCode("BC", "Back of curb", FeatureType.LINE, layer = "V-CURB", color = 0xFF0000),
            FeatureCode("BLDG", "Building", FeatureType.POLYGON),
            FeatureCode("TREE", "Tree", FeatureType.POINT, color = 0x00FF00),
        ),
    )

    private var t = 0L
    private fun p(name: String, n: Double, e: Double, z: Double?, code: String, attrs: Map<String, String> = emptyMap()) = JobPoint(
        name = name, code = code, attributes = attrs, source = PointSource.GNSS,
        northing = n, easting = e, elevation = z, heightType = z?.let { HeightType.ORTHOMETRIC },
        latitude = n / 1e5, longitude = e / 1e5, ellipsoidHeight = z,
        horizontalSigma = 0.01, verticalSigma = 0.02, observationCount = 1, storedAt = Instant.ofEpochSecond(t++),
    )

    /** A curb: straight in from the west, a 90° clockwise arc of radius 10 about (100, 100), straight out. */
    private fun curbData(): ExportData {
        val r = 10.0
        fun onArc(az: Double) = (100 + r * cos(Math.toRadians(az))) to (100 + r * sin(Math.toRadians(az)))
        val (n2, e2) = onArc(45.0)
        val pts = listOf(
            p("1", 110.0, 80.0, 50.0, "BC"),
            p("2", 110.0, 100.0, 50.1, "BC PC"),
            p("3", n2, e2, 50.2, "BC"),
            p("4", 100.0, 110.0, 50.3, "BC PT"),
            p("5", 80.0, 110.0, 50.4, "BC"),
            p("6", 0.0, 0.0, 49.0, "BLDG"),
            p("7", 0.0, 10.0, 49.0, "BLDG"),
            p("8", 10.0, 10.0, 49.0, "BLDG"),
            p("9", 5.0, 5.0, null, "TREE", mapOf("Species" to "Oak", "DBH_in" to "12")),
        )
        return ExportData.build("Curb & gutter <test>", pts, lib, LengthUnit.US_SURVEY_FOOT, 2232) { n, e -> n / 1e5 to e / 1e5 }
    }

    @Test fun `arcs become exact bulges and densify onto the circle`() {
        val d = curbData()
        val curb = d.linework.single { it.code == "BC" }
        val path = LineGeometry.path(curb)
        val b = -Math.tan(Math.toRadians(45.0 / 4))
        assertEquals(listOf(0.0, b, b, 0.0, 0.0), path.map { Math.round(it.bulge * 1e9) / 1e9 }.map { if (it == -0.0) 0.0 else it }.let { l -> l.map { if (Math.abs(it - b) < 1e-9) b else it } })
        val dense = LineGeometry.densify(path, closed = false, maxStepDeg = 5.0)
        val onArc = dense.filter { it.n < 110.0 - 1e-9 && it.e > 100.0 + 1e-9 && it.n > 100.0 + 1e-9 }
        assertTrue(onArc.size >= 15)
        for (c in onArc) assertEquals(10.0, hypot(c.n - 100.0, c.e - 100.0), 1e-9)
        assertEquals(80.0, dense.last().n, 0.0)
        // Elevations are carried along the arc.
        assertTrue(onArc.all { it.z!! in 50.1..50.3 })
    }

    @Test fun `DXF R12 has layers, points, text, 3D and arc polylines`() {
        val dxf = DxfExport.write(curbData())
        assertTrue(dxf.contains("AC1009"))
        assertTrue(dxf.endsWith("EOF\r\n"))
        val lines = dxf.split("\r\n")
        fun count(entity: String) = lines.zipWithNext().count { (c, v) -> c.trim() == "0" && v == entity }
        assertEquals(9, count("POINT"))
        assertEquals(9 + 8, count("TEXT")) // names, plus elevations where known
        assertEquals(2, count("POLYLINE"))
        assertEquals(5 + 3, count("VERTEX"))
        assertTrue(lines.contains("V-CURB"))
        assertTrue(lines.contains("BLDG"))
        assertTrue(lines.contains("PNT-NOCODE").not())
        assertEquals(2, lines.zipWithNext().count { (c, _) -> c.trim() == "42" })
        assertEquals(1, DxfExport.aci(0xFF0000))
        assertEquals(7, DxfExport.aci(0))
        assertEquals("EP_1_A", DxfExport.layerName("ep 1/a"))
    }

    @Test fun `LandXML points and curves`() {
        val x = LandXmlExport.write(curbData(), Instant.parse("2026-10-14T12:00:00Z"))
        assertTrue(x.contains("""linearUnit="USSurveyFoot""""))
        assertTrue(x.contains("""<CoordinateSystem epsgCode="2232"/>"""))
        assertTrue(x.contains("""<CgPoint name="9" code="TREE" desc="TREE DBH_in=12 Species=Oak">5.0000 5.0000</CgPoint>"""))
        assertEquals(2, Regex("<Curve rot=\"cw\">").findAll(x).count())
        assertTrue(x.contains("<Center>100.0000 100.0000</Center>"))
        assertEquals(2 + 3, Regex("<Line>").findAll(x).count()) // curb tangents + closed building
        assertTrue(x.contains("Curb &amp; gutter &lt;test&gt;"))
    }

    @Test fun `KML and GeoJSON carry points and linework`() {
        val d = curbData()
        val kml = KmlExport.write(d)
        assertEquals(9 + 2, Regex("<Placemark>").findAll(kml).count())
        assertTrue(kml.contains("<Polygon>"))
        val gj = Json.parse(GeoJsonExport.write(d)) as Map<*, *>
        val features = gj["features"] as List<*>
        assertEquals(11, features.size)
        val tree = features.map { it as Map<*, *> }.first { (it["properties"] as Map<*, *>)["name"] == "9" }
        assertEquals("Oak", (tree["properties"] as Map<*, *>)["attr_Species"])
        val bldg = features.map { it as Map<*, *> }.first { (it["geometry"] as Map<*, *>)["type"] == "Polygon" }
        val ring = ((bldg["geometry"] as Map<*, *>)["coordinates"] as List<*>)[0] as List<*>
        assertEquals(ring.first(), ring.last())
    }

    @Test fun `points without grid are reported, not invented`() {
        val pts = listOf(p("1", 1.0, 2.0, 3.0, ""), p("2", 1.0, 2.0, 3.0, "").copy(northing = null, easting = null))
        val d = ExportData.build("x", pts, null, LengthUnit.METER, null, null)
        assertEquals(listOf("2"), d.pointsWithoutGrid)
        assertEquals(1, DxfExport.write(d).split("\r\n").zipWithNext().count { (c, v) -> c.trim() == "0" && v == "POINT" })
    }
}
