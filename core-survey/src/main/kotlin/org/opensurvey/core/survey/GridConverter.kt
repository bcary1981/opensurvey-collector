// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.survey

import org.opensurvey.core.geodesy.GeoidGrid
import org.opensurvey.core.geodesy.LambertConformalParams
import org.opensurvey.core.geodesy.Projection
import org.opensurvey.core.geodesy.ProjectionCatalog
import org.opensurvey.core.geodesy.ProjectionDef
import org.opensurvey.core.geodesy.Spcs83Feet
import org.opensurvey.core.geodesy.TransverseMercatorParams

/**
 * A job's coordinate system: which projection, which length unit, and which geoid model
 * turns ellipsoid heights into elevations. Stored as one job setting.
 */
public data class CoordinateSystem(
    /** A [ProjectionCatalog] id, e.g. "SPCS83_COLORADO_CENTRAL" or "UTM_GRS80_13N". */
    public val projectionId: String,
    public val unit: LengthUnit,
    /** File name of an imported geoid grid, or null to report ellipsoid heights. */
    public val geoidId: String? = null,
) {
    public fun encode(): String = listOf(VERSION, projectionId, unit.name, geoidId.orEmpty()).joinToString("|")

    public companion object {
        private const val VERSION = "v1"

        public fun decode(s: String?): CoordinateSystem? {
            val f = s?.split('|') ?: return null
            if (f.size != 4 || f[0] != VERSION) return null
            val unit = runCatching { LengthUnit.valueOf(f[2]) }.getOrNull() ?: return null
            if (ProjectionCatalog.find(f[1]) == null) return null
            return CoordinateSystem(f[1], unit, f[3].ifBlank { null })
        }
    }
}

public enum class HeightType(public val label: String) {
    /** Elevation above the geoid (orthometric), the normal survey elevation. */
    ORTHOMETRIC("Elevation"),
    /** No geoid model available here: the value is the ellipsoid height. */
    ELLIPSOIDAL("Ellipsoid height"),
}

/** Grid coordinates in the job's unit. */
public data class GridCoordinate(
    public val northing: Double,
    public val easting: Double,
    public val elevation: Double,
    public val heightType: HeightType,
)

/**
 * Converts stored geodetic positions to the job's grid. Elevations are orthometric when the
 * geoid grid covers the point; otherwise the ellipsoid height is returned and flagged, never
 * silently mixed in.
 */
