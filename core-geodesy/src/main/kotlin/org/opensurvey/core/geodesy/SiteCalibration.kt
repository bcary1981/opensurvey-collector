// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.geodesy

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * One calibration pair: a point measured with GNSS (projected to the job's grid, height
 * from the geoid model or ellipsoid) and the same point's known local coordinates.
 */
public data class CalibrationPoint(
    public val name: String,
    public val measuredEasting: Double,
    public val measuredNorthing: Double,
    public val measuredHeight: Double?,
    public val localEasting: Double,
    public val localNorthing: Double,
    public val localHeight: Double?,
    public val useHorizontal: Boolean = true,
    public val useVertical: Boolean = true,
)

public data class CalibrationResidual(
    public val name: String,
    /** Local minus transformed, metres. Null when the point wasn't used for that component. */
    public val dEasting: Double?,
    public val dNorthing: Double?,
    public val dHeight: Double?,
) {
    public val horizontal: Double? get() = if (dEasting != null && dNorthing != null) hypot(dEasting, dNorthing) else null
}

/**
 * Horizontal: 2D similarity (4 parameters) from measured grid to local:
 *   E' = a·(E − Ēm) − b·(N − N̄m) + Ēl,  N' = b·(E − Ēm) + a·(N − N̄m) + N̄l
 * with scale √(a² + b²) and rotation atan2(b, a), solved by least squares about the centroids.
 *
 * Vertical: an inclined plane dH = c0 + c1·(N − N̄m) + c2·(E − Ēm) with three or more points,
 * a constant shift with one or two.
 */
