// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: GPL-3.0-or-later

package org.opensurvey.data.job

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface JobDao {

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertMeta(meta: JobMetaEntity)

    @Query("SELECT * FROM job_meta WHERE `key` = 'job'")
    suspend fun meta(): JobMetaEntity?

    // Observations and epochs: insert only (ABORT on any conflict, never replace).
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertObservation(o: ObservationEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertEpochs(e: List<EpochEntity>)

    @Query("SELECT * FROM observation WHERE pointName = :name ORDER BY storedAtMillis")
    suspend fun observationsFor(name: String): List<ObservationEntity>

    @Query("SELECT * FROM epoch WHERE observationId = :observationId ORDER BY idx")
    suspend fun epochsFor(observationId: String): List<EpochEntity>

    @Query("SELECT * FROM point WHERE name = :name")
    suspend fun pointEntity(name: String): PointEntity?

    @Upsert
    suspend fun upsertPoint(p: PointEntity)

    @Insert
    suspend fun insertHistory(h: PointHistoryEntity)

    @Query("SELECT name FROM point WHERE deleted = 0")
    suspend fun liveNames(): List<String>

    @Query(POINT_ROWS + " WHERE p.deleted = 0 ORDER BY o.storedAtMillis DESC")
    fun livePoints(): Flow<List<PointRow>>

    @Query(POINT_ROWS + " WHERE p.deleted = 0 AND p.name = :name")
    suspend fun livePoint(name: String): PointRow?

    @Query("SELECT value FROM setting WHERE `key` = :key")
    suspend fun setting(key: String): String?

    @Upsert
    suspend fun putSetting(s: SettingEntity)

    @Query("SELECT COUNT(*) FROM observation")
    suspend fun observationCount(): Int

    companion object {
        const val POINT_ROWS = """
            SELECT p.name AS name, o.code AS code, o.attributesJson AS attributesJson,
                   o.latitude AS latitude, o.longitude AS longitude,
                   o.groundEllipsoidHeight AS groundEllipsoidHeight,
                   o.horizontalSigma AS horizontalSigma, o.verticalSigma AS verticalSigma,
                   (SELECT COUNT(*) FROM observation c WHERE c.pointName = p.name) AS observationCount,
                   o.storedAtMillis AS storedAtMillis, p.source AS source
            FROM point p JOIN observation o ON o.id = p.currentObservationId"""
    }
}
