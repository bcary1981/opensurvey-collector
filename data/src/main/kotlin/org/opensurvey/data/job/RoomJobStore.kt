// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: GPL-3.0-or-later

package org.opensurvey.data.job

import android.util.Log
import androidx.room.withTransaction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.opensurvey.core.survey.JobInfo
import org.opensurvey.core.survey.JobStore
import org.opensurvey.core.survey.MeasuredPoint
import org.opensurvey.core.survey.PointSource
import org.opensurvey.core.survey.StoreResult
import org.opensurvey.core.survey.StoredObservation
import org.opensurvey.core.survey.SurveyPoint
import java.io.File
import java.time.Clock
import java.time.Instant
import java.util.UUID

/**
 * [JobStore] on one job file. [store] returns only after the transaction has committed with
 * synchronous=FULL, so a confirmed shot survives a crash or a dead battery.
 */
class RoomJobStore internal constructor(
    private val db: JobDatabase,
    override val job: JobInfo,
    private val file: File,
    private val backups: JobBackups,
    private val clock: Clock = Clock.systemUTC(),
    /** Snapshot the job file every this many stored observations. */
    private val backupEvery: Int = 10,
) : JobStore {
    private val dao = db.dao()
    private val writeLock = Mutex()
    private var storesSinceBackup = 0

    override fun points(): Flow<List<SurveyPoint>> = dao.livePoints().map { rows -> rows.map { it.toDomain() } }

    override suspend fun point(name: String): SurveyPoint? = dao.livePoint(name)?.toDomain()

    override suspend fun pointNames(): Set<String> = dao.liveNames().toSet()

    override suspend fun store(measured: MeasuredPoint, addToExisting: Boolean): StoreResult = writeLock.withLock {
        val name = measured.request.pointName.trim()
        val now = clock.millis()
        val result = db.withTransaction {
            val existing = dao.pointEntity(name)
            val live = existing != null && !existing.deleted
            if (live && !addToExisting) return@withTransaction StoreResult.NameExists(name)

            val obsId = UUID.randomUUID().toString()
            dao.insertObservation(measured.toEntity(obsId, now))
            dao.insertEpochs(measured.epochs.mapIndexed { i, e -> e.toEntity(obsId, i) })
            dao.upsertPoint(
                PointEntity(
                    name = name,
                    currentObservationId = obsId,
                    deleted = false,
                    source = PointSource.GNSS.name,
                    createdAtMillis = if (live) existing!!.createdAtMillis else now,
                    updatedAtMillis = now,
                ),
            )
            val action = when {
                existing == null -> "create"
                existing.deleted -> "recreate"
                else -> "add_observation"
            }
            dao.insertHistory(PointHistoryEntity(pointName = name, action = action, observationId = obsId, reason = null, atMillis = now))
            StoreResult.Stored(obsId, name, isNewPoint = !live)
        }
        if (result is StoreResult.Stored && ++storesSinceBackup >= backupEvery) {
            storesSinceBackup = 0
            snapshot()
        }
        result
    }

    override suspend fun observations(pointName: String): List<StoredObservation> =
        dao.observationsFor(pointName).map { o ->
            val epochs = dao.epochsFor(o.id).map { it.toDomain() }
            StoredObservation(o.id, o.pointName, Instant.ofEpochMilli(o.storedAtMillis), o.toDomain(epochs))
        }

    override suspend fun deletePoint(name: String, reason: String): Boolean = writeLock.withLock {
        db.withTransaction {
            val p = dao.pointEntity(name)?.takeIf { !it.deleted } ?: return@withTransaction false
            val now = clock.millis()
            dao.upsertPoint(p.copy(deleted = true, updatedAtMillis = now))
            dao.insertHistory(PointHistoryEntity(pointName = name, action = "delete", observationId = null, reason = reason, atMillis = now))
            true
        }
    }

    override suspend fun setting(key: String): String? = dao.setting(key)

    override suspend fun putSetting(key: String, value: String) = writeLock.withLock {
        dao.putSetting(SettingEntity(key, value))
    }

    override suspend fun close() = writeLock.withLock {
        snapshot()
        db.close()
    }

    /** Copies the job file (and its WAL) to the rolling backup folder. Never throws. */
    private suspend fun snapshot() = withContext(Dispatchers.IO) {
        try {
            db.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(FULL)").use { it.moveToFirst() }
            backups.copy(job, file)
        } catch (e: Exception) {
            Log.w("RoomJobStore", "Backup of ${job.name} failed: ${e.message}")
        }
    }
}
