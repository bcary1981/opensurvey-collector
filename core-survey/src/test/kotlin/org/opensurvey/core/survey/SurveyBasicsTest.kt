// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.survey

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SurveyBasicsTest {

    @Test
    fun `point names increment like crews expect`() {
        assertEquals("101", PointNames.next("100"))
        assertEquals("CP8", PointNames.next("CP7"))
        assertEquals("TOPO-010", PointNames.next("TOPO-009"))
        assertEquals("1000", PointNames.next("999"))
        assertEquals("A1", PointNames.next("A"))
        assertEquals("99B1", PointNames.next("99B"))
        assertEquals("100000000000000000001", PointNames.next("100000000000000000000"))
    }

    @Test
    fun `next free name skips taken ones`() {
        assertEquals("104", PointNames.nextFree("100", setOf("101", "102", "103")))
    }

    @Test
    fun `survey foot and international foot stay distinct`() {
        assertEquals(0.3048006096012192, LengthUnit.US_SURVEY_FOOT.toMeters(1.0), 1e-15)
        assertEquals(0.3048, LengthUnit.INTERNATIONAL_FOOT.toMeters(1.0), 1e-15)
        // 2 ppm: 6.1 mm at 10,000 ft.
        val diff = LengthUnit.US_SURVEY_FOOT.toMeters(10_000.0) - LengthUnit.INTERNATIONAL_FOOT.toMeters(10_000.0)
        assertEquals(0.0061, diff, 1e-4)
    }

    @Test
    fun `antenna height and phase-centre offset reduce to the mark`() {
        val a = AntennaSetup(heightToArpMeters = 1.8, phaseCenterOffsetMeters = 0.065)
        assertEquals(100.0 - 0.065 - 1.8, a.groundHeight(100.0), 1e-12)
    }

    @Test
    fun `ellipsoid arc lengths match GRS80 values`() {
        assertEquals(110574.27, Geodesy.metersPerDegreeLatitude(0.0), 0.01)
        assertEquals(111319.49, Geodesy.metersPerDegreeLongitude(0.0), 0.01)
        assertEquals(111693.98, Geodesy.metersPerDegreeLatitude(Math.toRadians(90.0)), 0.01)
    }

    @Test
    fun `CSV quoting follows RFC 4180`() {
        assertEquals("EP", CsvExport.escape("EP"))
        assertEquals("\"EP,1\"", CsvExport.escape("EP,1"))
        assertEquals("\"say \"\"hi\"\"\"", CsvExport.escape("say \"hi\""))
    }

    @Test
    fun `presets are sane`() {
        assertTrue(SurveyStyle.PRESETS.all { it.epochs >= 1 })
        assertEquals(listOf("Topo", "Rapid point", "Observed control"), SurveyStyle.PRESETS.map { it.name })
    }
}
