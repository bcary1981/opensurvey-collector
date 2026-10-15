// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: GPL-3.0-or-later

package org.opensurvey.data.job

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class RoomJobLibraryTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val jobsDir = File(context.getExternalFilesDir(null) ?: context.filesDir, "jobs")

    @Test fun lostIndexIsRebuiltFromJobFilesAndJunkIsLeftUntouched() = runBlocking {
        val lib = RoomJobLibrary(context)
        val job = lib.create("Rebuild test ${System.nanoTime()}")
        lib.close(job.id)

        val junk = File(jobsDir, "not-a-job-${System.nanoTime()}.job")
        val junkBytes = ByteArray(4096) { (it * 31).toByte() }
        junk.writeBytes(junkBytes)
        File(jobsDir, "index.json").delete()

        try {
            val fresh = RoomJobLibrary(context)
            assertTrue(fresh.jobs().first().none { it.id == job.id })
            fresh.refresh()
            val listed = fresh.jobs().first()
            assertEquals(job.name, listed.single { it.id == job.id }.name)
            assertTrue(listed.none { it.id == junk.nameWithoutExtension })
            assertArrayEquals(junkBytes, junk.readBytes())
            assertTrue(File(jobsDir, "index.json").exists())
        } finally {
            junk.delete()
        }
    }

    @Test fun deletedJobFileDropsOutOfTheList() = runBlocking {
        val lib = RoomJobLibrary(context)
        val job = lib.create("Drop test ${System.nanoTime()}")
        lib.close(job.id)
        lib.fileFor(job.id).delete()
        File(lib.fileFor(job.id).path + "-wal").delete()
        File(lib.fileFor(job.id).path + "-shm").delete()
        lib.refresh()
        assertTrue(lib.jobs().first().none { it.id == job.id })
    }
}
