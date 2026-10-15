// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.survey

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.opensurvey.core.geodesy.GeoidGrid

class KeyedPointsTest {
    private val sft = CoordinateSystem("SPCS83_COLORADO_CENTRAL", LengthUnit.US_SURVEY_FOOT)
    private val metres = CoordinateSystem("SPCS83_COLORADO_CENTRAL", LengthUnit.METER)

    private fun flatGeoid(): GeoidGrid {
        val rows = 11; val cols = 11
        return GeoidGrid.parse(GeoidGrid.encode(39.5, 360 - 105.25, 0.05, 0.05, rows, cols, FloatArray(rows * cols) { -17.0f }), "flat")
    }

    private fun measured(name: String): MeasuredPoint =
        (measure(request(name = name), epoch(0), epoch(1), epoch(2)) as MeasureProgress.Completed).point

    private fun store() = InMemoryJobStore(JobInfo("j", "Job", FIXED_CLOCK.instant()), FIXED_CLOCK)

    @Test fun `grid to geodetic round-trips through the geoid`() {
        val conv = GridConverter(sft, flatGeoid())
        val g = conv.convert(LAT, LON, H)
        val back = conv.toGeodetic(g.northing, g.easting, g.elevation)
        assertEquals(LAT, back.latitude, 1e-10)
        assertEquals(LON, back.longitude, 1e-10)
        assertEquals(H, back.ellipsoidHeight!!, 1e-6)
        assertEquals(HeightType.ORTHOMETRIC, back.heightType)
        assertNull(conv.toGeodetic(g.northing, g.easting, null).ellipsoidHeight)
    }

    @Test fun `entered feet are re-expressed exactly in a metre job of the same zone`() {
        val ft = GridConverter(sft, null)
        val m = GridConverter(metres, null)
        val g = ft.convert(LAT, LON, H)
        val v = m.fromOtherUnit(sft, g.northing, g.easting, g.elevation)!!
        val gm = m.convert(LAT, LON, H)
        assertEquals(gm.northing, v.northing, 1e-6)
        assertEquals(gm.easting, v.easting, 1e-6)
        assertEquals(gm.elevation, v.elevation!!, 1e-6)
        assertNull(m.fromOtherUnit(CoordinateSystem("UTM_GRS80_13N", LengthUnit.METER), 1.0, 2.0, null))
    }

    @Test fun `one name space for measured and keyed points`() = runBlocking {
        val s = store()
        s.store(measured("100"))
        assertEquals(StoreResult.NameExists("100"), s.storeKeyed(KeyedCoordinate("100", 1.0, 2.0, null, "")))
        assertEquals(StoreResult.NameExists("100"), s.storeKeyed(KeyedCoordinate("100", 1.0, 2.0, null, ""), replace = true))

        val r = s.storeKeyed(KeyedCoordinate("CP1", 5000.0, 3000.0, 100.0, sft.encode(), code = "CTRL")) as StoreResult.Stored
        assertTrue(r.isNewPoint)
        assertEquals(setOf("100", "CP1"), s.pointNames())
        assertEquals(StoreResult.NameExists("CP1"), s.store(measured("CP1")))
        assertThrows(IllegalStateException::class.java) { runBlocking { s.store(measured("CP1"), addToExisting = true) } }

        val again = s.storeKeyed(KeyedCoordinate("CP1", 5001.0, 3000.0, 100.0, sft.encode()), replace = true) as StoreResult.Stored
        assertFalse(again.isNewPoint)
        assertEquals(5001.0, s.keyedPoint("CP1")!!.value.northing, 0.0)
        assertEquals(1, s.keyedPoints().first().size)

        assertTrue(s.deletePoint("CP1", "typo"))
        assertNull(s.keyedPoint("CP1"))
        assertEquals(setOf("100"), s.pointNames())
    }

    @Test fun `check shots are kept but never move the point`() = runBlocking {
        val s = store()
        s.store(measured("100"))
        val before = s.point("100")!!
        s.storeCheck((measure(request(name = "100"), epoch(0, upM = 0.02), epoch(1, upM = 0.02), epoch(2, upM = 0.02)) as MeasureProgress.Completed).point)
        assertEquals(before.ellipsoidHeight, s.point("100")!!.ellipsoidHeight, 0.0)
        assertEquals(1, s.point("100")!!.observationCount)
        assertEquals(listOf(ObservationRole.NORMAL, ObservationRole.CHECK), s.observations("100").map { it.role })
        assertThrows(IllegalStateException::class.java) { runBlocking { s.storeCheck(measured("999")) } }
    }

