// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.geodesy

import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.atanh
import kotlin.math.cos
import kotlin.math.cosh
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sinh
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Transverse Mercator by the Krüger series to sixth order in n, as given by
 * C. F. F. Karney, "Transverse Mercator with an accuracy of a few nanometers",
 * J. Geodesy 85 (2011). Sub-millimetre accurate across the width of any State Plane or
 * UTM zone; the test suite checks it against PROJ.
 */
public class TransverseMercator(
    private val ellipsoid: Ellipsoid,
    private val p: TransverseMercatorParams,
) : Projection {
    private val e = ellipsoid.e
    private val e2 = ellipsoid.e2
    private val n = ellipsoid.n
    private val lon0 = Math.toRadians(p.lon0)

    /** Rectifying radius. */
    private val bigA: Double
    private val alpha: DoubleArray
    private val beta: DoubleArray
    /** Northing of the latitude of origin on the unscaled, un-offset grid. */
    private val y0: Double

    init {
        val n2 = n * n; val n3 = n2 * n; val n4 = n3 * n; val n5 = n4 * n; val n6 = n5 * n
        bigA = ellipsoid.a / (1 + n) * (1 + n2 / 4 + n4 / 64 + n6 / 256)
        alpha = doubleArrayOf(
            0.0,
            n / 2 - 2 * n2 / 3 + 5 * n3 / 16 + 41 * n4 / 180 - 127 * n5 / 288 + 7891 * n6 / 37800,
            13 * n2 / 48 - 3 * n3 / 5 + 557 * n4 / 1440 + 281 * n5 / 630 - 1983433 * n6 / 1935360,
            61 * n3 / 240 - 103 * n4 / 140 + 15061 * n5 / 26880 + 167603 * n6 / 181440,
            49561 * n4 / 161280 - 179 * n5 / 168 + 6601661 * n6 / 7257600,
            34729 * n5 / 80640 - 3418889 * n6 / 1995840,
            212378941 * n6 / 319334400,
        )
        beta = doubleArrayOf(
            0.0,
            n / 2 - 2 * n2 / 3 + 37 * n3 / 96 - n4 / 360 - 81 * n5 / 512 + 96199 * n6 / 604800,
            n2 / 48 + n3 / 15 - 437 * n4 / 1440 + 46 * n5 / 105 - 1118711 * n6 / 3870720,
            17 * n3 / 480 - 37 * n4 / 840 - 209 * n5 / 4480 + 5569 * n6 / 90720,
            4397 * n4 / 161280 - 11 * n5 / 504 - 830251 * n6 / 7257600,
            4583 * n5 / 161280 - 108847 * n6 / 3991680,
            20648693 * n6 / 638668800,
        )
        y0 = bigA * xiOnMeridian(Math.toRadians(p.lat0))
    }

    override fun forward(latDeg: Double, lonDeg: Double): GridPoint {
        val s = series(Math.toRadians(latDeg), normalizeRad(Math.toRadians(lonDeg) - lon0))
        return GridPoint(
            easting = p.falseEasting + p.k0 * bigA * s.eta,
            northing = p.falseNorthing + p.k0 * (bigA * s.xi - y0),
        )
    }

    override fun inverse(easting: Double, northing: Double): GeoPoint {
        val xi = ((northing - p.falseNorthing) / p.k0 + y0) / bigA
        val eta = (easting - p.falseEasting) / (p.k0 * bigA)
        var xiP = xi
        var etaP = eta
        for (j in 1..6) {
            xiP -= beta[j] * sin(2 * j * xi) * cosh(2 * j * eta)
            etaP -= beta[j] * cos(2 * j * xi) * sinh(2 * j * eta)
        }
        // Conformal latitude tangent, then geodetic latitude by Newton's method.
        val tauP = sin(xiP) / hypot(sinh(etaP), cos(xiP))
        val lam = atan2(sinh(etaP), cos(xiP))
        val tau = tauFromTauPrime(tauP)
        return GeoPoint(Math.toDegrees(atan(tau)), Math.toDegrees(normalizeRad(lam + lon0)))
    }

    override fun factors(latDeg: Double, lonDeg: Double): ProjectionFactors {
        val phi = Math.toRadians(latDeg)
        val lam = normalizeRad(Math.toRadians(lonDeg) - lon0)
        val s = series(phi, lam)
        val t = s.tauPrime
        val r = hypot(1.0, t)
        val k = p.k0 * bigA / ellipsoid.a *
            sqrt((1 + ((1 - n) / (1 + n) * tan(phi)).let { it * it }) * (s.sigma * s.sigma + s.tauS * s.tauS) / (t * t + cos(lam) * cos(lam)))
        val gamma = atan((s.tauS * r + s.sigma * t * tan(lam)) / (s.sigma * r - s.tauS * t * tan(lam)))
        return ProjectionFactors(k, Math.toDegrees(gamma))
    }

    private class Series(val xi: Double, val eta: Double, val tauPrime: Double, val sigma: Double, val tauS: Double)

    private fun series(phi: Double, lam: Double): Series {
        val tP = tauPrime(tan(phi))
        val xiP = atan2(tP, cos(lam))
        val etaP = asinhSafe(sin(lam) / hypot(tP, cos(lam)))
        var xi = xiP
        var eta = etaP
        var sigma = 1.0
        var tauS = 0.0
        for (j in 1..6) {
            val c = cos(2 * j * xiP); val s = sin(2 * j * xiP)
            val ch = cosh(2 * j * etaP); val sh = sinh(2 * j * etaP)
            xi += alpha[j] * s * ch
            eta += alpha[j] * c * sh
            sigma += 2 * j * alpha[j] * c * ch
            tauS += 2 * j * alpha[j] * s * sh
        }
        return Series(xi, eta, tP, sigma, tauS)
    }

    /** ξ on the central meridian for [phi]: the scaled meridian distance. */
    private fun xiOnMeridian(phi: Double): Double = series(phi, 0.0).xi

    /** τ' (tangent of conformal latitude) from τ = tan φ. */
    private fun tauPrime(tau: Double): Double {
        val sig = sinh(e * atanh(e * tau / hypot(1.0, tau)))
        return tau * hypot(1.0, sig) - sig * hypot(1.0, tau)
    }

    /** Inverts [tauPrime] by Newton's method (Karney 2011, eq. 19–21). */
    private fun tauFromTauPrime(tauP: Double): Double {
        var tau = tauP / (1 - e2)
        repeat(8) {
            val tau1 = hypot(1.0, tau)
            val taupa = tauPrime(tau)
            val dtau = (tauP - taupa) * (1 + (1 - e2) * tau * tau) /
                ((1 - e2) * tau1 * hypot(1.0, taupa))
            tau += dtau
            if (abs(dtau) < 1e-14 * max(1.0, abs(tau))) return tau
        }
        return tau
    }

    private fun asinhSafe(x: Double): Double = Math.log(x + sqrt(x * x + 1))
}
