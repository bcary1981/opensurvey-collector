// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.cogo

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/** Point at [distance] on [azimuth] (degrees) from [from]; elevation carried plus [dz] if known. */
public fun polar(from: Coord, azimuth: Double, distance: Double, dz: Double? = null): Coord {
    val a = Math.toRadians(azimuth)
    return Coord(from.n + distance * cos(a), from.e + distance * sin(a), from.z?.let { z -> dz?.let { z + it } ?: z })
}

/** A piece of linework: a straight line or a circular arc. Directions run start → end. */
public sealed interface Segment {
    public val start: Coord
    public val end: Coord
    public val length: Double

    /** Position at [distance] along the segment (may be outside 0..length for lines). */
    public fun pointAt(distance: Double): Coord

    /** Direction of travel at [distance] along the segment. */
    public fun azimuthAt(distance: Double): Double

    /**
     * Projects [p] onto the segment's infinite line or full circle. [along] is the distance from
     * the start (negative before it, beyond [length] after it); [offset] is perpendicular,
     * positive to the right of the direction of travel.
     */
    public fun project(p: Coord): Projection

    /** Elevation on the segment at [distance], interpolated linearly between end elevations. */
    public fun elevationAt(distance: Double): Double? {
        val z0 = start.z ?: return null
        val z1 = end.z ?: return null
        if (length == 0.0) return z0
        return z0 + (z1 - z0) * (distance / length)
    }
}

public data class Projection(public val along: Double, public val offset: Double, public val foot: Coord)

public data class LineSegment(override val start: Coord, override val end: Coord) : Segment {
    public val azimuth: Double get() = Angles.azimuth(start, end)
    override val length: Double get() = start.horizontalDistanceTo(end)

    override fun pointAt(distance: Double): Coord {
        val p = polar(start, azimuth, distance)
        return p.copy(z = elevationAt(distance))
    }

    override fun azimuthAt(distance: Double): Double = azimuth

    override fun project(p: Coord): Projection {
        val l = length
        require(l > 0) { "Line has no length" }
        val un = (end.n - start.n) / l
        val ue = (end.e - start.e) / l
        val dn = p.n - start.n
        val de = p.e - start.e
        val along = dn * un + de * ue
        val offset = de * un - dn * ue // right of travel is positive
        return Projection(along, offset, pointAt(along))
    }
}

/**
 * Circular arc from [start] to [end] about [center]. [clockwise] arcs curve to the right
 * (as seen in the direction of travel), which is the usual "right curve".
 */