    @Test fun `combined list has grid for both kinds and check deltas`() = runBlocking {
        val s = store()
        val conv = GridConverter(sft, flatGeoid())
        s.store(measured("100"))
        val g = conv.convert(s.point("100")!!)
        s.storeKeyed(KeyedCoordinate("DESIGN", g.northing + 1.0, g.easting - 2.0, g.elevation + 0.5, sft.encode(), source = PointSource.COMPUTED))
        val all = JobPoints.combine(s.points().first(), s.keyedPoints().first(), conv)
        assertEquals(setOf("100", "DESIGN"), all.map { it.name }.toSet())
        val d = all.single { it.name == "DESIGN" }
        assertEquals(g.northing + 1.0, d.northing!!, 1e-9)
        assertTrue(d.latitude != null) // placed on the map via the inverse
        val check = CheckDeltas.of(d, g)!!
        assertEquals(-1.0, check.dNorth, 1e-9)
        assertEquals(2.0, check.dEast, 1e-9)
        assertEquals(-0.5, check.dElevation!!, 1e-9)
        assertEquals(Math.hypot(1.0, 2.0), check.horizontal, 1e-12)

        // Same point viewed from a metre job: entered feet are converted, not reinterpreted.
        val inMetres = JobPoints.combine(emptyList(), s.keyedPoints().first(), GridConverter(metres, flatGeoid())).single()
        assertEquals(LengthUnit.US_SURVEY_FOOT.toMeters(g.elevation + 0.5), inMetres.elevation!!, 1e-9)
    }

    @Test fun `PNEZD of all points includes keyed ones and matches the measured-only export`() = runBlocking {
        val s = store()
        val conv = GridConverter(sft, flatGeoid())
        s.store(measured("100"))
        s.storeKeyed(KeyedCoordinate("CP1", 1000.0, 2000.0, null, sft.encode(), code = "CTRL", attributes = mapOf("Set" to "rebar, cap")))
        val all = JobPoints.combine(s.points().first(), s.keyedPoints().first(), conv)
        val text = CsvExport.pnezdAll(all).text
        val lines = text.split("\r\n").filter { it.isNotEmpty() }
        assertEquals(CsvExport.pnezd(s.points().first(), conv).text.trimEnd(), lines[0])
        assertEquals("CP1,1000.0000,2000.0000,,\"CTRL Set=rebar, cap\"", lines[1])
    }

    @Test fun `keyed point validation`() {
        assertThrows(IllegalArgumentException::class.java) { KeyedCoordinate(" ", 1.0, 1.0, null, "") }
        assertThrows(IllegalArgumentException::class.java) { KeyedCoordinate("A", Double.NaN, 1.0, null, "") }
        assertThrows(IllegalArgumentException::class.java) { KeyedCoordinate("A", 1.0, 1.0, null, "", source = PointSource.GNSS) }
    }
}

class ContinuousTest {
    @Test fun `distance and time triggers`() {
        val t0 = java.time.Instant.parse("2026-10-14T12:00:00Z")
        val mPerDeg = Geodesy.metersPerDegreeLatitude(Math.toRadians(LAT))
        val byDistance = ContinuousTrigger(distanceMeters = 5.0)
        assertTrue(byDistance.isDue(LAT, LON, t0))
        byDistance.stored(LAT, LON, t0)
        assertFalse(byDistance.isDue(LAT + 4.9 / mPerDeg, LON, t0.plusSeconds(600)))
        assertTrue(byDistance.isDue(LAT + 5.1 / mPerDeg, LON, t0.plusSeconds(1)))

        val either = ContinuousTrigger(distanceMeters = 10.0, interval = java.time.Duration.ofSeconds(5))
        either.stored(LAT, LON, t0)
        assertFalse(either.isDue(LAT, LON, t0.plusSeconds(4)))
        assertTrue(either.isDue(LAT, LON, t0.plusSeconds(5)))
        assertThrows(IllegalArgumentException::class.java) { ContinuousTrigger(null, null) }
        assertEquals(1, ContinuousTrigger.STYLE.epochs)
    }
}
