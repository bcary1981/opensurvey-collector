// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.design

import org.opensurvey.core.cogo.Angles
import org.opensurvey.core.cogo.ArcSegment
import org.opensurvey.core.cogo.Coord
import org.opensurvey.core.cogo.LineSegment
import org.opensurvey.core.cogo.polar
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** One element of a horizontal alignment, measured along its own length from 0. */
public sealed interface HElement {
    public val start: Coord
    public val end: Coord
    public val length: Double

    /** Point at [s] along the element, [offset] to the right (negative left). */
    public fun pointAt(s: Double, offset: Double = 0.0): Coord {
        val c = centreAt(s)
        return if (offset == 0.0) c else polar(c, azimuthAt(s) + 90.0, offset)
    }

    public fun centreAt(s: Double): Coord
    public fun azimuthAt(s: Double): Double

    /** Distance along and offset (right positive) of [p]; along may fall outside 0..length. */
    public fun locate(p: Coord): Pair<Double, Double>

    public data class Line(val segment: LineSegment) : HElement {
        override val start: Coord get() = segment.start
        override val end: Coord get() = segment.end
        override val length: Double get() = segment.length
        override fun centreAt(s: Double): Coord = polar(segment.start, segment.azimuth, s)
        override fun azimuthAt(s: Double): Double = segment.azimuth
        override fun locate(p: Coord): Pair<Double, Double> = segment.project(p).let { it.along to it.offset }
    }

    public data class Arc(val segment: ArcSegment) : HElement {
        override val start: Coord get() = segment.start
        override val end: Coord get() = segment.end
        override val length: Double get() = segment.length
        public val radius: Double get() = segment.radius
        override fun centreAt(s: Double): Coord = segment.pointAt(s).copy(z = null)
        override fun azimuthAt(s: Double): Double = segment.azimuthAt(s)
        override fun locate(p: Coord): Pair<Double, Double> = segment.project(p).let { it.along to it.offset }
    }

    /**
     * Clothoid spiral: curvature changes linearly from 1/[startRadius] to 1/[endRadius] over
     * [length] (null radius = straight, curvature 0). [clockwise] = turning right.
     * Positions are integrated numerically (Simpson, fine enough for sub-millimetre results).
     */
    public data class Spiral(
        override val start: Coord,
        val startAzimuth: Double,
        override val length: Double,
        val startRadius: Double?,
        val endRadius: Double?,
        val clockwise: Boolean,
    ) : HElement {
        init {
            require(length > 0) { "Spiral length must be positive" }
            require(startRadius == null || startRadius > 0) { "Spiral radius must be positive" }
            require(endRadius == null || endRadius > 0) { "Spiral radius must be positive" }
        }

        private val k1 = startRadius?.let { 1 / it } ?: 0.0
        private val k2 = endRadius?.let { 1 / it } ?: 0.0
        private val sign = if (clockwise) 1.0 else -1.0

        /** Heading in radians, clockwise from north. */
        private fun heading(s: Double): Double =
            Math.toRadians(startAzimuth) + sign * (k1 * s + (k2 - k1) * s * s / (2 * length))

        override fun azimuthAt(s: Double): Double = Angles.normalize(Math.toDegrees(heading(s)))

        override fun centreAt(s: Double): Coord {
            if (s == 0.0) return start.copy(z = null)
            val n = (32 + (abs(s) / length * 256).toInt()) and 0x7FFFFFFE // even
            val h = s / n
            var sn = 0.0
            var se = 0.0
            for (i in 0..n) {
                val w = when { i == 0 || i == n -> 1.0; i % 2 == 1 -> 4.0; else -> 2.0 }
                val a = heading(i * h)
                sn += w * cos(a)
                se += w * sin(a)
            }
            return Coord(start.n + sn * h / 3, start.e + se * h / 3)
        }

        override val end: Coord get() = centreAt(length)

        override fun locate(p: Coord): Pair<Double, Double> {
            // Coarse scan, then golden-section refinement on the nearest stretch.
            val steps = 64
            var best = 0.0
            var bestD = Double.MAX_VALUE
            for (i in 0..steps) {
                val s = length * i / steps
                val d = centreAt(s).horizontalDistanceTo(p)
                if (d < bestD) { bestD = d; best = s }
            }
            var lo = (best - length / steps).coerceAtLeast(0.0)
            var hi = (best + length / steps).coerceAtMost(length)
            val g = 0.6180339887498949
            repeat(60) {
                val a = hi - g * (hi - lo)
                val b = lo + g * (hi - lo)
                if (centreAt(a).horizontalDistanceTo(p) < centreAt(b).horizontalDistanceTo(p)) hi = b else lo = a
            }
            val s = (lo + hi) / 2
            val c = centreAt(s)
            val az = Math.toRadians(azimuthAt(s))
            val dn = p.n - c.n
            val de = p.e - c.e
            val along = dn * cos(az) + de * sin(az)
            val offset = de * cos(az) - dn * sin(az)
            return (s + along) to offset
        }
    }
}

