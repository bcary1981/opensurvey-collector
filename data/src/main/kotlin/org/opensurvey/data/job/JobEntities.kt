// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: GPL-3.0-or-later

package org.opensurvey.data.job

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/*
 * Schema of one job file. Rules:
 * - observation and epoch rows are append-only: never updated, never deleted.
 * - point rows point at their current observation; deleting a point only sets `deleted`.
 * - every change to a point writes a point_history row.
 * Times are UTC epoch milliseconds.
 */

@Entity(tableName = "job_meta")
data class JobMetaEntity(
    @PrimaryKey val key: String = "job",
    val jobId: String,
    val name: String,
    val createdAtMillis: Long,
    val notes: String,
    /** Which app version created the file, for support. */
    val createdBy: String,
)

@Entity(tableName = "observation", indices = [Index("pointName")])
data class ObservationEntity(
    @PrimaryKey val id: String,
    val pointName: String,
    val storedAtMillis: Long,
    val startMillis: Long,
    val endMillis: Long,
    val code: String,
    /** JSON object of attribute name to value. */
    val attributesJson: String,
    val latitude: Double,
    val longitude: Double,
    val antennaEllipsoidHeight: Double,
    val groundEllipsoidHeight: Double,
    val horizontalSigma: Double?,
    val verticalSigma: Double?,
    val horizontalScatterRms: Double,
    val verticalScatterRms: Double,
    val maxHorizontalDeviation: Double,
    val maxVerticalDeviation: Double,
    val pdopMax: Double?,
    val satellitesMin: Int?,
    /** NMEA GGA quality code. */
    val worstFix: Int,
    val correctionAgeMax: Double?,
    val baseStationId: String?,
    val restarts: Int,
    val rejectedEpochs: Int,
    val epochCount: Int,
    val antennaHeightToArp: Double,
    val phaseCenterOffset: Double,
    val antennaModel: String,
    val styleName: String,
    /** The full style as JSON, so tolerances in force are on record with each shot. */
    val styleJson: String,
)

@Entity(
    tableName = "epoch",
    primaryKeys = ["observationId", "idx"],
    foreignKeys = [
        ForeignKey(
            entity = ObservationEntity::class,
            parentColumns = ["id"],
            childColumns = ["observationId"],
            onDelete = ForeignKey.RESTRICT,
        ),
    ],
)
data class EpochEntity(
    val observationId: String,
    val idx: Int,
    val timeMillis: Long,
    val latitude: Double,
    val longitude: Double,
    val ellipsoidHeight: Double,
    val horizontalSigma: Double?,
    val verticalSigma: Double?,
    val pdop: Double?,
    val satellites: Int?,
    val fix: Int,
    val correctionAge: Double?,
)

@Entity(tableName = "point")
data class PointEntity(
    @PrimaryKey val name: String,
    val currentObservationId: String,
    val deleted: Boolean,
    val source: String,
    val createdAtMillis: Long,
    val updatedAtMillis: Long,
)

@Entity(tableName = "point_history", indices = [Index("pointName")])
data class PointHistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val pointName: String,
    /** "create", "add_observation", "delete", "recreate". */
    val action: String,
    val observationId: String?,
    val reason: String?,
    val atMillis: Long,
)

@Entity(tableName = "setting")
data class SettingEntity(
    @PrimaryKey val key: String,
    val value: String,
)

/** Row for the points list: a point joined to its current observation. */
data class PointRow(
    val name: String,
    val code: String,
    val attributesJson: String,
    val latitude: Double,
    val longitude: Double,
    @ColumnInfo(name = "groundEllipsoidHeight") val ellipsoidHeight: Double,
    val horizontalSigma: Double?,
    val verticalSigma: Double?,
    val observationCount: Int,
    val storedAtMillis: Long,
    val source: String,
)