public class GridConverter(
    public val system: CoordinateSystem,
    private val geoid: GeoidGrid?,
) {
    public val projectionDef: ProjectionDef = ProjectionCatalog.find(system.projectionId)
        ?: throw IllegalArgumentException("Unknown projection ${system.projectionId}")
    private val projection: Projection = projectionDef.create()

    public val hasGeoid: Boolean get() = geoid != null

    /**
     * False origin in the job unit. NGS defines SPCS 83 in metres with rounded false origins
     * (Colorado 914 401.8289 m, North Carolina 609 601.22 m), while the foot versions of the
     * zones that CAD and office software use (EPSG) define them as exact round feet
     * (3 000 000 and 2 000 000 sft). When the zone has a foot definition in the job's unit it
     * is used, so exported coordinates match those programs; otherwise metres are converted.
     */
    private val falseOriginM: Pair<Double, Double>
    private val falseOrigin: Pair<Double, Double>

    /** EPSG code of the CRS the output matches exactly, for export metadata. */
    public val outputEpsg: Int?

    init {
        val (fe, fn) = when (val p = projectionDef.params) {
            is TransverseMercatorParams -> p.falseEasting to p.falseNorthing
            is LambertConformalParams -> p.falseEasting to p.falseNorthing
        }
        falseOriginM = fe to fn
        val feet = Spcs83Feet.origins[system.projectionId]?.get(system.unit.name)
        falseOrigin = if (feet != null) feet.falseEasting to feet.falseNorthing
        else system.unit.fromMeters(fe) to system.unit.fromMeters(fn)
        outputEpsg = when {
            feet != null -> feet.epsg
            system.unit == LengthUnit.METER -> projectionDef.epsg
            else -> null
        }
    }

    public fun convert(latitude: Double, longitude: Double, ellipsoidHeight: Double): GridCoordinate {
        val g = projection.forward(latitude, longitude)
        val ortho = geoid?.orthometricHeight(latitude, longitude, ellipsoidHeight)
        val u = system.unit
        return GridCoordinate(
            northing = u.fromMeters(g.northing - falseOriginM.second) + falseOrigin.second,
            easting = u.fromMeters(g.easting - falseOriginM.first) + falseOrigin.first,
            elevation = u.fromMeters(ortho ?: ellipsoidHeight),
            heightType = if (ortho != null) HeightType.ORTHOMETRIC else HeightType.ELLIPSOIDAL,
        )
    }

    public fun convert(p: SurveyPoint): GridCoordinate = convert(p.latitude, p.longitude, p.ellipsoidHeight)

    /**
     * Grid to geodetic, the inverse of [convert]. [elevation] is taken as orthometric when the
     * geoid covers the point (ellipsoid height = elevation + geoid height); without a geoid, or
     * outside it, it is taken as an ellipsoid height, matching what [convert] reports there.
     */
    public fun toGeodetic(northing: Double, easting: Double, elevation: Double?): GeodeticPosition {
        val (nM, eM) = toProjectionMeters(northing, easting)
        val g = projection.inverse(eM, nM)
        val n = geoid?.geoidHeight(g.latitude, g.longitude)
        val hM = elevation?.let { system.unit.toMeters(it) }
        return GeodeticPosition(
            latitude = g.latitude,
            longitude = g.longitude,
            ellipsoidHeight = hM?.let { if (n != null) it + n else it },
            heightType = if (n != null) HeightType.ORTHOMETRIC else HeightType.ELLIPSOIDAL,
        )
    }

    /** Job-unit grid to the projection's own metric grid (northing, easting). */
    public fun toProjectionMeters(northing: Double, easting: Double): Pair<Double, Double> {
        val u = system.unit
        return (u.toMeters(northing - falseOrigin.second) + falseOriginM.second) to
            (u.toMeters(easting - falseOrigin.first) + falseOriginM.first)
    }

    /** The projection's metric grid to the job unit (northing, easting). */
    public fun fromProjectionMeters(northingM: Double, eastingM: Double): Pair<Double, Double> {
        val u = system.unit
        return (u.fromMeters(northingM - falseOriginM.second) + falseOrigin.second) to
            (u.fromMeters(eastingM - falseOriginM.first) + falseOrigin.first)
    }

    /**
     * Re-expresses a grid coordinate entered under [from] in this job's system. Works when both
     * use the same projection (only the unit or its false origin differs); null otherwise.
     */
    public fun fromOtherUnit(from: CoordinateSystem, northing: Double, easting: Double, elevation: Double?): GridValues? {
        if (from.projectionId != system.projectionId) return null
        val other = if (from == system) this else GridConverter(from, null)
        val (nM, eM) = other.toProjectionMeters(northing, easting)
        val (n, e) = fromProjectionMeters(nM, eM)
        val z = elevation?.let { system.unit.fromMeters(from.unit.toMeters(it)) }
        return GridValues(n, e, z)
    }
}

/** Grid values as entered or computed; elevation may be unknown. */
public data class GridValues(public val northing: Double, public val easting: Double, public val elevation: Double?)

/** A geodetic position computed from grid. [ellipsoidHeight] is null when no elevation was given. */
public data class GeodeticPosition(
    public val latitude: Double,
    public val longitude: Double,
    public val ellipsoidHeight: Double?,
    /** How the given elevation was interpreted. */
    public val heightType: HeightType,
)