public data class ArcSegment(
    override val start: Coord,
    override val end: Coord,
    public val center: Coord,
    public val clockwise: Boolean,
) : Segment {
    public val radius: Double get() = center.horizontalDistanceTo(start)

    /** Central angle in degrees, 0 < delta < 360. */
    public val delta: Double
        get() {
            val a0 = Angles.azimuth(center, start)
            val a1 = Angles.azimuth(center, end)
            val d = if (clockwise) Angles.normalize(a1 - a0) else Angles.normalize(a0 - a1)
            return if (d == 0.0) 360.0 else d
        }

    override val length: Double get() = radius * Math.toRadians(delta)

    override fun pointAt(distance: Double): Coord {
        val turn = Math.toDegrees(distance / radius)
        val az = Angles.azimuth(center, start) + if (clockwise) turn else -turn
        return polar(center, az, radius).copy(z = elevationAt(distance))
    }

    override fun azimuthAt(distance: Double): Double {
        val radial = Angles.azimuth(center, pointAt(distance))
        return Angles.normalize(radial + if (clockwise) 90.0 else -90.0)
    }

    override fun project(p: Coord): Projection {
        val r = radius
        val radialAz = Angles.azimuth(center, p)
        val turned = if (clockwise) Angles.normalize(radialAz - Angles.azimuth(center, start))
        else Angles.normalize(Angles.azimuth(center, start) - radialAz)
        // Points behind the start (turned > delta and nearer the start) get negative stations.
        val d = delta
        val turnedSigned = if (turned > d && 360.0 - turned < turned - d) turned - 360.0 else turned
        val along = r * Math.toRadians(turnedSigned)
        val distFromCenter = center.horizontalDistanceTo(p)
        // Right of travel: outside a clockwise arc is to the left.
        val offset = if (clockwise) r - distFromCenter else distFromCenter - r
        val foot = polar(center, radialAz, r).copy(z = elevationAt(along))
        return Projection(along, offset, foot)
    }

    public companion object {
        /** Arc through three points (start, any point on the arc, end). Null when collinear. */
        public fun throughThreePoints(a: Coord, mid: Coord, b: Coord): ArcSegment? {
            val c = circumcenter(a, mid, b) ?: return null
            // Travel a → mid → b is clockwise if the turn a→mid→b is to the right.
            val cross = (mid.e - a.e) * (b.n - mid.n) - (mid.n - a.n) * (b.e - mid.e)
            return ArcSegment(a, b, c, clockwise = cross < 0)
        }

        /** Arc from [start] leaving on [tangentAzimuth] with [radius], turning right if [clockwise], for [length]. */
        public fun fromTangent(start: Coord, tangentAzimuth: Double, radius: Double, length: Double, clockwise: Boolean): ArcSegment {
            require(radius > 0 && length > 0)
            val center = polar(start, tangentAzimuth + if (clockwise) 90.0 else -90.0, radius)
            val turn = Math.toDegrees(length / radius)
            val a0 = Angles.azimuth(center, start)
            val end = polar(center, a0 + if (clockwise) turn else -turn, radius)
            return ArcSegment(start, end, center, clockwise)
        }

        internal fun circumcenter(a: Coord, b: Coord, c: Coord): Coord? {
            val d = 2 * (a.e * (b.n - c.n) + b.e * (c.n - a.n) + c.e * (a.n - b.n))
            if (abs(d) < 1e-12 * (1 + a.horizontalDistanceTo(c).let { it * it })) return null
            val a2 = a.e * a.e + a.n * a.n
            val b2 = b.e * b.e + b.n * b.n
            val c2 = c.e * c.e + c.n * c.n
            val e = (a2 * (b.n - c.n) + b2 * (c.n - a.n) + c2 * (a.n - b.n)) / d
            val n = (a2 * (c.e - b.e) + b2 * (a.e - c.e) + c2 * (b.e - a.e)) / d
            return Coord(n, e)
        }
    }
}

/** A chain of segments with continuous stationing from [startStation]. */
public data class Polyline(public val segments: List<Segment>, public val startStation: Double = 0.0) {
    init { require(segments.isNotEmpty()) }

    public val length: Double get() = segments.sumOf { it.length }

    /** Station and signed offset of [p] against the nearest segment. */
    public fun project(p: Coord): Projection {
        var best: Projection? = null
        var bestDist = Double.MAX_VALUE
        var cumulative = 0.0
        for ((i, s) in segments.withIndex()) {
            val pr = s.project(p)
            val first = i == 0
            val last = i == segments.lastIndex
            // Clamp the foot to the segment except before the first and after the last.
            val along = when {
                pr.along < 0 && !first -> 0.0
                pr.along > s.length && !last -> s.length
                else -> pr.along
            }
            val foot = if (along == pr.along) pr.foot else s.pointAt(along)
            val d = foot.horizontalDistanceTo(p)
            if (d < bestDist - 1e-12) {
                bestDist = d
                val offset = if (along == pr.along) pr.offset else s.project(p).offset.let { o -> if (o >= 0) d else -d }
                best = Projection(startStation + cumulative + along, offset, foot)
            }
            cumulative += s.length
        }
        return best!!
    }

    public fun pointAtStation(station: Double, offset: Double = 0.0): Coord {
        var remaining = station - startStation
        for ((i, s) in segments.withIndex()) {
            if (remaining <= s.length || i == segments.lastIndex) {
                val p = s.pointAt(remaining)
                return if (offset == 0.0) p else polar(p, s.azimuthAt(remaining) + 90.0, offset).copy(z = p.z)
            }
            remaining -= s.length
        }
        error("unreachable")
    }
}

// --- Inverse ----------------------------------------------------------------------------------

