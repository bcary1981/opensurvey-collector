// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.survey

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.opensurvey.core.nmea.FixQuality
import java.time.Instant
import kotlin.math.sqrt

class MeasureSessionTest {

    @Test
    fun `topo averages three fixed epochs and reduces to the ground`() {
        val p = measure(request(), epoch(0, upM = 0.01), epoch(1, upM = 0.0), epoch(2, upM = -0.01))
        p as MeasureProgress.Completed
        val m = p.point
        assertEquals(3, m.epochs.size)
        assertEquals(LAT, m.latitude, 1e-12)
        assertEquals(H, m.antennaEllipsoidHeight, 1e-9)
        assertEquals(H - 2.0, m.groundEllipsoidHeight, 1e-9)
        assertEquals(sqrt(0.006 * 0.006 + 0.008 * 0.008), m.horizontalSigma!!, 1e-12)
        assertEquals(0.015, m.verticalSigma!!, 1e-12)
        assertEquals(sqrt(2e-4 / 3), m.verticalScatterRms, 1e-9)
        assertEquals(0.01, m.maxVerticalDeviation, 1e-9)
        assertEquals(Instant.parse("2026-10-13T17:28:00Z"), m.startTime)
        assertEquals(Instant.parse("2026-10-13T17:28:02Z"), m.endTime)
        assertEquals("0001", m.baseStationId)
        assertEquals(FixQuality.RTK_FIXED, m.worstFix)
        assertEquals(0, m.restarts)
    }

    @Test
    fun `float epochs are not counted`() {
        val s = MeasureSession(request(), FIXED_CLOCK)
        val p1 = s.onEpoch(epoch(0, fix = FixQuality.RTK_FLOAT)) as MeasureProgress.Collecting
        assertEquals(0, p1.accepted)
        assertTrue(p1.lastRejection is Rejection.FixNotAllowed)
        s.onEpoch(epoch(1)); s.onEpoch(epoch(2))
        val done = s.onEpoch(epoch(3)) as MeasureProgress.Completed
        assertEquals(1, done.point.rejectedEpochs)
    }

    @Test
    fun `losing the fix mid-measurement restarts collection`() {
        val s = MeasureSession(request(), FIXED_CLOCK)
        s.onEpoch(epoch(0)); s.onEpoch(epoch(1))
        val lost = s.onEpoch(epoch(2, fix = FixQuality.RTK_FLOAT)) as MeasureProgress.Collecting
        assertEquals(0, lost.accepted)
        assertEquals(1, lost.restarts)
        s.onEpoch(epoch(3)); s.onEpoch(epoch(4))
        val done = s.onEpoch(epoch(5)) as MeasureProgress.Completed
        assertEquals(1, done.point.restarts)
        assertEquals(Instant.parse("2026-10-13T17:28:03Z"), done.point.startTime)
    }

    @Test
    fun `precision failures do not restart, they wait`() {
        val s = MeasureSession(request(), FIXED_CLOCK)
        s.onEpoch(epoch(0)); s.onEpoch(epoch(1))
        val p = s.onEpoch(epoch(2, sigmaLat = 0.05)) as MeasureProgress.Collecting
        assertEquals(2, p.accepted)
        assertTrue(p.lastRejection is Rejection.HorizontalPrecision)
        assertTrue(p.lastRejection!!.message.startsWith("H precision 0.051 m over 0.020 m"))
    }

    @Test
    fun `the same epoch is never counted twice`() {
        val s = MeasureSession(request(), FIXED_CLOCK)
        s.onEpoch(epoch(0)); s.onEpoch(epoch(0)); s.onEpoch(epoch(0))
        assertEquals(1, (s.progress as MeasureProgress.Collecting).accepted)
    }

    @Test
    fun `unpaired GST is rejected when precision is required`() {
        val p = measure(request(), epoch(0, paired = false)) as MeasureProgress.Collecting
        assertEquals(Rejection.NoPrecision, p.lastRejection)
    }

