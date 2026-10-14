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

/**
 * The [JobStore] contract, run against the in-memory reference. The Room implementation
 * must pass the same behaviour (instrumented tests).
 */
class JobStoreTest {

    private fun measured(name: String, upM: Double = 0.0, code: String = "EP"): MeasuredPoint =
        (measure(request(name = name, code = code), epoch(0, upM = upM), epoch(1, upM = upM), epoch(2, upM = upM)) as MeasureProgress.Completed).point

    @Test
    fun `new point is stored and listed`() = runBlocking {
        val lib = InMemoryJobLibrary(FIXED_CLOCK)
        val job = lib.create("Pipeline 12 as-built")
        val store = lib.open(job.id)
        val r = store.store(measured("100")) as StoreResult.Stored
        assertTrue(r.isNewPoint)
        val pts = store.points().first()
        assertEquals(listOf("100"), pts.map { it.name })
        assertEquals(H - 2.0, pts[0].ellipsoidHeight, 1e-9)
        assertEquals(PointSource.GNSS, pts[0].source)
        assertEquals(listOf(job), lib.jobs().first())
    }

    @Test
    fun `duplicate name asks first, then adds an observation without losing the old one`() = runBlocking {
        val store = InMemoryJobStore(JobInfo("j", "Job", FIXED_CLOCK.instant()), FIXED_CLOCK)
        store.store(measured("100", upM = 0.0))
        assertEquals(StoreResult.NameExists("100"), store.store(measured("100", upM = 0.05)))
        assertEquals(1, store.observations("100").size)

        val r = store.store(measured("100", upM = 0.05), addToExisting = true) as StoreResult.Stored
        assertFalse(r.isNewPoint)
        val p = store.point("100")!!
        assertEquals(2, p.observationCount)
        assertEquals(H + 0.05 - 2.0, p.ellipsoidHeight, 1e-9) // current = latest observation
        assertEquals(2, store.observations("100").size)
    }

    @Test
    fun `delete hides the point, keeps its observations, and frees the name`() = runBlocking {
        val store = InMemoryJobStore(JobInfo("j", "Job", FIXED_CLOCK.instant()), FIXED_CLOCK)
        store.store(measured("100"))
        assertTrue(store.deletePoint("100", "Pole bumped"))
        assertFalse(store.deletePoint("100", "again"))
        assertNull(store.point("100"))
        assertTrue(store.points().first().isEmpty())
        assertEquals(1, store.observations("100").size)
        assertEquals(listOf("100" to "Pole bumped"), store.deletions)
        assertTrue(store.store(measured("100")) is StoreResult.Stored)
    }

    @Test
    fun `settings persist per job`() = runBlocking {
        val store = InMemoryJobStore(JobInfo("j", "Job", FIXED_CLOCK.instant()), FIXED_CLOCK)
        assertNull(store.setting(JobSettings.NEXT_POINT_NAME))
        store.putSetting(JobSettings.NEXT_POINT_NAME, "205")
        assertEquals("205", store.setting(JobSettings.NEXT_POINT_NAME))
    }

    @Test
    fun `geodetic CSV export`() = runBlocking {
        val store = InMemoryJobStore(JobInfo("j", "Job", FIXED_CLOCK.instant()), FIXED_CLOCK)
        store.store(measured("100", code = "EP,BC"))
        val csv = CsvExport.geodetic(store.points().first())
        val lines = csv.trimEnd().split("\r\n")
        assertEquals(CsvExport.GEODETIC_HEADER.joinToString(","), lines[0])
        assertTrue(lines[1].startsWith("100,39.7392000000,-104.9903000000,1607.3440,\"EP,BC\",0.0100,0.0150,1,"))
        assertEquals(2, lines.size)
    }
}
