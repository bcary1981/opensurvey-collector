// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.geodesy

import kotlin.math.floor

public object Utm {
    /** UTM zone [zone] (1–60) in the given hemisphere on [ellipsoid]. */
    public fun zone(zone: Int, north: Boolean, ellipsoid: Ellipsoid = Ellipsoid.GRS80): ProjectionDef {
        require(zone in 1..60) { "UTM zone must be 1–60" }
        val cm = -183.0 + 6 * zone
        val datum = if (ellipsoid == Ellipsoid.WGS84) "WGS84" else "GRS80"
        val epsg = when {
            ellipsoid == Ellipsoid.WGS84 && north -> 32600 + zone
            ellipsoid == Ellipsoid.WGS84 -> 32700 + zone
            north && zone in 1..23 -> 26900 + zone // NAD83 / UTM zone nN
            else -> null
        }
        return ProjectionDef(
            id = "UTM_${datum}_$zone${if (north) "N" else "S"}",
            name = "UTM zone $zone${if (north) "N" else "S"} ($datum)",
            epsg = epsg,
            ellipsoid = ellipsoid,
            params = TransverseMercatorParams(0.0, cm, 0.9996, 500000.0, if (north) 0.0 else 10_000_000.0),
            areaOfUse = GeoBounds(cm - 3, if (north) 0.0 else -80.0, cm + 3, if (north) 84.0 else 0.0),
        )
    }

    /** Standard zone number for a longitude (no Norway/Svalbard exceptions). */
    public fun zoneFor(lonDeg: Double): Int = (floor((lonDeg + 180) / 6).toInt() % 60) + 1
}

/** All built-in projected systems, looked up by id. */
public object ProjectionCatalog {
    private val byId: Map<String, ProjectionDef> by lazy { Spcs83.zones.associateBy { it.id } }

    public fun find(id: String): ProjectionDef? {
        byId[id]?.let { return it }
        custom(id)?.let { return it }
        val m = Regex("^UTM_(WGS84|GRS80)_(\\d{1,2})([NS])$").matchEntire(id) ?: return null
        val (datum, zone, hemi) = m.destructured
        if (zone.toInt() !in 1..60) return null
        return Utm.zone(zone.toInt(), hemi == "N", if (datum == "WGS84") Ellipsoid.WGS84 else Ellipsoid.GRS80)
    }

    /**
     * A projection defined by its parameters (GRS80, metres, degrees), for low-distortion
     * projections, county systems and national grids not in the catalog:
     * - `TM:lat0,lon0,k0,falseEasting,falseNorthing`
     * - `LCC:lat0,lon0,stdParallel1,stdParallel2,falseEasting,falseNorthing`
     */
    public fun custom(id: String): ProjectionDef? {
        val kind = id.substringBefore(':')
        val v = id.substringAfter(':', "").split(',').map { it.trim().toDoubleOrNull() ?: return null }
        if (v.any { !it.isFinite() }) return null
        return when {
            kind == "TM" && v.size == 5 && v[2] in 0.5..1.5 && v[0] in -90.0..90.0 && v[1] in -180.0..180.0 -> ProjectionDef(
                id, "Transverse Mercator (lat₀ ${v[0]}, lon₀ ${v[1]}, k₀ ${v[2]})", null, Ellipsoid.GRS80,
                TransverseMercatorParams(v[0], v[1], v[2], v[3], v[4]), null,
            )
            kind == "LCC" && v.size == 6 && v[0] in -90.0..90.0 && v[1] in -180.0..180.0 && v[2] in -89.0..89.0 && v[3] in -89.0..89.0 && v[2] + v[3] != 0.0 -> ProjectionDef(
                id, "Lambert Conformal Conic (lat₀ ${v[0]}, lon₀ ${v[1]}, φ₁ ${v[2]}, φ₂ ${v[3]})", null, Ellipsoid.GRS80,
                LambertConformalParams(v[0], v[1], v[2], v[3], v[4], v[5]), null,
            )
            else -> null
        }
    }

    /** State Plane zones whose area of use contains the point, for a "suggest zone" prompt. */
    public fun spcsZonesAt(lat: Double, lon: Double): List<ProjectionDef> =
        Spcs83.zones.filter { it.areaOfUse?.contains(lat, lon) == true }
}

public object ScaleFactors {
    /**
     * Elevation factor R / (R + h), with R the Gaussian mean radius at the latitude and
     * [ellipsoidHeight] in metres.
     */
    public fun elevationFactor(latDeg: Double, ellipsoidHeight: Double, ellipsoid: Ellipsoid = Ellipsoid.GRS80): Double {
        val r = ellipsoid.gaussianRadius(Math.toRadians(latDeg))
        return r / (r + ellipsoidHeight)
    }

    /** Combined (grid × elevation) factor: grid distance = ground distance × combined factor. */
    public fun combinedFactor(projection: Projection, latDeg: Double, lonDeg: Double, ellipsoidHeight: Double, ellipsoid: Ellipsoid = Ellipsoid.GRS80): Double =
        projection.factors(latDeg, lonDeg).scale * elevationFactor(latDeg, ellipsoidHeight, ellipsoid)
}