    @Test
    fun `receivers without GST can measure when the style allows`() {
        val style = SurveyStyle.TOPO.copy(requirePrecision = false)
        val p = measure(request(style = style), epoch(0, sigmaLat = null, sigmaLon = null, sigmaH = null, paired = false), epoch(1, paired = false), epoch(2, paired = false))
        p as MeasureProgress.Completed
        assertNull(p.point.horizontalSigma) // not every epoch had a sigma
    }

    @Test
    fun `old corrections, high PDOP and few satellites are rejected`() {
        assertTrue((measure(request(), epoch(0, age = 15.0)) as MeasureProgress.Collecting).lastRejection is Rejection.CorrectionAge)
        assertTrue((measure(request(), epoch(0, pdop = 7.5)) as MeasureProgress.Collecting).lastRejection is Rejection.Pdop)
        assertTrue((measure(request(), epoch(0, pdop = null)) as MeasureProgress.Collecting).lastRejection is Rejection.Pdop)
        assertTrue((measure(request(), epoch(0, sats = 4)) as MeasureProgress.Collecting).lastRejection is Rejection.TooFewSatellites)
    }

    @Test
    fun `gives up after too many consecutive rejections`() {
        val style = SurveyStyle.TOPO.copy(maxConsecutiveRejections = 5)
        val floats = (0 until 5).map { epoch(it, fix = FixQuality.RTK_FLOAT) }.toTypedArray()
        val p = measure(request(style = style), *floats)
        p as MeasureProgress.Failed
        assertTrue(p.reason.contains("5 epochs"))
        assertTrue(p.reason.contains("RTK float"))
    }

    @Test
    fun `spread limit catches a moving pole`() {
        val style = SurveyStyle.TOPO.copy(maxHorizontalSpreadMeters = 0.02)
        val p = measure(request(style = style), epoch(0), epoch(1, northM = 0.05), epoch(2))
        p as MeasureProgress.Failed
        assertTrue(p.reason.contains("horizontally"))
    }

    @Test
    fun `horizontal scatter is measured in metres`() {
        val p = measure(request(style = SurveyStyle.TOPO.copy(epochs = 2)), epoch(0, northM = 0.01), epoch(1, northM = -0.01))
        p as MeasureProgress.Completed
        assertEquals(0.01, p.point.horizontalScatterRms, 1e-6)
        assertEquals(0.01, p.point.maxHorizontalDeviation, 1e-6)
    }

    @Test
    fun `cancel ends the session and later epochs are ignored`() {
        val s = MeasureSession(request(), FIXED_CLOCK)
        s.onEpoch(epoch(0))
        assertEquals(MeasureProgress.Failed("Cancelled"), s.cancel())
        s.onEpoch(epoch(1)); s.onEpoch(epoch(2)); s.onEpoch(epoch(3))
        assertEquals(MeasureProgress.Failed("Cancelled"), s.progress)
    }

    @Test
    fun `date falls back to the phone clock before RMC arrives`() {
        val p = measure(request(style = SurveyStyle.RAPID), epoch(0, date = null)) as MeasureProgress.Completed
        assertEquals(Instant.parse("2026-10-13T17:28:00Z"), p.point.startTime)
    }

    @Test
    fun `observed control needs 180 epochs`() {
        val epochs = (0 until 179).map { epoch(it, sats = 12, pdop = 1.2, sigmaLat = 0.004, sigmaLon = 0.004, sigmaH = 0.008) }
        val s = MeasureSession(request(style = SurveyStyle.OBSERVED_CONTROL), FIXED_CLOCK)
        epochs.forEach { s.onEpoch(it) }
        assertEquals(179, (s.progress as MeasureProgress.Collecting).accepted)
        assertTrue(s.onEpoch(epoch(179, sats = 12, pdop = 1.2, sigmaLat = 0.004, sigmaLon = 0.004, sigmaH = 0.008)) is MeasureProgress.Completed)
    }
}
