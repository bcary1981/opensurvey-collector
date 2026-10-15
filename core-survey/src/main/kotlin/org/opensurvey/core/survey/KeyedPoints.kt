// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.survey

import java.time.Instant

/**
 * A point that wasn't measured by GNSS: typed in, computed by COGO, or imported from a design
 * file. It is stored in grid, exactly as entered, because that is what the plans say. The
 * geodetic position worked out at entry is kept too, so the point can still be placed if the
 * job's coordinate system is later changed to a different projection.
 */
public data class KeyedCoordinate(
    public val name: String,
    public val northing: Double,
    public val easting: Double,
    public val elevation: Double?,
    /** The coordinate system the values are in ([CoordinateSystem.encode]), or "" for none. */
    public val coordinateSystem: String,
    public val code: String = "",
    public val attributes: Map<String, String> = emptyMap(),
    public val source: PointSource = PointSource.KEYED,
    /** How it was made, e.g. "Intersection 12-14 x 15-16", for the record. */
    public val note: String = "",
    public val latitude: Double? = null,
    public val longitude: Double? = null,
    public val ellipsoidHeight: Double? = null,
) {
    init {
        require(name.isNotBlank()) { "Point name is required" }
        require(name.trim().length <= 32) { "Point names are limited to 32 characters" }
        require(northing.isFinite() && easting.isFinite()) { "Northing and easting must be numbers" }
        require(elevation?.isFinite() != false) { "Elevation must be a number" }
        require(source != PointSource.GNSS) { "Keyed points can't have GNSS as their source" }
    }
}

public data class StoredKeyed(
    public val id: String,
    public val storedAt: Instant,
    public val value: KeyedCoordinate,
) {
    public val name: String get() = value.name
}

public enum class ObservationRole {
    /** Defines (or re-defines) the point's position. */
    NORMAL,
    /** Measured only to check an existing point; never changes its position. */
    CHECK,
}

/**
 * Any point in the job, measured or not, with grid coordinates in the job's unit where they
 * can be worked out and a geodetic position where it is known.
 */
public data class JobPoint(
    public val name: String,
    public val code: String,
    public val attributes: Map<String, String>,
    public val source: PointSource,
    public val northing: Double?,
    public val easting: Double?,
    public val elevation: Double?,
    /** Null for GNSS points without a geoid and for keyed points entered without elevation. */
    public val heightType: HeightType?,
    public val latitude: Double?,
    public val longitude: Double?,
    public val ellipsoidHeight: Double?,
    public val horizontalSigma: Double?,
    public val verticalSigma: Double?,
    public val observationCount: Int,
    public val storedAt: Instant,
    public val note: String = "",
    /** Measured points: the antenna height in force. */
    public val antennaHeightMeters: Double? = null,
) {
    public val hasGrid: Boolean get() = northing != null && easting != null
}

public object JobPoints {
    /**
     * Merges measured and keyed points into one list, newest first. Keyed points keep their
     * entered grid values when they were entered in this job's projection (converted only for a
     * unit change); otherwise they are re-projected from the geodetic position kept with them.
     */
    public fun combine(survey: List<SurveyPoint>, keyed: List<StoredKeyed>, converter: GridConverter?): List<JobPoint> {
        val out = ArrayList<JobPoint>(survey.size + keyed.size)
        for (p in survey) {
            val g = converter?.convert(p)
            out += JobPoint(
                name = p.name, code = p.code, attributes = p.attributes, source = p.source,
                northing = g?.northing, easting = g?.easting, elevation = g?.elevation, heightType = g?.heightType,
                latitude = p.latitude, longitude = p.longitude, ellipsoidHeight = p.ellipsoidHeight,
                horizontalSigma = p.horizontalSigma, verticalSigma = p.verticalSigma,
                observationCount = p.observationCount, storedAt = p.lastObservedAt,
                antennaHeightMeters = p.antennaHeightMeters,
            )
        }
        for (k in keyed) out += keyedToJobPoint(k, converter)
        return out.sortedByDescending { it.storedAt }
    }

    public fun keyedToJobPoint(k: StoredKeyed, converter: GridConverter?): JobPoint {
        val v = k.value
        val entered = CoordinateSystem.decode(v.coordinateSystem)
        var grid: GridValues? = null
        var geo: GeodeticPosition? = null
        when {
            converter == null -> grid = GridValues(v.northing, v.easting, v.elevation)
            entered == null -> grid = GridValues(v.northing, v.easting, v.elevation)
            else -> {
                grid = converter.fromOtherUnit(entered, v.northing, v.easting, v.elevation)
                if (grid == null && v.latitude != null && v.longitude != null) {
                    val g = converter.convert(v.latitude, v.longitude, v.ellipsoidHeight ?: 0.0)
                    grid = GridValues(g.northing, g.easting, if (v.ellipsoidHeight != null) g.elevation else null)
                }
            }
        }
        // Placed from the grid through today's system (calibration and geoid included), falling
        // back to the position worked out when the point was entered.
        geo = if (converter != null && grid != null) converter.toGeodetic(grid.northing, grid.easting, grid.elevation)
        else if (v.latitude != null && v.longitude != null) GeodeticPosition(v.latitude, v.longitude, v.ellipsoidHeight, HeightType.ELLIPSOIDAL)
        else null
        return JobPoint(
            name = v.name, code = v.code, attributes = v.attributes, source = v.source,
            northing = grid?.northing, easting = grid?.easting, elevation = grid?.elevation,
            heightType = if (grid?.elevation != null) HeightType.ORTHOMETRIC else null,
            latitude = geo?.latitude, longitude = geo?.longitude, ellipsoidHeight = geo?.ellipsoidHeight,
            horizontalSigma = null, verticalSigma = null, observationCount = 0,
            storedAt = k.storedAt, note = v.note,
        )
    }
}

/** Differences of a check shot from the point it checks, "measured minus stored", job unit. */
public data class CheckDeltas(
    public val dNorth: Double,
    public val dEast: Double,
    public val dElevation: Double?,
) {
    public val horizontal: Double get() = kotlin.math.hypot(dNorth, dEast)

    public companion object {
        public fun of(stored: JobPoint, measured: GridCoordinate): CheckDeltas? {
            if (!stored.hasGrid) return null
            return CheckDeltas(
                measured.northing - stored.northing!!,
                measured.easting - stored.easting!!,
                stored.elevation?.let { measured.elevation - it },
            )
        }
    }
}
