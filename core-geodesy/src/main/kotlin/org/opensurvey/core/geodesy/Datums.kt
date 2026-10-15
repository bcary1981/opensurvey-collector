// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.geodesy

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/** Earth-centred, Earth-fixed coordinates in metres. */
public data class Ecef(public val x: Double, public val y: Double, public val z: Double)

public data class GeodeticHeight(public val latitude: Double, public val longitude: Double, public val height: Double)

public object Geocentric {
    public fun toEcef(latDeg: Double, lonDeg: Double, h: Double, e: Ellipsoid = Ellipsoid.GRS80): Ecef {
        val lat = Math.toRadians(latDeg)
        val lon = Math.toRadians(lonDeg)
        val n = e.primeVerticalRadius(lat)
        return Ecef((n + h) * cos(lat) * cos(lon), (n + h) * cos(lat) * sin(lon), (n * (1 - e.e2) + h) * sin(lat))
    }

    /** Iterative inverse; converges to well under a micrometre in a few rounds anywhere near the surface. */
    public fun toGeodetic(p: Ecef, e: Ellipsoid = Ellipsoid.GRS80): GeodeticHeight {
        val lon = atan2(p.y, p.x)
        val r = hypot(p.x, p.y)
        var lat = atan2(p.z, r * (1 - e.e2))
        var h = 0.0
        repeat(8) {
            val n = e.primeVerticalRadius(lat)
            h = r / cos(lat) - n
            lat = atan2(p.z, r * (1 - e.e2 * n / (n + h)))
        }
        val n = e.primeVerticalRadius(lat)
        h = if (kotlin.math.abs(lat) < Math.toRadians(80.0)) r / cos(lat) - n else p.z / sin(lat) - n * (1 - e.e2)
        return GeodeticHeight(Math.toDegrees(lat), Math.toDegrees(lon), h)
    }
}

/**
 * A time-dependent 14-parameter Helmert transformation in the position-vector convention
 * (EPSG method 1053): X' = T + (1 + s)·R·X, with each parameter p(t) = p + ṗ·(t − t0).
 * Translations in metres, rotations in milliarcseconds, scale in parts per billion.
 * A plain 7-parameter transformation is the same with zero rates.
 */
public data class Helmert(
    public val name: String,
    public val tx: Double, public val ty: Double, public val tz: Double,
    public val rx: Double, public val ry: Double, public val rz: Double,
    public val scalePpb: Double,
    public val dtx: Double = 0.0, public val dty: Double = 0.0, public val dtz: Double = 0.0,
    public val drx: Double = 0.0, public val dry: Double = 0.0, public val drz: Double = 0.0,
    public val dScalePpb: Double = 0.0,
    public val referenceEpoch: Double = 2010.0,
) {
    private val masToRad = Math.PI / (180.0 * 3600.0 * 1000.0)

    public fun forward(p: Ecef, epoch: Double): Ecef {
        val dt = epoch - referenceEpoch
        val t = doubleArrayOf(tx + dtx * dt, ty + dty * dt, tz + dtz * dt)
        val r1 = (rx + drx * dt) * masToRad
        val r2 = (ry + dry * dt) * masToRad
        val r3 = (rz + drz * dt) * masToRad
        val m = 1 + (scalePpb + dScalePpb * dt) * 1e-9
        // Small-angle position-vector rotation matrix.
        return Ecef(
            t[0] + m * (p.x - r3 * p.y + r2 * p.z),
            t[1] + m * (r3 * p.x + p.y - r1 * p.z),
            t[2] + m * (-r2 * p.x + r1 * p.y + p.z),
        )
    }

    /** Inverse by iteration (the forward map is nearly the identity), exact to well below a micrometre. */
    public fun inverse(q: Ecef, epoch: Double): Ecef {
        var p = q
        repeat(4) {
            val f = forward(p, epoch)
            p = Ecef(p.x + (q.x - f.x), p.y + (q.y - f.y), p.z + (q.z - f.z))
        }
        return p
    }

    /** Geodetic in, geodetic out, both on GRS80. */
    public fun forwardGeodetic(latDeg: Double, lonDeg: Double, h: Double, epoch: Double): GeodeticHeight =
        Geocentric.toGeodetic(forward(Geocentric.toEcef(latDeg, lonDeg, h), epoch))

    public fun inverseGeodetic(latDeg: Double, lonDeg: Double, h: Double, epoch: Double): GeodeticHeight =
        Geocentric.toGeodetic(inverse(Geocentric.toEcef(latDeg, lonDeg, h), epoch))

    public companion object {
        /**
         * ITRF2014 → NAD83(2011) / NAD83(CSRS)v7, the parameters adopted jointly by NGS and NRCan
         * (EPSG:8265, position-vector convention, epoch 2010.0). Positions from PPP/RTX services
         * or ITRF-based networks become NAD83 with these; ITRF2020 differs from ITRF2014 by a few
         * millimetres.
         */
        public val ITRF2014_TO_NAD83_2011: Helmert = Helmert(
            name = "ITRF2014 → NAD83(2011)",
            tx = 1.0053, ty = -1.90921, tz = -0.54157,
            rx = -26.78138, ry = 0.42027, rz = -10.93206,
            scalePpb = 0.36891,
            dtx = 0.00079, dty = -0.0006, dtz = -0.00144,
            drx = -0.06667, dry = 0.75744, drz = 0.05133,
            dScalePpb = -0.07201,
            referenceEpoch = 2010.0,
        )
    }
}
