// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.survey

import kotlinx.coroutines.flow.Flow
import java.time.Instant

public data class JobInfo(
    public val id: String,
    public val name: String,
    public val createdAt: Instant,
    public val notes: String = "",
)

public enum class PointSource { GNSS, KEYED, IMPORTED, COMPUTED }

/**
 * A point as the crew sees it: one name, one current coordinate. Its coordinate comes from its
 * current observation; earlier observations are kept, never overwritten.
 */
public data class SurveyPoint(
    public val name: String,
    public val code: String,
    public val attributes: Map<String, String>,
    public val latitude: Double,
    public val longitude: Double,
    /** At the mark, after the antenna height was applied. */
    public val ellipsoidHeight: Double,
    public val horizontalSigma: Double?,
    public val verticalSigma: Double?,
    public val observationCount: Int,
    public val lastObservedAt: Instant,
    public val source: PointSource,
    /** Antenna height (mark to ARP) in force for the current observation, after any edit. */
    public val antennaHeightMeters: Double? = null,
)

/**
 * A correction to a measured point. Null fields are left as they are. The raw observation is
 * never rewritten: the edit is recorded with its reason and the position is recomputed from it
 * (a new antenna height moves the ground height by the difference).
 */
public data class PointEdit(
    public val code: String? = null,
    public val attributes: Map<String, String>? = null,
    public val antennaHeightMeters: Double? = null,
) {
    init {
        require(antennaHeightMeters == null || antennaHeightMeters in 0.0..100.0) { "Antenna height must be between 0 and 100 m" }
    }
}

public data class StoredObservation(
    public val id: String,
    public val pointName: String,
    public val storedAt: Instant,
    public val measured: MeasuredPoint,
    public val role: ObservationRole = ObservationRole.NORMAL,
)

public sealed interface StoreResult {
    public data class Stored(
        public val observationId: String,
        public val pointName: String,
        public val isNewPoint: Boolean,
    ) : StoreResult

    /** The name is in use; ask the crew whether to add this as another observation. */
    public data class NameExists(public val pointName: String) : StoreResult
}

/**
 * One open job. Implementations must make [store] atomic and durable: when it returns
 * [StoreResult.Stored], the observation, its epochs and the point update are on disk.
 * Only then may the UI confirm the shot.
 *
 * Nothing is ever hard-deleted. [deletePoint] hides a point and records why.
 */
public interface JobStore {
    public val job: JobInfo

    /** Live, non-deleted GNSS points, newest first. */
    public fun points(): Flow<List<SurveyPoint>>

    public suspend fun point(name: String): SurveyPoint?

    /** Live keyed, computed and imported points, newest first. */
    public fun keyedPoints(): Flow<List<StoredKeyed>>

    public suspend fun keyedPoint(name: String): StoredKeyed?

    /** Names of all live points, measured and keyed (one name space). */
    public suspend fun pointNames(): Set<String>

    /**
     * Stores a GNSS measurement. A name already used by a keyed point is reported as
     * [StoreResult.NameExists]; adding an observation to a keyed point is refused.
     */
    public suspend fun store(measured: MeasuredPoint, addToExisting: Boolean = false): StoreResult

    /**
     * Stores a keyed point. With [replace], a keyed point of the same name gets this as its new
     * value (the old one stays on record); a measured point is never replaced by a keyed one.
     */
    public suspend fun storeKeyed(point: KeyedCoordinate, replace: Boolean = false): StoreResult

    /**
     * Stores a check shot on an existing point (measured or keyed). The point's position does
     * not change. Returns the observation id.
     */
    public suspend fun storeCheck(measured: MeasuredPoint): String

    /** Every observation of [pointName], including check shots, oldest first. */
    public suspend fun observations(pointName: String): List<StoredObservation>

    /**
     * Corrects a measured point's code, attributes or antenna height ([PointEdit]); for a keyed
     * point, its code and attributes (coordinates are changed with [storeKeyed] and replace).
     * Adding a new observation to the point later clears the edit. Returns false if there is no
     * live point with that name.
     */
    public suspend fun editPoint(name: String, edit: PointEdit, reason: String): Boolean

    /** Soft delete of a measured or keyed point. Returns false if there was no live point with that name. */
    public suspend fun deletePoint(name: String, reason: String): Boolean

    /** Small per-job settings that must survive a crash (next point name, pole height, style). */
    public suspend fun setting(key: String): String?
    public suspend fun putSetting(key: String, value: String)

    public suspend fun close()
}

public interface JobLibrary {
    public fun jobs(): Flow<List<JobInfo>>
    public suspend fun create(name: String): JobInfo
    public suspend fun open(id: String): JobStore
}

public object JobSettings {
    public const val NEXT_POINT_NAME: String = "next_point_name"
    public const val ANTENNA_HEIGHT_M: String = "antenna_height_m"
    public const val STYLE: String = "style"
    public const val LAST_CODE: String = "last_code"
    public const val COORDINATE_SYSTEM: String = "coordinate_system"
    public const val FEATURE_LIBRARY: String = "feature_library"
    public const val LAST_ATTRIBUTES: String = "last_attributes"
}