/** Station and offset of a point relative to an alignment. */
public data class StationOffset(public val station: Double, public val offset: Double, public val onAlignment: Boolean)

/** A chain of horizontal elements with stationing starting at [startStation]. */
public data class HorizontalAlignment(public val elements: List<HElement>, public val startStation: Double = 0.0) {
    init {
        require(elements.isNotEmpty()) { "An alignment needs at least one element" }
    }

    public val length: Double = elements.sumOf { it.length }
    public val endStation: Double get() = startStation + length

    private val starts: DoubleArray = DoubleArray(elements.size).also { a ->
        var acc = startStation
        elements.forEachIndexed { i, e -> a[i] = acc; acc += e.length }
    }

    /** Station where each element starts. */
    public fun elementStations(): List<Double> = starts.toList()

    private fun elementAt(station: Double): Int {
        for (i in elements.indices.reversed()) if (station >= starts[i] - 1e-9) return i
        return 0
    }

    public fun pointAt(station: Double, offset: Double = 0.0): Coord {
        val i = elementAt(station)
        return elements[i].pointAt(station - starts[i], offset)
    }

    public fun azimuthAt(station: Double): Double {
        val i = elementAt(station)
        return elements[i].azimuthAt(station - starts[i])
    }

    /**
     * Station and offset of [p]: the nearest point on any element. Points beyond either end
     * get stations outside the alignment and [StationOffset.onAlignment] false.
     */
    public fun locate(p: Coord): StationOffset {
        var best: StationOffset? = null
        var bestDist = Double.MAX_VALUE
        val lastIndex = elements.size - 1
        elements.forEachIndexed { i, e ->
            val (s, o) = e.locate(p)
            // The first element extends backwards and the last forwards; others are clamped to their ends.
            val lo = if (i == 0) Double.NEGATIVE_INFINITY else 0.0
            val hi = if (i == lastIndex) Double.POSITIVE_INFINITY else e.length
            val (station, offset, dist) = if (s in lo..hi) {
                Triple(starts[i] + s, o, abs(o))
            } else {
                val endS = s.coerceIn(0.0, e.length)
                val d = e.centreAt(endS).horizontalDistanceTo(p)
                Triple(starts[i] + endS, sideOf(e, endS, p) * d, d)
            }
            if (dist < bestDist - 1e-12) {
                bestDist = dist
                best = StationOffset(station, offset, station >= startStation - 1e-6 && station <= endStation + 1e-6)
            }
        }
        return best!!
    }

    private fun sideOf(e: HElement, s: Double, p: Coord): Double {
        val c = e.centreAt(s)
        val az = Math.toRadians(e.azimuthAt(s))
        val cross = (p.e - c.e) * cos(az) - (p.n - c.n) * sin(az)
        return if (cross >= 0) 1.0 else -1.0
    }
}

/** A vertical point of intersection, with the length of the symmetric parabolic curve on it. */
public data class Pvi(public val station: Double, public val elevation: Double, public val curveLength: Double = 0.0)

/** Vertical alignment: grades between PVIs, symmetric parabolic curves at them. */
public data class VerticalProfile(public val pvis: List<Pvi>) {
    init {
        require(pvis.size >= 2) { "A profile needs at least two PVIs" }
        require(pvis.zipWithNext().all { (a, b) -> b.station > a.station }) { "PVI stations must increase" }
    }

