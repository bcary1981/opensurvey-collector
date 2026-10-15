// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.cogo

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * One total station reading. [hz] is the horizontal circle reading in degrees (clockwise),
 * [zenith] the vertical angle from the zenith in degrees, [slopeDistance] in the job unit
 * (null for an angle-only reading), [targetHeight] the prism or target height.
 */
public data class TsReading(
    public val hz: Double,
    public val zenith: Double,
    public val slopeDistance: Double?,
    public val targetHeight: Double = 0.0,
) {
    public val horizontalDistance: Double? get() = slopeDistance?.let { it * sin(Math.toRadians(zenith)) }
    public val verticalDistance: Double? get() = slopeDistance?.let { it * cos(Math.toRadians(zenith)) }
}

/**
 * An instrument set up over [station]: azimuth = Hz reading + [orientation]. [scale] turns
 * measured (ground) horizontal distances into grid distances (the combined factor).
 */
public data class StationSetup(
    public val station: Coord,
    public val instrumentHeight: Double,
    public val orientation: Double,
    public val scale: Double = 1.0,
) {
    /** Coordinates of the target of [r]; null without a distance. */
    public fun reduce(r: TsReading): Coord? {
        val hd = r.horizontalDistance ?: return null
        val az = Angles.normalize(r.hz + orientation)
        val p = polar(station, az, hd * scale)
        val z = station.z?.let { it + instrumentHeight + r.verticalDistance!! - r.targetHeight }
        return p.copy(z = z)
    }

    /** The Hz reading at which the instrument points at [target] (for turning to a stake point). */
    public fun hzTo(target: Coord): Double = Angles.normalize(Angles.azimuth(station, target) - orientation)

    /** Zenith angle to [target] at [targetHeight]; null without elevations. */
    public fun zenithTo(target: Coord, targetHeight: Double = 0.0): Double? {
        val sz = station.z ?: return null
        val tz = target.z ?: return null
        val hd = station.horizontalDistanceTo(target) / scale
        return Math.toDegrees(atan2(hd, (tz + targetHeight) - (sz + instrumentHeight)))
    }
}

/** Backsight check: how well the measured backsight agrees with its coordinates. */
public data class BacksightCheck(
    public val orientation: Double,
    /** Measured minus computed horizontal distance, null without a measured distance. */
    public val distanceError: Double?,
    public val elevationError: Double?,
)

public data class ResectionResult(
    public val setup: StationSetup,
    /** Per known point: direction residual (arc-seconds) and distance residual (job unit, or null). */
    public val residuals: List<Triple<String, Double, Double?>>,
    /** Standard error of unit weight; around 1 means the readings fit their expected precision. */
    public val sigma0: Double,
)

public object Conventional {
    /** Orients a setup on a backsight of known coordinates and checks the measured distance and height. */
    public fun backsight(station: Coord, instrumentHeight: Double, backsight: Coord, reading: TsReading, scale: Double = 1.0): BacksightCheck {
        val orientation = Angles.normalize(Angles.azimuth(station, backsight) - reading.hz)
        val dErr = reading.horizontalDistance?.let { it * scale - station.horizontalDistanceTo(backsight) }
        val zErr = if (station.z != null && backsight.z != null && reading.verticalDistance != null) {
            station.z + instrumentHeight + reading.verticalDistance!! - reading.targetHeight - backsight.z
        } else null
        return BacksightCheck(orientation, dErr, zErr)
    }

