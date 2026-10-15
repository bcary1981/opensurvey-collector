// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.survey

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Clock
import java.util.UUID

/**
 * Reference [JobStore] held in memory. Defines the expected behaviour for the Room
 * implementation and backs tests and UI previews. Not durable.
 */
public class InMemoryJobStore(
    override val job: JobInfo,
    private val clock: Clock = Clock.systemUTC(),
) : JobStore {
    private data class PointRow(
        val name: String,
        val currentObservationId: String,
        val deleted: Boolean,
        val source: PointSource,
        val edit: PointEdit? = null,
    )

    private val mutex = Mutex()
    private val observationsById = LinkedHashMap<String, StoredObservation>()
    private val rows = MutableStateFlow<Map<String, PointRow>>(emptyMap())
    private val keyedById = LinkedHashMap<String, StoredKeyed>()
    /** Keyed point name to (current keyed id, deleted). */
    private val keyedRows = MutableStateFlow<Map<String, Pair<String, Boolean>>>(emptyMap())
    private val settings = HashMap<String, String>()

    /** Deleted points with their reason, for the audit trail. */
    public val deletions: MutableList<Pair<String, String>> = mutableListOf()

    override fun points(): Flow<List<SurveyPoint>> = rows.asStateFlow().map { snapshot ->
        snapshot.values.filter { !it.deleted }.map { toPoint(it) }.sortedByDescending { it.lastObservedAt }
    }

    override suspend fun point(name: String): SurveyPoint? = mutex.withLock {
        rows.value[name]?.takeIf { !it.deleted }?.let(::toPoint)
    }

    override fun keyedPoints(): Flow<List<StoredKeyed>> = keyedRows.asStateFlow().map { snapshot ->
        snapshot.values.filter { !it.second }.map { keyedById.getValue(it.first) }.sortedByDescending { it.storedAt }
    }

    override suspend fun keyedPoint(name: String): StoredKeyed? = mutex.withLock { liveKeyed(name.trim()) }

    private fun liveKeyed(name: String): StoredKeyed? =
        keyedRows.value[name]?.takeIf { !it.second }?.let { keyedById.getValue(it.first) }

    override suspend fun pointNames(): Set<String> = mutex.withLock {
        rows.value.values.filter { !it.deleted }.map { it.name }.toSet() +
            keyedRows.value.filter { !it.value.second }.keys
    }

    override suspend fun store(measured: MeasuredPoint, addToExisting: Boolean): StoreResult = mutex.withLock {
        val name = measured.request.pointName.trim()
        if (liveKeyed(name) != null) {
            check(!addToExisting) { "$name is a keyed point: store the measurement under another name" }
            return@withLock StoreResult.NameExists(name)
        }
        val existing = rows.value[name]?.takeIf { !it.deleted }
        if (existing != null && !addToExisting) return@withLock StoreResult.NameExists(name)

        val obs = StoredObservation(UUID.randomUUID().toString(), name, clock.instant(), measured)
        observationsById[obs.id] = obs
        rows.value = rows.value + (name to PointRow(name, obs.id, deleted = false, source = PointSource.GNSS))
        StoreResult.Stored(obs.id, name, isNewPoint = existing == null)
    }

    override suspend fun storeKeyed(point: KeyedCoordinate, replace: Boolean): StoreResult = mutex.withLock {
        val name = point.name.trim()
        val v = point.copy(name = name)
        val measured = rows.value[name]?.takeIf { !it.deleted }
        val keyed = liveKeyed(name)
        if (measured != null || (keyed != null && !replace)) return@withLock StoreResult.NameExists(name)
        val k = StoredKeyed(UUID.randomUUID().toString(), clock.instant(), v)
        keyedById[k.id] = k
        keyedRows.value = keyedRows.value + (name to (k.id to false))
        StoreResult.Stored(k.id, name, isNewPoint = keyed == null)
    }

    override suspend fun storeCheck(measured: MeasuredPoint): String = mutex.withLock {
        val name = measured.request.pointName.trim()
        check(rows.value[name]?.deleted == false || liveKeyed(name) != null) { "There is no point $name to check" }
        val obs = StoredObservation(UUID.randomUUID().toString(), name, clock.instant(), measured, ObservationRole.CHECK)
        observationsById[obs.id] = obs
        obs.id
    }

    override suspend fun observations(pointName: String): List<StoredObservation> = mutex.withLock {
        observationsById.values.filter { it.pointName == pointName }
    }

    override suspend fun editPoint(name: String, edit: PointEdit, reason: String): Boolean = mutex.withLock {
        val row = rows.value[name]?.takeIf { !it.deleted }
        if (row != null) {
            val old = row.edit ?: PointEdit()
            val merged = PointEdit(
                edit.code ?: old.code,
                edit.attributes ?: old.attributes,
                edit.antennaHeightMeters ?: old.antennaHeightMeters,
            )
            rows.value = rows.value + (name to row.copy(edit = merged))
            return@withLock true
        }
        val k = liveKeyed(name) ?: return@withLock false
        val v = k.value.copy(code = edit.code ?: k.value.code, attributes = edit.attributes ?: k.value.attributes)
        val n = StoredKeyed(UUID.randomUUID().toString(), clock.instant(), v)
        keyedById[n.id] = n
        keyedRows.value = keyedRows.value + (name to (n.id to false))
        true
    }

    override suspend fun deletePoint(name: String, reason: String): Boolean = mutex.withLock {
        val row = rows.value[name]?.takeIf { !it.deleted }
        if (row != null) {
            rows.value = rows.value + (name to row.copy(deleted = true))
        } else {
            val k = keyedRows.value[name]?.takeIf { !it.second } ?: return@withLock false
            keyedRows.value = keyedRows.value + (name to (k.first to true))
        }
        deletions += name to reason
        true
    }

    override suspend fun setting(key: String): String? = mutex.withLock { settings[key] }

    override suspend fun putSetting(key: String, value: String): Unit = mutex.withLock { settings[key] = value }

    override suspend fun close() {}

    private fun toPoint(row: PointRow): SurveyPoint {
        val obs = observationsById.getValue(row.currentObservationId)
        val m = obs.measured
        val e = row.edit
        val antenna = e?.antennaHeightMeters ?: m.request.antenna.heightToArpMeters
        return SurveyPoint(
            name = row.name,
            code = e?.code ?: m.request.code,
            attributes = e?.attributes ?: m.request.attributes,
            latitude = m.latitude,
            longitude = m.longitude,
            ellipsoidHeight = if (e?.antennaHeightMeters == null) m.groundEllipsoidHeight
            else m.antennaEllipsoidHeight - m.request.antenna.phaseCenterOffsetMeters - antenna,
            antennaHeightMeters = antenna,
            horizontalSigma = m.horizontalSigma,
            verticalSigma = m.verticalSigma,
            observationCount = observationsById.values.count { it.pointName == row.name && it.role == ObservationRole.NORMAL },
            lastObservedAt = obs.storedAt,
            source = row.source,
        )
    }
}

public class InMemoryJobLibrary(private val clock: Clock = Clock.systemUTC()) : JobLibrary {
    private val stores = LinkedHashMap<String, InMemoryJobStore>()
    private val list = MutableStateFlow<List<JobInfo>>(emptyList())

    override fun jobs(): Flow<List<JobInfo>> = list.asStateFlow()

    override suspend fun create(name: String): JobInfo {
        require(name.isNotBlank()) { "Job name is required" }
        val info = JobInfo(UUID.randomUUID().toString(), name.trim(), clock.instant())
        stores[info.id] = InMemoryJobStore(info, clock)
        list.value = listOf(info) + list.value
        return info
    }

    override suspend fun open(id: String): JobStore = stores[id] ?: throw NoSuchElementException("No job $id")
}
