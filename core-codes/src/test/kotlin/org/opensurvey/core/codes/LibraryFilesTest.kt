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
            FeatureCode("EP", "Edge of pavement", FeatureType.LINE, group = "Roads"),
            FeatureCode("BLDG", "Building", FeatureType.POLYGON),
        ),
        ControlCodes(start = "B", end = "E", close = "C", arcStart = "BC", arcEnd = "EC", pointOnLine = "OL", midCurve = "MC", pi = "IP"),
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

    @Test fun `FXL import reads codes, attributes, groups and control codes, and reports the rest`() {
        // Made up for this test, laid out like FXL files from field software.
        val xml = """<?xml version="1.0" encoding="utf-8"?>
            <FeatureCodingDefinitions SchemaVersion="1" xmlns="http://example.org/fxl">
              <LineStyleDefinitions><LineStyleDefinition Name="Dashed"/></LineStyleDefinitions>
              <ControlCodeDefinitions>
                <ControlCodeDefinition Type="Start" Description="begin" Code="BL"/>
                <ControlCodeDefinition Type="End" Description="stop" Code="EL"/>
                <ControlCodeDefinition Type="Close" Description="close" Code="CL"/>
                <ControlCodeDefinition Type="StartArc" Description="arc on" Code="SA"/>
                <ControlCodeDefinition Type="EndArc" Description="arc off" Code="EA"/>
                <ControlCodeDefinition Type="StartRectangle" Description="box" Code="RECT"/>
              </ControlCodeDefinitions>
              <FeatureDefinitions>
                <PointFeatureDefinition Code="MH" Name="Manhole" Category="Sewer" Color="FF00FF00" Layer="SS-MH">
                  <Attributes>
                    <ListAttribute Name="Material" EntryMethod="Required" DefaultItemIndex="1">
                      <ListItems><Item>Concrete</Item><Item>Brick</Item></ListItems>
                    </ListAttribute>
                    <DoubleAttribute Name="Rim" EntryMethod="Optional" MinimumValue="0" MaximumValue="5000" NumberOfDecimals="2"/>
                    <IntegerAttribute Name="Pipes" EntryMethod="Optional" DefaultValue="2" MinimumValue="1" MaximumValue="12"/>
                    <DoubleAttribute Name="Invert" EntryMethod="Optional" MinimumValue="-1.7976931348623157E+308" MaximumValue="1.7976931348623157E+308"/>
                    <StringAttribute Name="Comment" EntryMethod="OfficeUseOnly" MaximumLength="50"/>
                    <PhotoAttribute Name="Photo" EntryMethod="Optional"/>
                    <TimeAttribute Name="Time"/>
                  </Attributes>
                  <Symbols><SymbolName>circle</SymbolName><ListAttribute Name="Material" Value="Brick"/></Symbols>
                </PointFeatureDefinition>
                <LineFeatureDefinition Code="SS" Name="Sanitary sewer" Category="Utilities" Layer="SS"/>
                <PolygonFeatureDefinition Code="PAD" Name="Concrete pad" Category="Structures"/>
                <BlockFeatureDefinition Code="SIGN" Name="Sign" Category="Structures"/>
                <LineFeatureDefinition Code="EA" Name="clashes"/>
              </FeatureDefinitions>
              <FeatureCodeGroupDefinitions>
                <FeatureCodeGroupDefinition Name="Wet utilities"><Items><Item><Code>SS</Code></Item><Item><Code>MH</Code></Item></Items></FeatureCodeGroupDefinition>
              </FeatureCodeGroupDefinitions>
            </FeatureCodingDefinitions>"""
        val r = LibraryFiles.fromFxl(xml.byteInputStream(), "fallback")
        val l = r.library
        assertEquals("fallback", l.name)
        assertEquals(ControlCodes("BL", "EL", "CL", "SA", "EA"), l.control)
        assertEquals(listOf("MH", "SS", "PAD", "SIGN"), l.codes.map { it.code })
        val mh = l.find("MH")!!
        assertEquals("Manhole", mh.description)
        assertEquals("Wet utilities", mh.group)
        assertEquals("Structures", l.find("PAD")!!.group)
        assertEquals("SS-MH", mh.layer)
        assertEquals(0x00FF00, mh.color)
        assertEquals(listOf("Material", "Rim", "Pipes", "Invert", "Comment", "Photo"), mh.attributes.map { it.name })
        assertEquals(AttributeDef.Number("Invert"), mh.attributes[3])
        assertEquals(AttributeDef.Choice("Material", listOf("Concrete", "Brick"), required = true, default = "Brick"), mh.attributes[0])
        assertEquals(AttributeDef.Number("Rim", min = 0.0, max = 5000.0, decimals = 2), mh.attributes[1])
        assertEquals(AttributeDef.Number("Pipes", default = "2", min = 1.0, max = 12.0, decimals = 0, integer = true), mh.attributes[2])
        assertEquals(AttributeDef.Text("Comment", maxLength = 50), mh.attributes[4])
        assertEquals(FeatureType.POLYGON, l.find("PAD")!!.type)
        // RECT, the Time attribute, the EA clash and the block are reported; the symbol's ListAttribute is not.
        assertEquals(4, r.warnings.size, r.warnings.toString())
    }

    @Test fun `FXL with a DTD is refused`() {
        val evil = """<?xml version="1.0"?><!DOCTYPE x [<!ENTITY e SYSTEM "file:///etc/passwd">]><FeatureLibrary>&e;</FeatureLibrary>"""
        assertThrows(Exception::class.java) { LibraryFiles.fromFxl(evil.byteInputStream(), "x") }
    }
}
