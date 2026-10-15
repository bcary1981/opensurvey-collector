// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: GPL-3.0-or-later

package org.opensurvey.data.job

import android.content.Context
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.opensurvey.core.survey.JobInfo
import org.opensurvey.core.survey.JobLibrary
import org.opensurvey.core.survey.JobStore
import java.io.File
import java.io.FileOutputStream
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.UUID

/**
 * Jobs on disk:
 *   <root>/jobs/<id>.job          one SQLite file per job
 *   <root>/jobs/index.json        names and dates for the job list (rebuildable from the files)
 *   <root>/backups/<name>-<time>.job   rolling snapshots
 *
 * The root is the app's external files directory, so jobs can be pulled over USB.
 */
class RoomJobLibrary(
    context: Context,
    private val clock: Clock = Clock.systemUTC(),
    private val appVersion: String = "0.1",
) : JobLibrary {
    private val app = context.applicationContext
    private val root = app.getExternalFilesDir(null) ?: app.filesDir
    private val jobsDir = File(root, "jobs").apply { mkdirs() }
    private val indexFile = File(jobsDir, "index.json")
    private val backups = JobBackups(File(root, "backups"))
    private val lock = Mutex()
    private val open = HashMap<String, RoomJobStore>()
    private val list = MutableStateFlow(readIndex())

    override fun jobs(): Flow<List<JobInfo>> = list.asStateFlow()

    /**
     * Reconciles the job list with the files on disk: drops entries whose file is gone and adds
     * job files that aren't listed (copied in over USB, or after the index was lost or damaged),
     * reading each one's name from inside the file. Safe to call at any time.
     */
    suspend fun refresh(): Unit = lock.withLock {
        withContext(Dispatchers.IO) {
            val known = list.value.associateBy { it.id }
            val found = jobsDir.listFiles { f -> f.isFile && f.name.endsWith(".job") }.orEmpty().mapNotNull { f ->
                val id = f.name.removeSuffix(".job")
                known[id] ?: readMeta(f, id)
            }.sortedByDescending { it.createdAt }
            if (found != list.value) {
                writeIndex(found)
                list.value = found
            }
        }
    }

    /**
     * Reads a job file's name and date from a temporary copy, so an unknown or damaged file is
     * never modified (Android's default handler deletes databases it considers corrupt).
     */
    private fun readMeta(file: File, id: String): JobInfo? {
        val tmpDir = File(app.cacheDir, "job-probe").apply { mkdirs() }
        val tmp = File(tmpDir, "$id.db")
        return try {
            file.copyTo(tmp, overwrite = true)
            File(file.path + "-wal").takeIf { it.exists() }?.copyTo(File(tmp.path + "-wal"), overwrite = true)
            val db = SQLiteDatabase.openDatabase(tmp.path, null, SQLiteDatabase.OPEN_READWRITE, DatabaseErrorHandler { })
            db.use {
                it.rawQuery("SELECT name, createdAtMillis, notes FROM job_meta WHERE `key` = 'job'", null).use { c ->
                    if (!c.moveToFirst()) null
                    else JobInfo(id, c.getString(0), Instant.ofEpochMilli(c.getLong(1)), c.getString(2).orEmpty())
                }
            }
        } catch (e: Exception) {
            Log.w("RoomJobLibrary", "Skipping ${file.name}: not a readable job file (${e.javaClass.simpleName})")
            null
        } finally {
            tmpDir.listFiles()?.forEach { it.delete() }
        }
    }

    override suspend fun create(name: String): JobInfo = lock.withLock {
        require(name.isNotBlank()) { "Job name is required" }
        val info = JobInfo(UUID.randomUUID().toString(), name.trim(), clock.instant())
        withContext(Dispatchers.IO) {
            val db = JobDatabase.open(app, fileFor(info.id))
            db.dao().insertMeta(JobMetaEntity(jobId = info.id, name = info.name, createdAtMillis = info.createdAt.toEpochMilli(), notes = "", createdBy = "OpenSurvey $appVersion"))
            open[info.id] = RoomJobStore(db, info, fileFor(info.id), backups, clock)
            val updated = listOf(info) + list.value
            writeIndex(updated)
            list.value = updated
        }
        info
    }

    override suspend fun open(id: String): JobStore = lock.withLock {
        open[id]?.let { return@withLock it }
        val info = list.value.firstOrNull { it.id == id } ?: throw NoSuchElementException("No job $id")
        val file = fileFor(id)
        if (!file.exists()) throw NoSuchElementException("Job file missing: ${file.name}")
        val store = withContext(Dispatchers.IO) { RoomJobStore(JobDatabase.open(app, file), info, file, backups, clock) }
        open[id] = store
        store
    }

    /** Closes an open job (writes a backup snapshot first). */
    suspend fun close(id: String) = lock.withLock {
        open.remove(id)?.close()
    }

    fun fileFor(id: String): File = File(jobsDir, "$id.job")

    private fun readIndex(): List<JobInfo> = runCatching {
        val arr = JSONArray(indexFile.readText())
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            JobInfo(o.getString("id"), o.getString("name"), Instant.ofEpochMilli(o.getLong("createdAt")), o.optString("notes"))
        }
    }.getOrDefault(emptyList())

    /** Write to a temp file, fsync, then rename: the index is never half-written. */
    private fun writeIndex(jobs: List<JobInfo>) {
        val arr = JSONArray()
        jobs.forEach { arr.put(JSONObject().put("id", it.id).put("name", it.name).put("createdAt", it.createdAt.toEpochMilli()).put("notes", it.notes)) }
        val tmp = File(jobsDir, "index.json.tmp")
        FileOutputStream(tmp).use { out ->
            out.write(arr.toString(2).toByteArray())
            out.fd.sync()
        }
        if (!tmp.renameTo(indexFile)) throw java.io.IOException("Could not update the job index")
    }
}

/** Rolling copies of job files. Keeps the newest [keep] per job. */
class JobBackups(private val dir: File, private val keep: Int = 10) {
    private val stamp = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC)

    fun copy(job: JobInfo, file: File) {
        dir.mkdirs()
        val safeName = job.name.replace(Regex("[^A-Za-z0-9._-]+"), "_").take(40)
        val base = "$safeName-${job.id.take(8)}-${stamp.format(Instant.now())}"
        file.copyTo(File(dir, "$base.job"), overwrite = true)
        val wal = File(file.path + "-wal")
        if (wal.exists() && wal.length() > 0) wal.copyTo(File(dir, "$base.job-wal"), overwrite = true)
        prune(job)
    }

    private fun prune(job: JobInfo) {
        val mine = dir.listFiles { f -> f.name.contains("-${job.id.take(8)}-") && f.name.endsWith(".job") }
            ?.sortedBy { it.name } ?: return
        mine.dropLast(keep).forEach { old ->
            old.delete()
            File(old.path + "-wal").delete()
        }
    }
}
