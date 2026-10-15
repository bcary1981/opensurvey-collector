// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.geodesy

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Lambert Conformal Conic on the ellipsoid, closed-form (J. P. Snyder, "Map Projections:
 * A Working Manual", USGS Professional Paper 1395, 1987, §15). Exact apart from the
 * iterative inverse latitude, which converges to 1e-14 rad.
 */
public class LambertConformalConic(
    private val ellipsoid: Ellipsoid,
    private val p: LambertConformalParams,
) : Projection {
    private val a = ellipsoid.a
    private val e = ellipsoid.e
    private val lon0 = Math.toRadians(p.lon0)
    private val nCone: Double
    private val bigF: Double
    private val rho0: Double

    init {
        val phi1 = Math.toRadians(p.stdParallel1)
        val phi2 = Math.toRadians(p.stdParallel2)
        val m1 = m(phi1); val m2 = m(phi2)
        val t1 = t(phi1); val t2 = t(phi2)
        nCone = if (abs(phi1 - phi2) < 1e-12) sin(phi1) else (ln(m1) - ln(m2)) / (ln(t1) - ln(t2))
        bigF = m1 / (nCone * t1.pow(nCone))
        rho0 = a * bigF * t(Math.toRadians(p.lat0)).pow(nCone)
    }

    override fun forward(latDeg: Double, lonDeg: Double): GridPoint {
        val rho = a * bigF * t(Math.toRadians(latDeg)).pow(nCone)
        val theta = nCone * normalizeRad(Math.toRadians(lonDeg) - lon0)
        return GridPoint(
            easting = p.falseEasting + rho * sin(theta),
            northing = p.falseNorthing + rho0 - rho * cos(theta),
        )
    }

    override fun inverse(easting: Double, northing: Double): GeoPoint {
        val dx = easting - p.falseEasting
        val dy = rho0 - (northing - p.falseNorthing)
        val sgn = sign(nCone)
        val rho = sgn * sqrt(dx * dx + dy * dy)
        val theta = atan2(sgn * dx, sgn * dy)
        val tP = (rho / (a * bigF)).pow(1 / nCone)
        var phi = PI / 2 - 2 * atan(tP)
        repeat(15) {
            val es = e * sin(phi)
            val next = PI / 2 - 2 * atan(tP * ((1 - es) / (1 + es)).pow(e / 2))
            if (abs(next - phi) < 1e-14) return GeoPoint(Math.toDegrees(next), Math.toDegrees(normalizeRad(theta / nCone + lon0)))
            phi = next
        }
        return GeoPoint(Math.toDegrees(phi), Math.toDegrees(normalizeRad(theta / nCone + lon0)))
    }

    override fun factors(latDeg: Double, lonDeg: Double): ProjectionFactors {
        val phi = Math.toRadians(latDeg)
        val rho = a * bigF * t(phi).pow(nCone)
        val k = rho * nCone / (a * m(phi))
        val gamma = nCone * normalizeRad(Math.toRadians(lonDeg) - lon0)
        return ProjectionFactors(k, Math.toDegrees(gamma))
    }

    private fun m(phi: Double): Double = cos(phi) / sqrt(1 - e * e * sin(phi) * sin(phi))

    private fun t(phi: Double): Double {
        val es = e * sin(phi)
        return tan(PI / 4 - phi / 2) / ((1 - es) / (1 + es)).pow(e / 2)
    }
}
