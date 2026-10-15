// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.codes

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LibraryFilesTest {
    private val lib = FeatureLibrary(
        "Pipeline \"as-built\"",
        listOf(
            FeatureCode(
                "VALVE", "Valve, gate or ball", FeatureType.POINT,
                listOf(
                    AttributeDef.Choice("Type", listOf("Gate", "Ball"), required = true, allowOther = true),
                    AttributeDef.Number("Size_in", min = 0.5, max = 60.0, decimals = 1),
                    AttributeDef.Number("Count", integer = true, default = "1"),
                    AttributeDef.Text("Notes", maxLength = 40),
                    AttributeDef.Date("Installed"),
                    AttributeDef.Photo("Photo"),
                ),
                layer = "V-VALVE", color = 0xFF8800,
            ),
            FeatureCode("EP", "Edge of pavement", FeatureType.LINE),
            FeatureCode("BLDG", "Building", FeatureType.POLYGON),
        ),
        ControlCodes(start = "B", end = "E", close = "C", arcStart = "BC", arcEnd = "EC"),
    )

    @Test fun `JSON round-trips exactly`() {
        val text = LibraryFiles.toJson(lib)
        assertTrue(text.contains("\"format\": \"opensurvey-feature-library\""))
        assertEquals(lib, LibraryFiles.fromJson(text))
    }

    @Test fun `JSON reader handles escapes, numbers and nesting`() {
        val v = Json.parse("""{"a": [1, -2.5e2, true, null, "x\"y\u00e9\n"], "b": {}}""") as Map<*, *>
        assertEquals(listOf(1.0, -250.0, true, null, "x\"yé\n"), v["a"])
        assertEquals(emptyMap<String, Any?>(), v["b"])
        assertThrows(IllegalArgumentException::class.java) { Json.parse("{\"a\": 1,}") }
        assertThrows(IllegalArgumentException::class.java) { Json.parse("[1] 2") }
        assertThrows(IllegalArgumentException::class.java) { LibraryFiles.fromJson("{\"format\": \"other\"}") }
    }

    @Test fun `CSV code list with header, types, and problems reported`() {
        val r = LibraryFiles.fromCsv(
            "Code,Description,Type,Layer\nEP,Edge of pavement,line,\nTREE,\"Tree, deciduous\",point,VEG\nST,start,,\nEP,again,,\nBAD CODE,x\nBLDG,Building,polygon\n",
            "Topo",
        )
        assertEquals(listOf("EP", "TREE", "BLDG"), r.library.codes.map { it.code })
        assertEquals(FeatureType.LINE, r.library.find("ep")!!.type)
        assertEquals("Tree, deciduous", r.library.find("TREE")!!.description)
        assertEquals("VEG", r.library.find("TREE")!!.layer)
        assertEquals(3, r.warnings.size)
    }

    @Test fun `FXL import reads codes, attributes and control codes, and reports the rest`() {
        val xml = """<?xml version="1.0" encoding="utf-8"?>
            <FeatureLibrary Name="Utility">
              <ControlCodes>
                <ControlCodeDefinition Code="BL" Action="StartJoinSequence"/>
                <ControlCodeDefinition Code="EL" Action="EndJoinSequence"/>
                <ControlCodeDefinition Code="CL" Action="CloseSequence"/>
                <ControlCodeDefinition Code="SA" Action="StartTangentialArc"/>
                <ControlCodeDefinition Code="EA" Action="EndTangentialArc"/>
                <ControlCodeDefinition Code="RECT" Action="Rectangle"/>
              </ControlCodes>
              <PointFeatureDefinition Code="MH" Description="Manhole" Layer="SS-MH" Colour="#00FF00">
                <Attributes>
                  <ListAttribute Name="Material" Required="true">
                    <Item>Concrete</Item><Item>Brick</Item>
                  </ListAttribute>
                  <DoubleAttribute Name="Rim" Minimum="0" Maximum="5000" DecimalPlaces="2"/>
                  <IntegerAttribute Name="Pipes" Minimum="1" Maximum="12"/>
                  <TextAttribute Name="Comment" MaxLength="50"/>
                  <PhotoAttribute Name="Photo"/>
                  <TimeAttribute Name="Time"/>
                </Attributes>
              </PointFeatureDefinition>
              <LineFeatureDefinition Code="SS" Description="Sanitary sewer" Layer="SS"/>
              <PolygonFeatureDefinition Code="PAD" Description="Concrete pad"/>
              <LineFeatureDefinition Code="EA" Description="clashes"/>
            </FeatureLibrary>"""
        val r = LibraryFiles.fromFxl(xml.byteInputStream(), "fallback")
        val l = r.library
        assertEquals("Utility", l.name)
        assertEquals(ControlCodes("BL", "EL", "CL", "SA", "EA"), l.control)
        assertEquals(listOf("MH", "SS", "PAD"), l.codes.map { it.code })
        val mh = l.find("MH")!!
        assertEquals("SS-MH", mh.layer)
        assertEquals(0x00FF00, mh.color)
        assertEquals(listOf("Material", "Rim", "Pipes", "Comment", "Photo"), mh.attributes.map { it.name })
        assertEquals(AttributeDef.Choice("Material", listOf("Concrete", "Brick"), required = true), mh.attributes[0])
        assertEquals(AttributeDef.Number("Pipes", min = 1.0, max = 12.0, decimals = 0, integer = true), mh.attributes[2])
        assertEquals(FeatureType.POLYGON, l.find("PAD")!!.type)
        // RECT action, the Time attribute and the EA clash are all reported.
        assertEquals(3, r.warnings.size)
        // The imported library works with linework straight away.
        assertTrue(l.validate("MH", mapOf("Material" to "Brick", "Rim" to "5280.1")).containsKey("Rim"))
    }

    @Test fun `FXL with a DTD is refused`() {
        val evil = """<?xml version="1.0"?><!DOCTYPE x [<!ENTITY e SYSTEM "file:///etc/passwd">]><FeatureLibrary>&e;</FeatureLibrary>"""
        assertThrows(Exception::class.java) { LibraryFiles.fromFxl(evil.byteInputStream(), "x") }
    }
}
