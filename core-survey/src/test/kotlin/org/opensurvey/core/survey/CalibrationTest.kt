// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.survey

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.opensurvey.core.geodesy.GeoidGrid
import kotlin.math.cos
import kotlin.math.sin

class CalibrationTest {
    private val sft = CoordinateSystem("SPCS83_COLORADO_CENTRAL", LengthUnit.US_SURVEY_FOOT)

    private fun flatGeoid(): GeoidGrid {
        val rows = 11; val cols = 11
        return GeoidGrid.parse(GeoidGrid.encode(39.5, 360 - 105.25, 0.05, 0.05, rows, cols, FloatArray(rows * cols) { -17.0f }), "flat")
    }

    private fun store() = InMemoryJobStore(JobInfo("j", "Job", FIXED_CLOCK.instant()), FIXED_CLOCK)

    /** A measured point [northM] / [eastM] metres from the fixture position. */
    private fun measuredAt(name: String, northM: Double, eastM: Double, upM: Double = 0.0): MeasuredPoint {
        val mLon = Geodesy.metersPerDegreeLongitude(Math.toRadians(LAT))
        val p = (measure(request(name = name, code = "CP"), epoch(0, northM = northM, upM = upM), epoch(1, northM = northM, upM = upM), epoch(2, northM = northM, upM = upM)) as MeasureProgress.Completed).point
        return p.copy(longitude = p.longitude + eastM / mLon)
    }

    @Test fun `v1 coordinate systems still read, calibration round-trips`() {
        assertEquals(sft, CoordinateSystem.decode("v1|SPCS83_COLORADO_CENTRAL|US_SURVEY_FOOT|"))
        val cal = CalibrationParams(0.99999, 0.0012, 1.0, 2.0, 1000.0, 2000.0, -1.25, 1e-5, -2e-5, 4, 3)
        val cs = sft.copy(geoidId = "g18", calibration = cal)
        assertEquals(cs, CoordinateSystem.decode(cs.encode()))
        assertNull(CoordinateSystem.decode("v2|SPCS83_COLORADO_CENTRAL|US_SURVEY_FOOT||1,2,3"))
    }

    @Test fun `known rotation, scale, shift and tilt are recovered, and grid round-trips through the calibration`() = runBlocking {
        val s = store()
        val raw = GridConverter(sft, flatGeoid())
        // Local system: rotated 1.5°, scale 1.0002, shifted, with a tilted vertical datum.
        val rot = Math.toRadians(1.5); val k = 1.0002
        fun local(g: GridCoordinate): Triple<Double, Double, Double> {
            val e = g.easting - 3_140_000; val n = g.northing - 1_700_000
            return Triple(
                k * (sin(rot) * e + cos(rot) * n) + 5000.0,
                k * (cos(rot) * e - sin(rot) * n) + 10000.0,
                g.elevation - 12.0 + 0.0001 * n - 0.0002 * e,
            )
        }
        val offsets = listOf(0.0 to 0.0, 300.0 to 20.0, 40.0 to 400.0, -250.0 to -180.0, 150.0 to -320.0)
        val pairs = offsets.mapIndexed { i, (dn, de) ->
            val m = measuredAt("G$i", dn, de, upM = i * 0.5)
            s.store(m)
            val g = raw.convert(m.latitude, m.longitude, m.groundEllipsoidHeight)
            val (ln, le, lz) = local(g)
            s.storeKeyed(KeyedCoordinate("L$i", ln, le, lz, sft.encode()))
            CalibrationPair("G$i", "L$i")
        }
        val pts = JobPoints.combine(s.points().first(), s.keyedPoints().first(), raw)
        val out = Calibrations.solve(pairs, pts, raw) as CalibrationOutcome.Solved
        val cal = out.calibration
        assertEquals(k, cal.scale, 1e-9)
        assertEquals(1.5, cal.rotationDeg, 1e-7)
        assertTrue(cal.maxHorizontalResidual!! < 1e-6)
        assertTrue(cal.maxVerticalResidual!! < 1e-6)
        assertTrue(out.warnings.isEmpty(), out.warnings.toString())

        val calibrated = GridConverter(sft.copy(calibration = CalibrationParams.of(cal)), flatGeoid())
        assertTrue(calibrated.isCalibrated)
        val m = s.point("G3")!!
        val g = calibrated.convert(m)
        val (ln, le, lz) = local(raw.convert(m))
        assertEquals(ln, g.northing, 1e-6)
        assertEquals(le, g.easting, 1e-6)
        assertEquals(lz, g.elevation, 1e-6)
        val back = calibrated.toGeodetic(g.northing, g.easting, g.elevation)
        assertEquals(m.latitude, back.latitude, 1e-11)
        assertEquals(m.longitude, back.longitude, 1e-11)
        assertEquals(m.ellipsoidHeight, back.ellipsoidHeight!!, 1e-6)
        // Keyed local values are left as entered, so the control lands on itself.
        val l3 = JobPoints.combine(emptyList(), listOf(s.keyedPoint("L3")!!), calibrated).single()
        assertEquals(ln, l3.northing!!, 1e-9)
        assertEquals(m.latitude, l3.latitude!!, 1e-9)
        assertFalse(calibrated.withoutCalibration().isCalibrated)
    }

