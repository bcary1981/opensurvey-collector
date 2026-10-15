// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: GPL-3.0-or-later

package org.opensurvey.data.job

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.opensurvey.core.nmea.FixQuality
import org.opensurvey.core.survey.AntennaSetup
import org.opensurvey.core.survey.JobInfo
import org.opensurvey.core.survey.KeyedCoordinate
import org.opensurvey.core.survey.ObservationRole
import org.opensurvey.core.survey.PointEdit
import org.opensurvey.core.survey.MeasureRequest
import org.opensurvey.core.survey.MeasuredPoint
import org.opensurvey.core.survey.ObservedEpoch
import org.opensurvey.core.survey.StoreResult
import org.opensurvey.core.survey.SurveyStyle
import java.io.File
import java.time.Instant

/** The JobStore contract on a real SQLite file, plus durability across close and reopen. */
@RunWith(AndroidJUnit4::class)
class RoomJobStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var dir: File
    private lateinit var file: File
    private val job = JobInfo("test-job", "Test job", Instant.parse("2026-10-13T17:00:00Z"))

    @Before fun setUp() {
        dir = File(context.cacheDir, "jobtest-${System.nanoTime()}").apply { mkdirs() }
        file = File(dir, "test.job")
    }

    @After fun tearDown() {
        dir.deleteRecursively()
    }

    private fun openStore() = RoomJobStore(JobDatabase.open(context, file), job, file, JobBackups(File(dir, "backups")))

    private fun measured(name: String, h: Double = 1609.344, attrs: Map<String, String> = emptyMap()): MeasuredPoint {
        val t0 = Instant.parse("2026-10-13T17:28:00Z")
        val epochs = (0 until 3).map {
            ObservedEpoch(t0.plusSeconds(it.toLong()), 39.7392, -104.9903, h, 0.01, 0.015, 1.4, 18, FixQuality.RTK_FIXED, 1.0)
        }
        return MeasuredPoint(
            request = MeasureRequest(name, "EP", attrs, AntennaSetup(2.0), SurveyStyle.TOPO),
            epochs = epochs, latitude = 39.7392, longitude = -104.9903,
            antennaEllipsoidHeight = h, groundEllipsoidHeight = h - 2.0,
            horizontalSigma = 0.01, verticalSigma = 0.015,
            horizontalScatterRms = 0.0, verticalScatterRms = 0.0, maxHorizontalDeviation = 0.0, maxVerticalDeviation = 0.0,
            pdopMax = 1.4, satellitesMin = 18, worstFix = FixQuality.RTK_FIXED, correctionAgeMax = 1.0,
            baseStationId = "0001", restarts = 0, rejectedEpochs = 0,
        )
    }

    @Test fun storedPointSurvivesCloseAndReopen() = runBlocking {
        val s1 = openStore()
        s1.store(measured("100", attrs = mapOf("Material" to "PVC")))
        s1.putSetting("next_point_name", "101")
        s1.close()

        val s2 = openStore()
        val p = s2.point("100")!!
        assertEquals(1607.344, p.ellipsoidHeight, 1e-9)
        assertEquals("PVC", p.attributes["Material"])
        assertEquals("101", s2.setting("next_point_name"))
        val obs = s2.observations("100").single()
        assertEquals(3, obs.measured.epochs.size)
        assertEquals(SurveyStyle.TOPO, obs.measured.request.style)
        s2.close()
    }

    @Test fun duplicateNameIsRefusedThenAddedAsObservation() = runBlocking {
        val s = openStore()
        s.store(measured("100"))
        assertEquals(StoreResult.NameExists("100"), s.store(measured("100", h = 1609.4)))
        val r = s.store(measured("100", h = 1609.4), addToExisting = true) as StoreResult.Stored
        assertFalse(r.isNewPoint)
        assertEquals(2, s.point("100")!!.observationCount)
        assertEquals(1607.4, s.point("100")!!.ellipsoidHeight, 1e-9)
        s.close()
    }

    @Test fun deleteIsSoftAndFreesTheName() = runBlocking {
        val s = openStore()
        s.store(measured("100"))
        assertTrue(s.deletePoint("100", "Pole bumped"))
        assertNull(s.point("100"))
        assertTrue(s.points().first().isEmpty())
        assertEquals(1, s.observations("100").size)
        assertTrue((s.store(measured("100")) as StoreResult.Stored).isNewPoint)
        s.close()
    }

    @Test fun closeWritesABackup() = runBlocking {
        val s = openStore()
        s.store(measured("100"))
        s.close()
        val backups = File(dir, "backups").listFiles { f -> f.name.endsWith(".job") }.orEmpty()
        assertEquals(1, backups.size)
        assertTrue(backups[0].length() > 0)
    }

    @Test fun keyedPointsShareTheNameSpaceAndSurviveReopen() = runBlocking {
        val s = openStore()
        s.store(measured("100"))
        val cs = "v1|SPCS83_COLORADO_CENTRAL|US_SURVEY_FOOT|"
        assertEquals(StoreResult.NameExists("100"), s.storeKeyed(KeyedCoordinate("100", 1.0, 2.0, null, cs)))
        assertTrue((s.storeKeyed(KeyedCoordinate("CP1", 1_700_000.0, 3_100_000.0, 5280.0, cs, code = "CTRL")) as StoreResult.Stored).isNewPoint)
        assertEquals(StoreResult.NameExists("CP1"), s.store(measured("CP1")))
        s.storeCheck(measured("CP1", h = 1609.4))
        s.close()

        val again = openStore()
        assertEquals(setOf("100", "CP1"), again.pointNames())
        val k = again.keyedPoint("CP1")!!
        assertEquals(5280.0, k.value.elevation!!, 0.0)
        assertEquals("CTRL", k.value.code)
        assertEquals(listOf(ObservationRole.CHECK), again.observations("CP1").map { it.role })
        assertEquals(1, again.point("100")!!.observationCount)
        assertTrue(again.deletePoint("CP1", "wrong zone"))
        assertNull(again.keyedPoint("CP1"))
        again.close()
    }

    @Test fun editsRecomputeWithoutTouchingTheObservation() = runBlocking {
        val s = openStore()
        s.store(measured("100", h = 1609.344))
        assertTrue(s.editPoint("100", PointEdit(code = "IP", attributes = mapOf("Set" to "rebar"), antennaHeightMeters = 1.8), "rod was 1.8"))
        s.close()
        val again = openStore()
        val p = again.point("100")!!
        assertEquals("IP", p.code)
        assertEquals(mapOf("Set" to "rebar"), p.attributes)
        assertEquals(1609.344 - 1.8, p.ellipsoidHeight, 1e-9)
        assertEquals(1.8, p.antennaHeightMeters!!, 0.0)
        assertEquals("EP", again.observations("100").single().measured.request.code)
        again.close()
    }
}
