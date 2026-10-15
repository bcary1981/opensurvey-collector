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
            p("2", 110.0, 100.0, 50.1, "BC POC"),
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

class CsvImportTest {
    @Test fun `PNEZD with header, quotes, blank elevation and problems`() {
        val r = CsvImport.parse(
            "Point,Northing,Easting,Elevation,Description\n" +
                "100,1000.0,2000.0,5280.12,CTRL\n" +
                "101,1010.5,2010.25,,\"IP, 5/8 rebar\"\n" +
                "102,abc,2000,1,X\n" +
                "100,1,2,3,dup\n" +
                ",1,2,3,noname\n" +
                "103,1,2,z,bad\n",
        )
        assertEquals(listOf("100", "101"), r.points.map { it.name })
        assertEquals(5280.12, r.points[0].elevation!!, 0.0)
        assertEquals(null, r.points[1].elevation)
        assertEquals("IP, 5/8 rebar", r.points[1].code)
        assertEquals(4, r.problems.size)
    }

    @Test fun `other orders and delimiters`() {
        val tab = CsvImport.parse("1\t2000\t1000\t50\tEP edge\n", CsvImport.Order.PENZD)
        assertEquals(1000.0, tab.points.single().northing, 0.0)
        assertEquals("EP edge", tab.points.single().code)
        val spaces = CsvImport.parse("10 20 30 CP1\n", CsvImport.Order.NEZP)
        assertEquals(ImportedPoint("CP1", 10.0, 20.0, 30.0, "", 1), spaces.points.single())
        assertEquals(null, CsvImport.parse("A,1,2\n", CsvImport.Order.PNE).points.single().elevation)
    }
}

class ReportsAndLocatorsTest {
    private fun p(name: String, n: Double, attrs: Map<String, String> = emptyMap(), src: PointSource = PointSource.GNSS, t: Long = 0) = JobPoint(
        name, "", attrs, src, n, 100.0, 50.0, HeightType.ORTHOMETRIC, null, null, null, 0.01, 0.02, 1, Instant.ofEpochSecond(t),
    )
    private val h = ReportHeader("Job <1>", Instant.parse("2026-10-14T12:00:00Z"), "Test zone (US survey feet)", "sft", java.time.ZoneOffset.UTC)

    @Test fun `stakeout report flags misses over tolerance`() {
        val pts = listOf(
            p("D1", 1000.0, src = PointSource.IMPORTED),
            p("500", 1000.01, mapOf("stake_point" to "D1", "dN" to "0.010", "dE" to "-0.020", "cut_fill" to "0.150"), t = 1),
            p("501", 1000.2, mapOf("stake_point" to "D1", "dN" to "0.200", "dE" to "0.000"), t = 2),
            p("502", 5.0, t = 3),
        )
        val html = Reports.stakeout(h, pts, tolerance = 0.07)
        assertTrue(html.startsWith("<!doctype html>"))
        assertEquals(1, Regex("<td class=out>OUT</td>").findAll(html).count())
        assertEquals(1, Regex("<td class=ok>OK</td>").findAll(html).count())
        assertTrue(html.contains("Job &lt;1&gt;"))
        assertTrue(html.contains("<td class=n>1000.000</td>")) // design northing looked up
    }

    @Test fun `survey report lists points, checks and calibration`() {
        val pts = listOf(p("1", 10.0), p("2", 20.0, src = PointSource.KEYED, t = 1))
        val checks = listOf(CheckRow("2", Instant.parse("2026-10-14T13:00:00Z"), 0.01, -0.01, 0.2))
        val html = Reports.survey(h, pts, checks, checkTolerance = 0.05)
        assertTrue(html.contains("<td class=out>OUT</td>")) // 0.2 vertical is over 1.5 × 0.05
        assertTrue(html.contains("2026-10-14 13:00:00 Z"))
        assertEquals(2 + 1, Regex("<tr><td>").findAll(html).count())
    }

    @Test fun `locator output by label and by column`() {
        val r = LocatorFormat.Labelled.parse("DEPTH=1.23m CUR=45mA FREQ=33kHz SIG 87")!!
        assertEquals(1.23, r.depth!!, 0.0)
        assertEquals("m", r.depthUnit)
        assertEquals(45.0, r.current!!, 0.0)
        assertEquals(33000.0, r.frequency!!, 0.0) // kHz converted to Hz
        assertEquals(87.0, r.signal!!, 0.0)
        assertEquals(mapOf("Depth" to "1.230", "Depth_unit" to "m", "Current_mA" to "45", "Frequency_Hz" to "33000", "Signal" to "87"), r.attributes())
        assertEquals(null, LocatorFormat.Labelled.parse("hello"))
        val c = LocatorFormat.Columns(depth = 1, current = 2, frequency = 3).parse("\$LOC,4.5ft,120,8192*3A")!!
        assertEquals(4.5, c.depth!!, 0.0)
        assertEquals("ft", c.depthUnit)
        assertEquals(8192.0, c.frequency!!, 0.0)
    }
}
