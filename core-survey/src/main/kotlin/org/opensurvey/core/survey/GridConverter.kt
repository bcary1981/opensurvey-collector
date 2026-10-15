// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.survey

import org.opensurvey.core.geodesy.GeoidGrid
import org.opensurvey.core.geodesy.Helmert
import org.opensurvey.core.geodesy.LambertConformalParams
import org.opensurvey.core.geodesy.Projection
import org.opensurvey.core.geodesy.ProjectionCatalog
import org.opensurvey.core.geodesy.ProjectionDef
import org.opensurvey.core.geodesy.SiteCalibration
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
    /** Site calibration from projected grid to the local grid, in the job unit; null for none. */
    public val calibration: CalibrationParams? = null,
    /** The datum the receiver's positions are in, and so whether they are transformed first. */
    public val receiverDatum: ReceiverDatum = ReceiverDatum.AS_IS,
) {
    public fun encode(): String =
        listOf(VERSION, projectionId, unit.name, geoidId.orEmpty(), calibration?.encode().orEmpty(), receiverDatum.name).joinToString("|")

    /** Same projection, unit and geoid, ignoring any calibration. */
    public val base: CoordinateSystem get() = copy(calibration = null)

    public companion object {
        private const val VERSION = "v3"

        /** Reads v3 and the earlier v2 (no datum) and v1 (no calibration). Junk gives null. */
        public fun decode(s: String?): CoordinateSystem? {
            val f = s?.split('|') ?: return null
            val ok = (f.size == 4 && f[0] == "v1") || (f.size == 5 && f[0] == "v2") || (f.size == 6 && f[0] == VERSION)
            if (!ok) return null
            val unit = runCatching { LengthUnit.valueOf(f[2]) }.getOrNull() ?: return null
            if (ProjectionCatalog.find(f[1]) == null) return null
            val cal = if (f.size >= 5 && f[4].isNotBlank()) CalibrationParams.decode(f[4]) ?: return null else null
            val datum = if (f.size == 6) runCatching { ReceiverDatum.valueOf(f[5]) }.getOrNull() ?: return null else ReceiverDatum.AS_IS
            return CoordinateSystem(f[1], unit, f[3].ifBlank { null }, cal, datum)
        }
    }
}

/** What the receiver's positions are referenced to. */
public enum class ReceiverDatum(public val label: String, internal val helmert: Helmert?) {
    /** Already in the job's datum, e.g. NAD83(2011) from a state RTK network. */
    AS_IS("As received (e.g. NAD83 from an RTK network)", null),
    /** ITRF2014 (or ITRF2020, within millimetres) at the epoch of observation, from PPP/RTX or a global network. */
    ITRF2014("ITRF2014/2020 → NAD83(2011)", Helmert.ITRF2014_TO_NAD83_2011),
}

/** Decimal year of an instant, the epoch used by time-dependent transformations. */
public fun decimalYear(t: java.time.Instant): Double {
    val d = t.atZone(java.time.ZoneOffset.UTC)
    val start = java.time.ZonedDateTime.of(d.year, 1, 1, 0, 0, 0, 0, java.time.ZoneOffset.UTC)
    val next = start.plusYears(1)
    return d.year + java.time.Duration.between(start, d).seconds.toDouble() / java.time.Duration.between(start, next).seconds
}

/**
 * The parameters of a solved site calibration, kept with the coordinate system. All values are
 * in the job unit: horizontal is a similarity about the centroids, vertical an inclined plane
 * (see [SiteCalibration]).
 */