    /**
     * Free-station resection: station position and orientation from readings to known points,
     * by least squares. Needs at least two points with distances, or three angle-only points.
     * Direction weight from [directionSigmaSec], distances from [distanceSigma] (+ [ppm]).
     */
    public fun resection(
        known: List<Pair<String, Coord>>,
        readings: List<TsReading>,
        instrumentHeight: Double,
        scale: Double = 1.0,
        directionSigmaSec: Double = 5.0,
        distanceSigma: Double = 0.005,
        ppm: Double = 2.0,
    ): ResectionResult {
        require(known.size == readings.size && known.size >= 2) { "Measure at least two known points" }
        val withDist = readings.count { it.slopeDistance != null }
        require(withDist >= 2 || known.size >= 3) { "Two points with distances, or three angle-only points, are needed" }

        // Starting position: distance–distance intersection of the first two with distances,
        // otherwise the centroid nudged off the points.
        val idx = readings.indices.filter { readings[it].slopeDistance != null }
        var n: Double; var e: Double
        if (idx.size >= 2) {
            val a = known[idx[0]].second; val b = known[idx[1]].second
            val da = readings[idx[0]].horizontalDistance!! * scale; val db = readings[idx[1]].horizontalDistance!! * scale
            val sols = Cogo.distanceDistance(a, da, b, db)
            require(sols.isNotEmpty()) { "The two measured distances can't meet: check the points and readings" }
            // Pick the solution where the angle between the two readings matches.
            val turned = Angles.normalize(readings[idx[1]].hz - readings[idx[0]].hz)
            val best = sols.minBy { s -> abs(Angles.difference(turned, Angles.normalize(Angles.azimuth(s, b) - Angles.azimuth(s, a)))) }
            n = best.n; e = best.e
        } else {
            n = known.sumOf { it.second.n } / known.size + 1.0
            e = known.sumOf { it.second.e } / known.size + 1.0
        }
        var w = Angles.normalize(Angles.azimuth(Coord(n, e), known[0].second) - readings[0].hz)

        val sd = Math.toRadians(directionSigmaSec / 3600.0)
        repeat(20) {
            // Normal equations for (dn, de, dw[rad]).
            val nm = Array(3) { DoubleArray(3) }
            val rhs = DoubleArray(3)
            fun add(row: DoubleArray, misclosure: Double, weight: Double) {
                for (i in 0..2) {
                    rhs[i] += row[i] * misclosure * weight
                    for (j in 0..2) nm[i][j] += row[i] * row[j] * weight
                }
            }
            for (k in known.indices) {
                val p = known[k].second
                val dn = p.n - n; val de = p.e - e
                val d2 = dn * dn + de * de
                val d = sqrt(d2)
                // Direction: az(st→p) − w − hz = 0, az = atan2(de, dn)
                val computed = Angles.normalize(Math.toDegrees(atan2(de, dn)) - w)
                val mis = Math.toRadians(Angles.difference(computed, readings[k].hz))
                add(doubleArrayOf(de / d2, -dn / d2, 1.0), mis, 1 / (sd * sd))
                readings[k].horizontalDistance?.let { hd ->
                    val sdist = distanceSigma + d * ppm * 1e-6
                    add(doubleArrayOf(-dn / d, -de / d, 0.0), hd * scale - d, 1 / (sdist * sdist))
                }
            }
            val x = solve3(nm, rhs) ?: error("The geometry is too weak to solve: spread the known points around the station")
            n += x[0]; e += x[1]; w = Angles.normalize(w + Math.toDegrees(x[2]))
            if (abs(x[0]) + abs(x[1]) < 1e-7) return@repeat
        }

        // Residuals and fit.
        var vtpv = 0.0
        var nObs = 0
        val res = known.indices.map { k ->
            val p = known[k].second
            val computedHz = Angles.normalize(Angles.azimuth(Coord(n, e), p) - w)
            val dirSec = Angles.difference(readings[k].hz, computedHz) * 3600
            vtpv += (dirSec / directionSigmaSec).let { it * it }; nObs++
            val distRes = readings[k].horizontalDistance?.let { hd ->
                val d = hypot(p.n - n, p.e - e)
                val r = d - hd * scale
                vtpv += (r / (distanceSigma + d * ppm * 1e-6)).let { it * it }; nObs++
                r
            }
            Triple(known[k].first, dirSec, distRes)
        }
        val dof = nObs - 3
        val sigma0 = if (dof > 0) sqrt(vtpv / dof) else 0.0

        // Station elevation: mean over readings with distance and known elevations.
        val zs = known.indices.mapNotNull { k ->
            val p = known[k].second
            val vd = readings[k].verticalDistance ?: return@mapNotNull null
            p.z?.let { it - vd - instrumentHeight + readings[k].targetHeight }
        }
        val z = if (zs.isEmpty()) null else zs.average()
        return ResectionResult(StationSetup(Coord(n, e, z), instrumentHeight, w, scale), res, sigma0)
    }

    private fun solve3(m: Array<DoubleArray>, r: DoubleArray): DoubleArray? {
        val a = Array(3) { i -> m[i].copyOf() + r[i] }
        for (col in 0..2) {
            val piv = (col..2).maxBy { abs(a[it][col]) }
            if (abs(a[piv][col]) < 1e-30) return null
            val t = a[col]; a[col] = a[piv]; a[piv] = t
            for (row in 0..2) if (row != col) {
                val f = a[row][col] / a[col][col]
                for (k in col..3) a[row][k] -= f * a[col][k]
            }
        }
        return DoubleArray(3) { a[it][3] / a[it][it] }
    }
}

/** Corners of a rectangular-cornered structure from two shot corners and taped sides. */
public data class TapedResult(public val corners: List<Coord>, public val misclosure: Double)

public object Taping {
    /**
     * From corner [a] towards corner [b] (the first side), each further side in [sides] turns
     * 90° right (or left). The first side's length comes from the two measured corners; the
     * last taped side should return near [a]: that miss is the [TapedResult.misclosure].
     */
    public fun rectangular(a: Coord, b: Coord, sides: List<Double>, turnRight: Boolean = true): TapedResult {
        require(sides.isNotEmpty()) { "Tape at least one more side" }
        val out = mutableListOf(a, b)
        var az = Angles.azimuth(a, b)
        var at = b
        for (s in sides) {
            az = Angles.normalize(az + if (turnRight) 90.0 else -90.0)
            at = polar(at, az, s)
            out += at
        }
        val closesOnStart = out.size >= 4
        val miss = if (closesOnStart) out.last().horizontalDistanceTo(a) else 0.0
        return TapedResult(if (closesOnStart && miss < 1e-9) out.dropLast(1) else out, miss)
    }
}
