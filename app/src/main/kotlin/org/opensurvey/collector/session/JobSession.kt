// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: GPL-3.0-or-later

package org.opensurvey.collector.session

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import org.opensurvey.core.codes.FeatureLibrary
import org.opensurvey.core.cogo.Coord
import org.opensurvey.core.nmea.FixQuality
import org.opensurvey.core.nmea.GnssState
import org.opensurvey.core.survey.AntennaSetup
import org.opensurvey.core.survey.CoordinateSystem
import org.opensurvey.core.survey.GridConverter
import org.opensurvey.core.survey.HeightType
import org.opensurvey.core.survey.JobPoint
import org.opensurvey.core.survey.JobPoints
import org.opensurvey.core.survey.JobStore
import org.opensurvey.core.survey.KeyedCoordinate
import org.opensurvey.core.survey.PointSource
import org.opensurvey.core.survey.StoreResult
import org.opensurvey.platform.gnss.GnssHub

/** Where the rod tip is now, in the job's grid. */
data class Rover(
    val northing: Double,
    val easting: Double,
    /** Elevation (or ellipsoid height without a geoid) of the rod tip. */
    val elevation: Double,
    val heightType: HeightType,
    val fix: FixQuality,
    val horizontalSigma: Double?,
    val verticalSigma: Double?,
    val latitude: Double,
    val longitude: Double,
) {
    val coord: Coord get() = Coord(northing, easting, elevation)
}

/**
 * The open job, shared by every screen: its store, coordinate system, feature library, the
 * antenna in use, and every point (measured and keyed) in grid. One per app process.
 */
@OptIn(ExperimentalCoroutinesApi::class)
object JobSession {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val store = MutableStateFlow<JobStore?>(null)
    val coordinateSystem = MutableStateFlow<CoordinateSystem?>(null)
    val converter = MutableStateFlow<GridConverter?>(null)
    val library = MutableStateFlow<FeatureLibrary?>(null)
    val antenna = MutableStateFlow(AntennaSetup.TWO_METER_POLE)

    /** Next free point name, shared so Measure and Stakeout don't hand out the same name. */
    val nextPointName = MutableStateFlow("1")

    /** Alignments and surfaces imported into the open job. */
    val design = MutableStateFlow(Design())

    /** A point picked on the map or in a list to stake next. */
    val stakeTarget = MutableStateFlow<String?>(null)

    /** Every live point, measured and keyed, newest first, with grid in the job unit. */
    val points: StateFlow<List<JobPoint>> = combine(
        store.flatMapLatest { it?.points() ?: flowOf(emptyList()) },
        store.flatMapLatest { it?.keyedPoints() ?: flowOf(emptyList()) },
        converter,
    ) { measured, keyed, conv -> JobPoints.combine(measured, keyed, conv) }
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** The rod tip in grid, or null without a position or coordinate system. */
    fun rover(s: GnssState, conv: GridConverter?, antenna: AntennaSetup): Rover? {
        val lat = s.latitude ?: return null
        val lon = s.longitude ?: return null
        val h = s.ellipsoidHeight ?: return null
        if (s.fixQuality == FixQuality.INVALID || conv == null) return null
        val g = conv.convert(lat, lon, antenna.groundHeight(h))
        return Rover(g.northing, g.easting, g.elevation, g.heightType, s.fixQuality, s.horizontalSigma, s.sigmaHeight, lat, lon)
    }

    val rover: Flow<Rover?> = combine(GnssHub.gnss, converter, antenna) { s, c, a -> rover(s, c, a) }

    /**
     * Stores a keyed or computed point in the job's grid. The geodetic position is worked out
     * now (when the coordinate system allows) so the point can still be placed later.
     */
    suspend fun storeKeyed(
        name: String,
        n: Double,
        e: Double,
        z: Double?,
        code: String,
        source: PointSource,
        note: String,
        replace: Boolean = false,
        attributes: Map<String, String> = emptyMap(),
    ): StoreResult {
        val s = checkNotNull(store.value) { "Open a job first" }
        val conv = converter.value
        val geo = conv?.toGeodetic(n, e, z)
        return s.storeKeyed(
            KeyedCoordinate(
                name = name.trim(), northing = n, easting = e, elevation = z,
                coordinateSystem = conv?.system?.encode().orEmpty(),
                code = code.trim(), attributes = attributes, source = source, note = note,
                latitude = geo?.latitude, longitude = geo?.longitude, ellipsoidHeight = geo?.ellipsoidHeight,
            ),
            replace,
        )
    }

    /** Finds a point by name, exact match first, then ignoring case. */
    fun find(points: List<JobPoint>, name: String): JobPoint? {
        val t = name.trim()
        if (t.isEmpty()) return null
        return points.firstOrNull { it.name == t } ?: points.firstOrNull { it.name.equals(t, ignoreCase = true) }
    }
}