public data class CalibrationParams(
    public val a: Double,
    public val b: Double,
    public val measuredCentroidE: Double,
    public val measuredCentroidN: Double,
    public val localCentroidE: Double,
    public val localCentroidN: Double,
    public val verticalShift: Double,
    public val slopeNorth: Double,
    public val slopeEast: Double,
    public val horizontalPoints: Int,
    public val verticalPoints: Int,
) {
    public val hasVertical: Boolean get() = verticalPoints > 0

    public fun toSiteCalibration(): SiteCalibration = SiteCalibration(
        a, b, measuredCentroidE, measuredCentroidN, localCentroidE, localCentroidN,
        verticalShift, slopeNorth, slopeEast, emptyList(), horizontalPoints, verticalPoints,
    )

    public fun encode(): String = listOf(
        a, b, measuredCentroidE, measuredCentroidN, localCentroidE, localCentroidN, verticalShift, slopeNorth, slopeEast,
    ).joinToString(",") { it.toString() } + ",$horizontalPoints,$verticalPoints"

    public companion object {
        public fun of(c: SiteCalibration): CalibrationParams = CalibrationParams(
            c.a, c.b, c.measuredCentroidE, c.measuredCentroidN, c.localCentroidE, c.localCentroidN,
            c.verticalShift, c.slopeNorth, c.slopeEast, c.horizontalPointCount, c.verticalPointCount,
        )

        public fun decode(s: String): CalibrationParams? {
            val f = s.split(',')
            if (f.size != 11) return null
            val d = f.take(9).map { it.toDoubleOrNull() ?: return null }
            if (d.any { !it.isFinite() }) return null
            val h = f[9].toIntOrNull() ?: return null
            val v = f[10].toIntOrNull() ?: return null
            return CalibrationParams(d[0], d[1], d[2], d[3], d[4], d[5], d[6], d[7], d[8], h, v)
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
    private val calibration: SiteCalibration? = system.calibration?.toSiteCalibration()

    public val hasGeoid: Boolean get() = geoid != null
    public val isCalibrated: Boolean get() = calibration != null

    /** The same system without its calibration: the projected grid a calibration is solved from. */
    public fun withoutCalibration(): GridConverter = if (calibration == null) this else GridConverter(system.base, geoid)

    /** The same system and geoid with [params] as its calibration (null removes it). */
    public fun withCalibration(params: CalibrationParams?): GridConverter = GridConverter(system.copy(calibration = params), geoid)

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

    /**
     * Receiver position to grid. [epoch] (decimal year) is the time of observation for a
     * time-dependent receiver datum; it defaults to now.
     */
    public fun convert(latitude: Double, longitude: Double, ellipsoidHeight: Double, epoch: Double? = null): GridCoordinate {
        val t = system.receiverDatum.helmert?.forwardGeodetic(latitude, longitude, ellipsoidHeight, epoch ?: decimalYear(java.time.Instant.now()))
        return convertInDatum(t?.latitude ?: latitude, t?.longitude ?: longitude, t?.height ?: ellipsoidHeight)
    }

    private fun convertInDatum(latitude: Double, longitude: Double, ellipsoidHeight: Double): GridCoordinate {
        val g = projection.forward(latitude, longitude)
        val ortho = geoid?.orthometricHeight(latitude, longitude, ellipsoidHeight)
        val u = system.unit
        val n = u.fromMeters(g.northing - falseOriginM.second) + falseOrigin.second
        val e = u.fromMeters(g.easting - falseOriginM.first) + falseOrigin.first
        val h = u.fromMeters(ortho ?: ellipsoidHeight)
        val type = if (ortho != null) HeightType.ORTHOMETRIC else HeightType.ELLIPSOIDAL
        val cal = calibration ?: return GridCoordinate(n, e, h, type)
        val local = cal.toLocal(e, n)
        val vertical = system.calibration!!.hasVertical
        return GridCoordinate(
            northing = local.northing,
            easting = local.easting,
            elevation = if (vertical) cal.toLocalHeight(e, n, h) else h,
            // A vertical calibration turns either height into local elevations.
            heightType = if (vertical) HeightType.ORTHOMETRIC else type,
        )
    }

    public fun convert(p: SurveyPoint): GridCoordinate = convert(p.latitude, p.longitude, p.ellipsoidHeight, decimalYear(p.lastObservedAt))

    /**
     * Grid to geodetic, the inverse of [convert]. [elevation] is taken as orthometric when the
     * geoid covers the point (ellipsoid height = elevation + geoid height); without a geoid, or
     * outside it, it is taken as an ellipsoid height, matching what [convert] reports there.
     */
    public fun toGeodetic(northing: Double, easting: Double, elevation: Double?): GeodeticPosition {
        var gn = northing
        var ge = easting
        var z = elevation
        calibration?.let { cal ->
            val p = cal.toGrid(easting, northing)
            gn = p.northing
            ge = p.easting
            if (z != null && system.calibration!!.hasVertical) z -= cal.toLocalHeight(ge, gn, 0.0)
        }
        val (nM, eM) = toProjectionMeters(gn, ge)
        val g = projection.inverse(eM, nM)
        val n = geoid?.geoidHeight(g.latitude, g.longitude)
        val hM = z?.let { system.unit.toMeters(it) }
        val ellH = hM?.let { if (n != null) it + n else it }
        // Back into the receiver's datum, so keyed points sit with measured ones.
        val back = system.receiverDatum.helmert?.inverseGeodetic(g.latitude, g.longitude, ellH ?: 0.0, decimalYear(java.time.Instant.now()))
        return GeodeticPosition(
            latitude = back?.latitude ?: g.latitude,
            longitude = back?.longitude ?: g.longitude,
            ellipsoidHeight = if (ellH == null) null else back?.height ?: ellH,
            heightType = if (n != null) HeightType.ORTHOMETRIC else HeightType.ELLIPSOIDAL,
        )
    }

    /** Job-unit projected grid (before calibration) to the projection's own metric grid (northing, easting). */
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
     * With a calibration on either side only the unit is converted.
     */
    public fun fromOtherUnit(from: CoordinateSystem, northing: Double, easting: Double, elevation: Double?): GridValues? {
        if (from.projectionId != system.projectionId) return null
        // Keyed values are local grid as entered: a calibration added or changed later doesn't move them.
        if (from.unit == system.unit) return GridValues(northing, easting, elevation)
        if (from.calibration != null || system.calibration != null) {
            val k = from.unit.metersPerUnit / system.unit.metersPerUnit
            return GridValues(northing * k, easting * k, elevation?.let { it * k })
        }
        val other = GridConverter(from, null)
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