public data class SiteCalibration(
    public val a: Double,
    public val b: Double,
    public val measuredCentroidE: Double,
    public val measuredCentroidN: Double,
    public val localCentroidE: Double,
    public val localCentroidN: Double,
    public val verticalShift: Double,
    public val slopeNorth: Double,
    public val slopeEast: Double,
    public val residuals: List<CalibrationResidual>,
    public val horizontalPointCount: Int,
    public val verticalPointCount: Int,
) {
    public val scale: Double get() = hypot(a, b)
    public val rotationDeg: Double get() = Math.toDegrees(atan2(b, a))
    /** Scale as parts per million away from 1. */
    public val scalePpm: Double get() = (scale - 1) * 1e6

    public val maxHorizontalResidual: Double? get() = residuals.mapNotNull { it.horizontal }.maxOrNull()
    public val maxVerticalResidual: Double? get() = residuals.mapNotNull { it.dHeight?.let(::abs) }.maxOrNull()

    public fun toLocal(easting: Double, northing: Double): GridPoint {
        val dx = easting - measuredCentroidE
        val dy = northing - measuredCentroidN
        return GridPoint(a * dx - b * dy + localCentroidE, b * dx + a * dy + localCentroidN)
    }

    public fun toLocalHeight(easting: Double, northing: Double, height: Double): Double =
        height + verticalShift + slopeNorth * (northing - measuredCentroidN) + slopeEast * (easting - measuredCentroidE)

    public fun toGrid(localEasting: Double, localNorthing: Double): GridPoint {
        val s2 = a * a + b * b
        val dx = localEasting - localCentroidE
        val dy = localNorthing - localCentroidN
        return GridPoint((a * dx + b * dy) / s2 + measuredCentroidE, (-b * dx + a * dy) / s2 + measuredCentroidN)
    }

    public companion object {
        /**
         * Solves a calibration. Needs at least one horizontal point; with exactly one, the
         * result is a pure shift (scale 1, no rotation), which the UI must flag.
         */
        public fun solve(points: List<CalibrationPoint>): SiteCalibration {
            val h = points.filter { it.useHorizontal }
            require(h.isNotEmpty()) { "At least one horizontal calibration point is required" }
            require(points.map { it.name }.toSet().size == points.size) { "Calibration point names must be unique" }

            val cmE = h.sumOf { it.measuredEasting } / h.size
            val cmN = h.sumOf { it.measuredNorthing } / h.size
            val clE = h.sumOf { it.localEasting } / h.size
            val clN = h.sumOf { it.localNorthing } / h.size

            var a = 1.0
            var b = 0.0
            if (h.size >= 2) {
                var sxx = 0.0; var num_a = 0.0; var num_b = 0.0
                for (p in h) {
                    val x = p.measuredEasting - cmE; val y = p.measuredNorthing - cmN
                    val u = p.localEasting - clE; val v = p.localNorthing - clN
                    sxx += x * x + y * y
                    num_a += x * u + y * v
                    num_b += x * v - y * u
                }
                require(sxx > 1e-6) { "Horizontal calibration points are all at the same place" }
                a = num_a / sxx
                b = num_b / sxx
            }

            val v = points.filter { it.useVertical && it.measuredHeight != null && it.localHeight != null }
            var c0 = 0.0; var cN = 0.0; var cE = 0.0
            if (v.size in 1..2) {
                c0 = v.sumOf { it.localHeight!! - it.measuredHeight!! } / v.size
            } else if (v.size >= 3) {
                // Normal equations for dH = c0 + cN·y + cE·x about the horizontal centroid.
                val m = Array(3) { DoubleArray(3) }
                val r = DoubleArray(3)
                for (p in v) {
                    val row = doubleArrayOf(1.0, p.measuredNorthing - cmN, p.measuredEasting - cmE)
                    val d = p.localHeight!! - p.measuredHeight!!
                    for (i in 0..2) {
                        r[i] += row[i] * d
                        for (j in 0..2) m[i][j] += row[i] * row[j]
                    }
                }
                val sol = solve3(m, r)
                if (sol != null) { c0 = sol[0]; cN = sol[1]; cE = sol[2] }
                else c0 = v.sumOf { it.localHeight!! - it.measuredHeight!! } / v.size // collinear: shift only
            }

            val partial = SiteCalibration(a, b, cmE, cmN, clE, clN, c0, cN, cE, emptyList(), h.size, v.size)
            val residuals = points.map { p ->
                val t = partial.toLocal(p.measuredEasting, p.measuredNorthing)
                val dh = if (p.useVertical && p.measuredHeight != null && p.localHeight != null) {
                    p.localHeight - partial.toLocalHeight(p.measuredEasting, p.measuredNorthing, p.measuredHeight)
                } else null
                CalibrationResidual(
                    p.name,
                    if (p.useHorizontal) p.localEasting - t.easting else null,
                    if (p.useHorizontal) p.localNorthing - t.northing else null,
                    dh,
                )
            }
            return partial.copy(residuals = residuals)
        }

        /** Gaussian elimination with partial pivoting; null when singular. */
        private fun solve3(m: Array<DoubleArray>, r: DoubleArray): DoubleArray? {
            val a = Array(3) { i -> m[i].copyOf() + r[i] }
            for (col in 0..2) {
                val piv = (col..2).maxBy { abs(a[it][col]) }
                if (abs(a[piv][col]) < 1e-9 * (1 + abs(a[0][0]))) return null
                val tmp = a[col]; a[col] = a[piv]; a[piv] = tmp
                for (row in 0..2) if (row != col) {
                    val f = a[row][col] / a[col][col]
                    for (k in col..3) a[row][k] -= f * a[col][k]
                }
            }
            return DoubleArray(3) { a[it][3] / a[it][it] }
        }
    }
}

/** Helper for tests and previews: rotate/scale/shift a point the way a calibration would. */
internal fun similarity(e: Double, n: Double, scale: Double, rotDeg: Double, te: Double, tn: Double): GridPoint {
    val r = Math.toRadians(rotDeg)
    return GridPoint(scale * (cos(r) * e - sin(r) * n) + te, scale * (sin(r) * e + cos(r) * n) + tn)
}

internal fun rms(values: List<Double>): Double = sqrt(values.sumOf { it * it } / values.size)
