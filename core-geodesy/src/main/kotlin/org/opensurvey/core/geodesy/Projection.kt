// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.geodesy

/** Parameters of a supported projection method. Angles in degrees, lengths in metres. */
public sealed interface ProjectionParams

public data class TransverseMercatorParams(
    public val lat0: Double,
    public val lon0: Double,
    public val k0: Double,
    public val falseEasting: Double,
    public val falseNorthing: Double,
) : ProjectionParams

/** Lambert Conformal Conic with two standard parallels (equal parallels give the 1SP case). */
public data class LambertConformalParams(
    public val lat0: Double,
    public val lon0: Double,
    public val stdParallel1: Double,
    public val stdParallel2: Double,
    public val falseEasting: Double,
    public val falseNorthing: Double,
) : ProjectionParams

/** A named projected coordinate system on an ellipsoid. Output is always metres. */
public data class ProjectionDef(
    public val id: String,
    public val name: String,
    public val epsg: Int?,
    public val ellipsoid: Ellipsoid,
    public val params: ProjectionParams,
    public val areaOfUse: GeoBounds?,
) {
    public fun create(): Projection = when (params) {
        is TransverseMercatorParams -> TransverseMercator(ellipsoid, params)
        is LambertConformalParams -> LambertConformalConic(ellipsoid, params)
    }
}

/** Forward and inverse mapping between geodetic coordinates and a grid. */
public interface Projection {
    public fun forward(latDeg: Double, lonDeg: Double): GridPoint
    public fun inverse(easting: Double, northing: Double): GeoPoint
    public fun factors(latDeg: Double, lonDeg: Double): ProjectionFactors
}

/** Normalises a longitude difference in radians to [−π, π]. */
internal fun normalizeRad(x: Double): Double {
    var v = Math.IEEEremainder(x, 2 * Math.PI)
    if (v < -Math.PI) v += 2 * Math.PI
    if (v > Math.PI) v -= 2 * Math.PI
    return v
}