    private fun grade(i: Int): Double = (pvis[i + 1].elevation - pvis[i].elevation) / (pvis[i + 1].station - pvis[i].station)

    /** Grade (rise per unit run) at [station]. */
    public fun gradeAt(station: Double): Double {
        for (j in 1 until pvis.size - 1) {
            val l = pvis[j].curveLength
            if (l <= 0) continue
            val bvc = pvis[j].station - l / 2
            if (station in bvc..(bvc + l)) {
                val g1 = grade(j - 1); val g2 = grade(j)
                return g1 + (g2 - g1) * (station - bvc) / l
            }
        }
        return grade(segment(station))
    }

    public fun elevationAt(station: Double): Double {
        for (j in 1 until pvis.size - 1) {
            val l = pvis[j].curveLength
            if (l <= 0) continue
            val bvc = pvis[j].station - l / 2
            if (station in bvc..(bvc + l)) {
                val g1 = grade(j - 1); val g2 = grade(j)
                val zBvc = pvis[j].elevation - g1 * l / 2
                val x = station - bvc
                return zBvc + g1 * x + (g2 - g1) / (2 * l) * x * x
            }
        }
        val i = segment(station)
        return pvis[i].elevation + grade(i) * (station - pvis[i].station)
    }

    private fun segment(station: Double): Int {
        for (i in 0 until pvis.size - 1) if (station <= pvis[i + 1].station) return i
        return pvis.size - 2
    }

    public val startStation: Double get() = pvis.first().station
    public val endStation: Double get() = pvis.last().station
}

public data class Alignment(
    public val name: String,
    public val horizontal: HorizontalAlignment,
    public val vertical: VerticalProfile? = null,
) {
    /** Design elevation at [station], if the profile covers it. */
    public fun elevationAt(station: Double): Double? =
        vertical?.takeIf { station >= it.startStation - 1e-9 && station <= it.endStation + 1e-9 }?.elevationAt(station)

    /** Point at station/offset with the profile elevation (cross slope not modelled: same as centreline). */
    public fun pointAt(station: Double, offset: Double = 0.0): Coord =
        horizontal.pointAt(station, offset).copy(z = elevationAt(station))

    public companion object {
        /** Formats a station the way plans print it: 12+34.56 (feet) or 1+234.567 (metres). */
        public fun formatStation(station: Double, metric: Boolean): String {
            val per = if (metric) 1000.0 else 100.0
            val neg = station < 0
            val a = abs(station)
            val hundreds = (a / per).toLong()
            val rest = a - hundreds * per
            val restText = if (metric) "%07.3f".format(java.util.Locale.US, rest) else "%05.2f".format(java.util.Locale.US, rest)
            return (if (neg) "-" else "") + hundreds + "+" + restText
        }

        /** Builds a horizontal alignment from tangent points and arc radii at the interior PIs (no spirals). */
        public fun fromPis(pis: List<Coord>, radii: List<Double>, startStation: Double = 0.0): HorizontalAlignment {
            require(pis.size >= 2 && radii.size == pis.size - 2) { "Give a radius (0 for none) at each interior PI" }
            val out = ArrayList<HElement>()
            var from = pis.first()
            for (i in 1 until pis.size - 1) {
                val pi = pis[i]
                val azIn = Angles.azimuth(pis[i - 1], pi)
                val azOut = Angles.azimuth(pi, pis[i + 1])
                val defl = Angles.difference(azIn, azOut)
                val r = radii[i - 1]
                if (r <= 0 || abs(defl) < 1e-9) { out += HElement.Line(LineSegment(from, pi)); from = pi; continue }
                val t = r * kotlin.math.tan(Math.toRadians(abs(defl)) / 2)
                val pc = polar(pi, Angles.reverse(azIn), t)
                val pt = polar(pi, azOut, t)
                val cw = defl > 0
                val center = polar(pc, azIn + if (cw) 90.0 else -90.0, r)
                if (hypot(pc.n - from.n, pc.e - from.e) > 1e-9) out += HElement.Line(LineSegment(from, pc))
                out += HElement.Arc(ArcSegment(pc, pt, center, cw))
                from = pt
            }
            out += HElement.Line(LineSegment(from, pis.last()))
            return HorizontalAlignment(out, startStation)
        }
    }
}
