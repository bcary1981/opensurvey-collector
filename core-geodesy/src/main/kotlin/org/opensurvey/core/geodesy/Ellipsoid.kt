// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.geodesy

import kotlin.math.sin
import kotlin.math.sqrt

/** A reference ellipsoid. [a] semi-major axis in metres, [inverseFlattening] 1/f. */
public data class Ellipsoid(public val name: String, public val a: Double, public val inverseFlattening: Double) {
    public val f: Double get() = 1.0 / inverseFlattening
    /** First eccentricity squared. */
    public val e2: Double get() = f * (2 - f)
    public val e: Double get() = sqrt(e2)
    /** Third flattening n = f / (2 − f). */
    public val n: Double get() = f / (2 - f)
    public val b: Double get() = a * (1 - f)

    /** Radius of curvature in the prime vertical at [latRad]. */
    public fun primeVerticalRadius(latRad: Double): Double = a / sqrt(1 - e2 * sin(latRad) * sin(latRad))

    /** Radius of curvature in the meridian at [latRad]. */
    public fun meridianRadius(latRad: Double): Double {
        val s = sin(latRad)
        return a * (1 - e2) / Math.pow(1 - e2 * s * s, 1.5)
    }

    /** Gaussian mean radius √(MN) at [latRad]: the radius used for elevation factors. */
    public fun gaussianRadius(latRad: Double): Double = sqrt(meridianRadius(latRad) * primeVerticalRadius(latRad))

    public companion object {
        /** NAD83 and ITRF frames. */
        public val GRS80: Ellipsoid = Ellipsoid("GRS 1980", 6378137.0, 298.257222101)
        public val WGS84: Ellipsoid = Ellipsoid("WGS 84", 6378137.0, 298.257223563)
    }
}

/** Geographic bounding box in degrees (west/east may cross the antimeridian when west > east). */
public data class GeoBounds(public val west: Double, public val south: Double, public val east: Double, public val north: Double) {
    public fun contains(lat: Double, lon: Double): Boolean {
        if (lat < south || lat > north) return false
        return if (west <= east) lon in west..east else lon >= west || lon <= east
    }
}

/** Latitude and longitude in degrees. */
public data class GeoPoint(public val latitude: Double, public val longitude: Double)

/** Projected coordinates in metres. */
public data class GridPoint(public val easting: Double, public val northing: Double)

/**
 * Point scale factor and meridian convergence of a projection at a point.
 * [convergenceDeg] is positive east of the central meridian in the northern hemisphere, so
 * geodetic azimuth = grid azimuth + convergence.
 */
public data class ProjectionFactors(public val scale: Double, public val convergenceDeg: Double)
