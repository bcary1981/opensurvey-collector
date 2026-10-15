// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.pipeline

import org.opensurvey.core.cogo.Coord
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.sqrt

/** Deflections at the middle of three points, degrees. */
public data class Deflection(
    /** Right of the line from the first two points is positive. */
    val horizontal: Double,
    /** Positive when the third point is below the line from the first two (a sag); null without elevations. */
    val vertical: Double?,
    /** The angle in the plane of the three points; null without elevations. */
    val trueDeflection: Double?,
)

/** Where something crosses the pipe. */
public data class Crossing(
    val point: Coord,
    /** Clockwise from the pipe's direction of flow to the crossing, 0–180°. */
    val angle: Double,
    /** Distance along the pipe from its first point (or the alignment station). */
    val along: Double,
    /** Pipe and crossing elevations at the crossing, when both have them. */
    val pipeElevation: Double?,
    val crossingElevation: Double?,
    /** Gap between the two, less the upper one's diameter; null without elevations. */
    val clearance: Double?,
    val pipeIsAbove: Boolean?,
)

public data class AveragedPosition(val point: Coord, val horizontalRms: Double, val verticalRms: Double?)

public object PipeCogo {
    /** Deflections at [b] going from [a] through [b] to [c]. */
    public fun deflection(a: Coord, b: Coord, c: Coord): Deflection {
        val az1 = atan2(b.e - a.e, b.n - a.n)
        val az2 = atan2(c.e - b.e, c.n - b.n)
        var h = Math.toDegrees(az2 - az1)
        while (h > 180) h -= 360
        while (h <= -180) h += 360
        val az = a.z; val bz = b.z; val cz = c.z
        if (az == null || bz == null || cz == null) return Deflection(h, null, null)
        val g1 = Math.toDegrees(atan2(bz - az, hypot(b.n - a.n, b.e - a.e)))
        val g2 = Math.toDegrees(atan2(cz - bz, hypot(c.n - b.n, c.e - b.e)))
        val u = doubleArrayOf(b.n - a.n, b.e - a.e, bz - az)
        val v = doubleArrayOf(c.n - b.n, c.e - b.e, cz - bz)
        val dot = u[0] * v[0] + u[1] * v[1] + u[2] * v[2]
        val lu = sqrt(u.sumOf { it * it }); val lv = sqrt(v.sumOf { it * it })
        val t = if (lu < 1e-12 || lv < 1e-12) 0.0 else Math.toDegrees(acos((dot / (lu * lv)).coerceIn(-1.0, 1.0)))
        return Deflection(h, g1 - g2, t)
    }

    /**
     * Where the line [c]–[d] (a road, a foreign line, a cable) crosses the pipe [a]→[b] (flow
     * from a to b), extended as needed. Shots on the pipe and on the crossing are taken as their
     * tops: the upper object's [upperDiameter] comes off the clearance. Null when parallel.
     */
    public fun crossing(a: Coord, b: Coord, c: Coord, d: Coord, upperDiameter: Double = 0.0): Crossing? {
        val r = intersect(a, b, c, d) ?: return null
        val (t, u) = r
        val p = Coord(a.n + t * (b.n - a.n), a.e + t * (b.e - a.e))
        val azPipe = Math.toDegrees(atan2(b.e - a.e, b.n - a.n))
        val azCross = Math.toDegrees(atan2(d.e - c.e, d.n - c.n))
        var ang = (azCross - azPipe) % 360.0
        if (ang < 0) ang += 360.0
        if (ang >= 180.0) ang -= 180.0
        val az = a.z; val bz = b.z; val cz = c.z; val dz = d.z
        val zp = if (az != null && bz != null) az + t * (bz - az) else null
        val zc = if (cz != null && dz != null) cz + u * (dz - cz) else null
        val clearance = if (zp != null && zc != null) abs(zp - zc) - upperDiameter else null
        return Crossing(p.copy(z = zp), ang, t * hypot(b.n - a.n, b.e - a.e), zp, zc, clearance, if (zp != null && zc != null) zp > zc else null)
    }

    /** Parameters (along a→b, along c→d) where the two lines meet. */
    private fun intersect(a: Coord, b: Coord, c: Coord, d: Coord): Pair<Double, Double>? {
        val rN = b.n - a.n; val rE = b.e - a.e
        val sN = d.n - c.n; val sE = d.e - c.e
        val den = rN * sE - rE * sN
        if (abs(den) < 1e-12 * (1 + hypot(rN, rE) * hypot(sN, sE))) return null
        val qN = c.n - a.n; val qE = c.e - a.e
        return (qN * sE - qE * sN) / den to (qN * rE - qE * rN) / den
    }

    /** The mean of several laser shots to one target, with their spread. */
    public fun averaged(points: List<Coord>): AveragedPosition {
        require(points.size >= 2) { "Shoot the target from at least two places" }
        val n = points.map { it.n }.average()
        val e = points.map { it.e }.average()
        val zs = points.mapNotNull { it.z }
        val z = if (zs.size == points.size) zs.average() else null
        val h = sqrt(points.sumOf { (it.n - n) * (it.n - n) + (it.e - e) * (it.e - e) } / points.size)
        val v = z?.let { m -> sqrt(zs.sumOf { (it - m) * (it - m) } / zs.size) }
        return AveragedPosition(Coord(n, e, z), h, v)
    }

    /**
     * Ground shots along the route copied out square to the route by [left] and [right] at the
     * same elevation, so a route survey can make a corridor-wide surface for cover. The route's
     * direction at each shot comes from its neighbours.
     */
    public fun corridorPoints(route: List<Coord>, left: Double, right: Double): List<Coord> {
        require(route.size >= 2) { "Pick at least two ground shots along the route" }
        val out = ArrayList<Coord>()
        for (i in route.indices) {
            val p = route[i]
            val a = route[maxOf(0, i - 1)]
            val b = route[minOf(route.lastIndex, i + 1)]
            val dn = b.n - a.n; val de = b.e - a.e
            val len = hypot(dn, de)
            if (len < 1e-9) continue
            // Left normal (x = east, y = north): (−dn, de) as (e, n).
            val ln = de / len; val le = -dn / len
            if (left > 0) out += Coord(p.n + ln * left, p.e + le * left, p.z)
            if (right > 0) out += Coord(p.n - ln * right, p.e - le * right, p.z)
        }
        return out
    }
}
