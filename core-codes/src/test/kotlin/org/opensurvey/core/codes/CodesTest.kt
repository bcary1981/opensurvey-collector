// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.codes

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private val pipeline = FeatureLibrary(
    name = "Pipeline as-built",
    codes = listOf(
        FeatureCode(
            "VALVE", "Pipeline valve", FeatureType.POINT,
            listOf(
                AttributeDef.Choice("Type", listOf("Gate", "Ball", "Plug"), required = true),
                AttributeDef.Number("Size_in", min = 0.5, max = 60.0, required = true),
                AttributeDef.Number("Depth_ft", min = 0.0, decimals = 2),
                AttributeDef.Date("Installed"),
                AttributeDef.Photo("Photo"),
                AttributeDef.Text("Notes", maxLength = 20, default = "none"),
            ),
        ),
        FeatureCode("EP", "Edge of pavement", FeatureType.LINE),
        FeatureCode("BC", "Back of curb", FeatureType.LINE),
        FeatureCode("BLDG", "Building", FeatureType.POLYGON),
        FeatureCode("TP", "Test point", FeatureType.POINT),
    ),
)

class FeatureLibraryTest {
    @Test fun `required, range, pick list and decimals are enforced`() {
        val p = pipeline.validate("VALVE", mapOf("Type" to "Butterfly", "Depth_ft" to "3.125"))
        assertEquals(setOf("Type", "Size_in", "Depth_ft"), p.keys)
        assertTrue(p.getValue("Type").contains("Gate, Ball, Plug"))
        assertTrue(pipeline.validate("valve", mapOf("Type" to "gate", "Size_in" to "8", "Installed" to "2026-10-14")).isEmpty())
        assertEquals("Size_in must be at most 60", pipeline.validate("VALVE", mapOf("Type" to "Ball", "Size_in" to "72"))["Size_in"])
        assertEquals("Installed must be a date like 2026-10-14", pipeline.validate("VALVE", mapOf("Type" to "Ball", "Size_in" to "8", "Installed" to "10/14/26"))["Installed"])
    }

    @Test fun `free codes are allowed and defaults carry forward`() {
        assertTrue(pipeline.validate("TREE OAK", emptyMap()).isEmpty())
        assertEquals(mapOf("Type" to "Ball", "Notes" to "none"), pipeline.defaults("VALVE", lastUsed = mapOf("Type" to "Ball")))
    }

    @Test fun `search by prefix then description`() {
        assertEquals(listOf("BC", "BLDG"), pipeline.search("B").map { it.code })
        assertEquals(listOf("EP"), pipeline.search("pavement").map { it.code })
    }

    @Test fun `codes may not clash with control words or repeat`() {
        assertThrows(IllegalArgumentException::class.java) { FeatureLibrary("x", listOf(FeatureCode("ST"))) }
        assertThrows(IllegalArgumentException::class.java) { FeatureLibrary("x", listOf(FeatureCode("A"), FeatureCode("a"))) }
    }
}

class LineworkTest {
    private var n = 0.0
    private fun pt(code: String, e: Double = 0.0) = CodedPoint("P${(n + 1).toInt()}", n++, e, null, code)

    @Test fun `parser splits codes, string numbers and controls`() {
        val p = CodeParser.parse("EP1 ST BC2 POC TREE", pipeline)
        assertEquals(listOf("EP" to "1", "BC" to "2", "TREE" to ""), p.features.map { it.code to it.string })
        assertEquals(setOf("ST"), p.features[0].controls)
        assertEquals(setOf("POC"), p.features[1].controls)
        assertNull(p.features[2].feature)
        assertEquals(listOf("END"), CodeParser.parse("END EP", pipeline).unknownControls)
    }

    @Test fun `points with the same code and string join in order, separate strings stay apart`() {
        val lines = LineworkBuilder.build(listOf(pt("EP1"), pt("EP2"), pt("EP1"), pt("EP2"), pt("EP1")), pipeline)
        assertEquals(2, lines.size)
        assertEquals(listOf("P1", "P3", "P5"), lines.first { it.string == "1" }.vertices.map { it.point.name })
        assertEquals(listOf("P2", "P4"), lines.first { it.string == "2" }.vertices.map { it.point.name })
    }

    @Test fun `start, end and close`() {
        val lines = LineworkBuilder.build(
            listOf(pt("EP"), pt("EP"), pt("EP ST"), pt("EP"), pt("EP END"), pt("EP"), pt("BLDG"), pt("BLDG"), pt("BLDG CLO")),
            pipeline,
        )
        val ep = lines.filter { it.code == "EP" }
        assertEquals(listOf(listOf("P1", "P2"), listOf("P3", "P4", "P5")), ep.map { l -> l.vertices.map { it.point.name } })
        // P6 starts a new EP string that never gets a second point: dropped.
        val bldg = lines.single { it.code == "BLDG" }
        assertTrue(bldg.closed)
        assertEquals(FeatureType.POLYGON, bldg.type)
    }

    @Test fun `arcs are marked from start to end`() {
        val l = LineworkBuilder.build(listOf(pt("BC"), pt("BC POC"), pt("BC"), pt("BC"), pt("BC PT"), pt("BC")), pipeline).single()
        assertEquals(
            listOf(VertexKind.LINE, VertexKind.ARC_START, VertexKind.ON_ARC, VertexKind.ON_ARC, VertexKind.ARC_END, VertexKind.LINE),
            l.vertices.map { it.kind },
        )
    }

    @Test fun `curve and line control words work on every line code`() {
        val l = LineworkBuilder.build(
            listOf(
                pt("EP3 ST"), pt("EP3 POL"), pt("EP3 PI"), pt("EP3 POC"), pt("EP3 PI"), pt("EP3 MP"),
                pt("EP3 PT"), pt("EP3 POC"), pt("EP3"), pt("EP3 POC"), pt("EP3 PT"), pt("EP3 END"), pt("EP3"),
            ),
            pipeline,
        ).single()
        assertEquals("3", l.string)
        assertEquals(
            listOf(
                VertexKind.LINE, VertexKind.ON_LINE, VertexKind.CORNER, VertexKind.ARC_START, VertexKind.ARC_PI, VertexKind.MID_ARC,
                VertexKind.ARC_END, VertexKind.ARC_START, VertexKind.ON_ARC, VertexKind.ARC_START, VertexKind.ARC_END, VertexKind.LINE,
            ),
            l.vertices.map { it.kind },
        )
        val d = ControlCodes()
        assertEquals(setOf("ST", "END", "CLO", "POC", "PT", "POL", "MP", "PI"), d.all)
        assertEquals(8, d.described().size)
    }

    @Test fun `one point can feed two lines, point codes make no linework`() {
        val lines = LineworkBuilder.build(listOf(pt("EP1 BC1"), pt("EP1 BC1 VALVE"), pt("TP")), pipeline)
        assertEquals(setOf("EP", "BC"), lines.map { it.code }.toSet())
        assertTrue(lines.all { it.vertices.size == 2 })
    }

    @Test fun `polygons close automatically at the end of the data`() {
        val l = LineworkBuilder.build(listOf(pt("BLDG"), pt("BLDG"), pt("BLDG")), pipeline).single()
        assertTrue(l.closed)
    }

    @Test fun `custom control words`() {
        val lib = pipeline.copy(control = ControlCodes(start = "B", end = "E", close = "C", arcStart = "BA", arcEnd = "EA"))
        val lines = LineworkBuilder.build(listOf(pt("EP"), pt("EP E"), pt("EP"), pt("EP")), lib)
        assertEquals(2, lines.size)
    }
}