    @Test fun `bad pairs are explained`() = runBlocking {
        val s = store()
        val raw = GridConverter(sft, null)
        s.store(measuredAt("G1", 0.0, 0.0))
        s.storeKeyed(KeyedCoordinate("L1", 1.0, 2.0, null, sft.encode()))
        val pts = JobPoints.combine(s.points().first(), s.keyedPoints().first(), raw)
        assertTrue(Calibrations.solve(listOf(CalibrationPair("L1", "G1")), pts, raw) is CalibrationOutcome.Problem)
        assertTrue(Calibrations.solve(listOf(CalibrationPair("G1", "X")), pts, raw) is CalibrationOutcome.Problem)
        val one = Calibrations.solve(listOf(CalibrationPair("G1", "L1")), pts, raw) as CalibrationOutcome.Solved
        assertEquals(3, one.warnings.size) // shift only; no elevation on L1; no geoid
        val pairs = listOf(CalibrationPair("G1", "L1", true, false), CalibrationPair("G2", "L2"))
        assertEquals(pairs, Calibrations.decode(Calibrations.encode(pairs)))
    }

    @Test fun `editing a measured point keeps the observation and recomputes the height`() = runBlocking {
        val s = store()
        val m = measuredAt("100", 0.0, 0.0)
        s.store(m)
        val before = s.point("100")!!
        assertEquals(2.0, before.antennaHeightMeters!!, 0.0)
        assertTrue(s.editPoint("100", PointEdit(code = "IP", attributes = mapOf("Set" to "rebar"), antennaHeightMeters = 1.8), "rod was 1.8"))
        val after = s.point("100")!!
        assertEquals("IP", after.code)
        assertEquals(mapOf("Set" to "rebar"), after.attributes)
        assertEquals(before.ellipsoidHeight + 0.2, after.ellipsoidHeight, 1e-9)
        assertEquals(m, s.observations("100").single().measured) // raw record untouched
        // A new observation replaces the edit.
        s.store(measuredAt("100", 0.0, 0.0), addToExisting = true)
        assertEquals("CP", s.point("100")!!.code)

        s.storeKeyed(KeyedCoordinate("K1", 1.0, 2.0, 3.0, ""))
        assertTrue(s.editPoint("K1", PointEdit(code = "CTRL"), "fix code"))
        assertEquals("CTRL", s.keyedPoint("K1")!!.value.code)
        assertEquals(3.0, s.keyedPoint("K1")!!.value.elevation!!, 0.0)
        assertFalse(s.editPoint("nope", PointEdit(code = "X"), ""))
    }
}

class ReceiverDatumTest {
    @Test fun `ITRF positions are transformed to NAD83 before projection, and back`() {
        val cs = CoordinateSystem("SPCS83_COLORADO_CENTRAL", LengthUnit.METER, receiverDatum = ReceiverDatum.ITRF2014)
        assertEquals(cs, CoordinateSystem.decode(cs.encode()))
        val plain = GridConverter(cs.copy(receiverDatum = ReceiverDatum.AS_IS), null)
        val itrf = GridConverter(cs, null)
        // PROJ: this ITRF2014 position at 2026.5 is 39.73919535063144, -104.99028433087373, 1610.2034 in NAD83(2011).
        val a = itrf.convert(39.7392, -104.9903, 1609.344, 2026.5)
        val b = plain.convert(39.73919535063144, -104.99028433087373, 1610.2034143405035)
        assertEquals(b.northing, a.northing, 1e-4)
        assertEquals(b.easting, a.easting, 1e-4)
        assertEquals(b.elevation, a.elevation, 1e-4)
        assertTrue(kotlin.math.hypot(a.northing - plain.convert(39.7392, -104.9903, 1609.344).northing, a.easting - plain.convert(39.7392, -104.9903, 1609.344).easting) > 1.0)
        val back = itrf.toGeodetic(a.northing, a.easting, a.elevation)
        assertEquals(39.7392, back.latitude, 1e-7) // epoch "now" vs 2026.5: millimetres
        assertEquals(2026.0, decimalYear(java.time.Instant.parse("2026-01-01T00:00:00Z")), 1e-12)
        assertEquals(2026.5, decimalYear(java.time.Instant.parse("2026-07-02T12:00:00Z")), 1e-3)
    }
}
