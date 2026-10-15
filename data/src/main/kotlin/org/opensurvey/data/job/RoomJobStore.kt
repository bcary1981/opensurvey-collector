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
import org.opensurvey.core.survey.KeyedCoordinate
import org.opensurvey.core.survey.MeasuredPoint
import org.opensurvey.core.survey.ObservationRole
import org.opensurvey.core.survey.PointEdit
import org.opensurvey.core.survey.PointSource
import org.opensurvey.core.survey.StoreResult
import org.opensurvey.core.survey.StoredKeyed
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

    override fun keyedPoints(): Flow<List<StoredKeyed>> = dao.liveKeyed().map { rows -> rows.map { it.toDomain() } }

    override suspend fun keyedPoint(name: String): StoredKeyed? = dao.liveKeyedOne(name.trim())?.toDomain()

    override suspend fun pointNames(): Set<String> = dao.liveNames().toSet() + dao.liveKeyedNames()

    override suspend fun store(measured: MeasuredPoint, addToExisting: Boolean): StoreResult = writeLock.withLock {
        val name = measured.request.pointName.trim()
        val now = clock.millis()
        val result = db.withTransaction {
            if (dao.keyedPointEntity(name)?.deleted == false) {
                check(!addToExisting) { "$name is a keyed point: store the measurement under another name" }
                return@withTransaction StoreResult.NameExists(name)
            }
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

    override suspend fun storeKeyed(point: KeyedCoordinate, replace: Boolean): StoreResult = writeLock.withLock {
        val name = point.name.trim()
        val now = clock.millis()
        db.withTransaction {
            if (dao.pointEntity(name)?.deleted == false) return@withTransaction StoreResult.NameExists(name)
            val existing = dao.keyedPointEntity(name)
            val live = existing != null && !existing.deleted
            if (live && !replace) return@withTransaction StoreResult.NameExists(name)
            val id = UUID.randomUUID().toString()
            dao.insertKeyed(point.copy(name = name).toEntity(id, now))
            dao.upsertKeyedPoint(
                KeyedPointEntity(name, id, deleted = false, createdAtMillis = if (live) existing!!.createdAtMillis else now, updatedAtMillis = now),
            )
            val action = when {
                existing == null -> "create_keyed"
                existing.deleted -> "recreate_keyed"
                else -> "replace_keyed"
            }
            dao.insertHistory(PointHistoryEntity(pointName = name, action = action, observationId = id, reason = point.note.ifBlank { null }, atMillis = now))
            StoreResult.Stored(id, name, isNewPoint = !live)
        }
    }

    override suspend fun storeCheck(measured: MeasuredPoint): String = writeLock.withLock {
        val name = measured.request.pointName.trim()
        val now = clock.millis()
        db.withTransaction {
            val exists = dao.pointEntity(name)?.deleted == false || dao.keyedPointEntity(name)?.deleted == false
            check(exists) { "There is no point $name to check" }
            val obsId = UUID.randomUUID().toString()
            dao.insertObservation(measured.toEntity(obsId, now, ObservationRole.CHECK))
            dao.insertEpochs(measured.epochs.mapIndexed { i, e -> e.toEntity(obsId, i) })
            dao.insertHistory(PointHistoryEntity(pointName = name, action = "check", observationId = obsId, reason = null, atMillis = now))
            obsId
        }
    }

    override suspend fun observations(pointName: String): List<StoredObservation> =
        dao.observationsFor(pointName).map { o ->
            val epochs = dao.epochsFor(o.id).map { it.toDomain() }
            StoredObservation(o.id, o.pointName, Instant.ofEpochMilli(o.storedAtMillis), o.toDomain(epochs), o.roleOf())
        }

    override suspend fun editPoint(name: String, edit: PointEdit, reason: String): Boolean = writeLock.withLock {
        val now = clock.millis()
        db.withTransaction {
            val p = dao.pointEntity(name)?.takeIf { !it.deleted }
            if (p != null) {
                dao.upsertPoint(
                    p.copy(
                        codeOverride = edit.code ?: p.codeOverride,
                        attributesOverrideJson = edit.attributes?.toJson() ?: p.attributesOverrideJson,
                        antennaHeightOverride = edit.antennaHeightMeters ?: p.antennaHeightOverride,
                        updatedAtMillis = now,
                    ),
                )
            } else {
                val k = dao.keyedPointEntity(name)?.takeIf { !it.deleted } ?: return@withTransaction false
                val cur = dao.liveKeyedOne(name)?.toDomain() ?: return@withTransaction false
                val id = UUID.randomUUID().toString()
                val v = cur.value.copy(code = edit.code ?: cur.value.code, attributes = edit.attributes ?: cur.value.attributes)
                dao.insertKeyed(v.toEntity(id, now))
                dao.upsertKeyedPoint(k.copy(currentKeyedId = id, updatedAtMillis = now))
            }
            val what = buildList {
                edit.code?.let { add("code=$it") }
                edit.attributes?.let { add("attributes=${it.toJson()}") }
                edit.antennaHeightMeters?.let { add("antenna_m=$it") }
            }.joinToString("; ")
            dao.insertHistory(PointHistoryEntity(pointName = name, action = "edit", observationId = null, reason = "$what | $reason", atMillis = now))
            true
        }
    }

    override suspend fun deletePoint(name: String, reason: String): Boolean = writeLock.withLock {
        db.withTransaction {
            val now = clock.millis()
            val p = dao.pointEntity(name)?.takeIf { !it.deleted }
            if (p != null) {
                dao.upsertPoint(p.copy(deleted = true, updatedAtMillis = now))
            } else {
                val k = dao.keyedPointEntity(name)?.takeIf { !it.deleted } ?: return@withTransaction false
                dao.upsertKeyedPoint(k.copy(deleted = true, updatedAtMillis = now))
            }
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