public data class InverseResult(
    public val azimuth: Double,
    public val horizontalDistance: Double,
    public val deltaN: Double,
    public val deltaE: Double,
    public val deltaZ: Double?,
) {
    public val slopeDistance: Double? get() = deltaZ?.let { hypot(horizontalDistance, it) }

    /** Grade in percent (rise over run × 100); null without elevations or with no run. */
    public val gradePercent: Double? get() = deltaZ?.let { if (horizontalDistance == 0.0) null else 100.0 * it / horizontalDistance }

    /** Vertical angle above horizontal in degrees. */
    public val verticalAngle: Double? get() = deltaZ?.let { Math.toDegrees(atan2(it, horizontalDistance)) }
}

public object Cogo {

    public fun inverse(from: Coord, to: Coord): InverseResult = InverseResult(
        azimuth = Angles.azimuth(from, to),
        horizontalDistance = from.horizontalDistanceTo(to),
        deltaN = to.n - from.n,
        deltaE = to.e - from.e,
        deltaZ = if (from.z != null && to.z != null) to.z - from.z else null,
    )

    // --- Compute point ------------------------------------------------------------------------

    /** Point from [from] at [azimuth] and [horizontalDistance]; [dz] adds to the start elevation. */
    public fun bearingDistance(from: Coord, azimuth: Double, horizontalDistance: Double, dz: Double? = null): Coord =
        polar(from, azimuth, horizontalDistance, dz)

    /**
     * Point by angle right from a backsight: standing on [at], backsighting [backsight], turning
     * [angleRight] clockwise and measuring [horizontalDistance].
     */
    public fun turnedAngle(backsight: Coord, at: Coord, angleRight: Double, horizontalDistance: Double, dz: Double? = null): Coord =
        polar(at, Angles.azimuth(at, backsight) + angleRight, horizontalDistance, dz)

    /** Intersection of two directions. Null when parallel or when the rays point away from each other. */
    public fun bearingBearing(p1: Coord, az1: Double, p2: Coord, az2: Double): Coord? {
        val a1 = Math.toRadians(az1); val a2 = Math.toRadians(az2)
        val d1n = cos(a1); val d1e = sin(a1); val d2n = cos(a2); val d2e = sin(a2)
        val den = d1n * d2e - d1e * d2n
        if (abs(den) < 1e-12) return null
        val t = ((p2.n - p1.n) * d2e - (p2.e - p1.e) * d2n) / den
        val u = ((p2.n - p1.n) * d1e - (p2.e - p1.e) * d1n) / den
        if (t < 0 || u < 0) return null
        return Coord(p1.n + t * d1n, p1.e + t * d1e)
    }

    /** Points on a ray from [p1] at [az1] that are [distance] from [p2]: zero, one or two. */
    public fun bearingDistance(p1: Coord, az1: Double, p2: Coord, distance: Double): List<Coord> {
        val a = Math.toRadians(az1)
        val dn = cos(a); val de = sin(a)
        val fn = p1.n - p2.n; val fe = p1.e - p2.e
        val b = 2 * (fn * dn + fe * de)
        val c = fn * fn + fe * fe - distance * distance
        val disc = b * b - 4 * c
        if (disc < -1e-12) return emptyList()
        val sq = sqrt(maxOf(0.0, disc))
        return listOf((-b - sq) / 2, (-b + sq) / 2).filter { it >= -1e-9 }.distinct()
            .map { t -> Coord(p1.n + t * dn, p1.e + t * de) }
    }

    /** Points [d1] from [p1] and [d2] from [p2]: zero, one or two (left then right of p1→p2). */
    public fun distanceDistance(p1: Coord, d1: Double, p2: Coord, d2: Double): List<Coord> {
        val d = p1.horizontalDistanceTo(p2)
        if (d == 0.0 || d > d1 + d2 + 1e-9 || d < abs(d1 - d2) - 1e-9) return emptyList()
        val a = (d1 * d1 - d2 * d2 + d * d) / (2 * d)
        val h = sqrt(maxOf(0.0, d1 * d1 - a * a))
        val az = Angles.azimuth(p1, p2)
        val mid = polar(p1, az, a)
        if (h < 1e-9) return listOf(mid)
        return listOf(polar(mid, az - 90, h), polar(mid, az + 90, h))
    }

    /** Intersection of the infinite lines a1–a2 and b1–b2. Null when parallel. */
    public fun fourPoint(a1: Coord, a2: Coord, b1: Coord, b2: Coord): Coord? {
        val r_n = a2.n - a1.n; val r_e = a2.e - a1.e
        val s_n = b2.n - b1.n; val s_e = b2.e - b1.e
        val den = r_n * s_e - r_e * s_n
        if (abs(den) < 1e-12 * (1 + r_n * r_n + r_e * r_e)) return null
        val t = ((b1.n - a1.n) * s_e - (b1.e - a1.e) * s_n) / den
        return Coord(a1.n + t * r_n, a1.e + t * r_e)
    }

    public enum class BaselineFrom { START, END }

    /**
     * Point by station and offset from a baseline. [distance] is measured from the start (or
     * from the end, toward the start). [offset] is positive to the right of start → end.
     * Elevation is the start's (or end's) elevation plus [vertical].
     */
    public fun fromBaseline(start: Coord, end: Coord, distance: Double, offset: Double, vertical: Double? = null, from: BaselineFrom = BaselineFrom.START): Coord {
        val az = Angles.azimuth(start, end)
        val origin = if (from == BaselineFrom.START) start else end
        val along = if (from == BaselineFrom.START) polar(start, az, distance) else polar(end, az + 180.0, distance)
        val p = polar(along, az + 90.0, offset)
        return p.copy(z = origin.z?.let { z -> z + (vertical ?: 0.0) })
    }

    /** Foot of the perpendicular from [p] to the line [start]–[end], with station and offset. */
    public fun projectToLine(p: Coord, start: Coord, end: Coord): Projection = LineSegment(start, end).project(p)

    /** Radial projection of [p] onto [arc]'s circle, with station along the arc and offset. */
    public fun projectToArc(p: Coord, arc: ArcSegment): Projection = arc.project(p)

    // --- Azimuths -----------------------------------------------------------------------------

    /** The direction halfway from [az1] to [az2] going clockwise. */
    public fun bisectAzimuths(az1: Double, az2: Double): Double =
        Angles.normalize(az1 + Angles.normalize(az2 - az1) / 2)

    /** Azimuth from [corner] bisecting the angle between [side1] and [side2] (the smaller angle). */
    public fun bisectCorner(side1: Coord, corner: Coord, side2: Coord): Double {
        val a1 = Angles.azimuth(corner, side1)
        val a2 = Angles.azimuth(corner, side2)
        return Angles.normalize(a1 + Angles.difference(a1, a2) / 2)
    }

    public fun azimuthPlusAngle(azimuth: Double, angle: Double): Double = Angles.normalize(azimuth + angle)

    // --- Subdivision --------------------------------------------------------------------------

    /** Points dividing [segment] into [parts] equal pieces (interior points only). */
    public fun subdivide(segment: Segment, parts: Int): List<Coord> {
        require(parts >= 2) { "Divide into at least 2 parts" }
        val step = segment.length / parts
        return (1 until parts).map { segment.pointAt(it * step) }
    }

    /** Points every [interval] along [segment] from the start (end excluded; remainder left at the end). */
    public fun subdivideByLength(segment: Segment, interval: Double): List<Coord> {
        require(interval > 0)
        val n = ((segment.length - 1e-9) / interval).toInt()
        return (1..n).map { segment.pointAt(it * interval) }
    }

    /** Rotates by [rotationDeg] (clockwise), scales and translates points about [origin]. */
    public fun rotateScaleTranslate(points: List<Coord>, origin: Coord, rotationDeg: Double, scale: Double = 1.0, dn: Double = 0.0, de: Double = 0.0, dz: Double = 0.0): List<Coord> {
        val r = Math.toRadians(rotationDeg)
        return points.map { p ->
            val x = p.e - origin.e; val y = p.n - origin.n
            val e = scale * (x * cos(r) + y * sin(r))
            val n = scale * (-x * sin(r) + y * cos(r))
            Coord(origin.n + n + dn, origin.e + e + de, p.z?.let { it + dz })
        }
    }

    internal fun degToRad(deg: Double) = deg * PI / 180.0
}
