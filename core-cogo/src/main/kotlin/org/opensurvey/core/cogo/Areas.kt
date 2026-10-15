// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.cogo

import kotlin.math.abs
import kotlin.math.sin

public data class AreaResult(public val area: Double, public val perimeter: Double, public val clockwise: Boolean)

public data class Subdivision(
    /** The new parcel, with the requested area. */
    public val parcel: List<Coord>,
    /** What is left of the original. */
    public val remainder: List<Coord>,
    /** New boundary points created on the perimeter. */
    public val newPoints: List<Coord>,
)

public object Areas {

    /** Area and perimeter of a closed figure of points (straight edges, closed automatically). */
    public fun polygon(points: List<Coord>): AreaResult {
        require(points.size >= 3) { "An area needs at least three points" }
        val segs = points.indices.map { LineSegment(points[it], points[(it + 1) % points.size]) }
        return boundary(segs)
    }

    /**
     * Area and perimeter of a closed boundary of lines and arcs, given in perimeter order.
     * Each arc adds or removes its circular segment depending on which way it bulges.
     */
    public fun boundary(segments: List<Segment>): AreaResult {
        require(segments.isNotEmpty())
        var twice = 0.0 // twice the signed area, x = east, y = north (positive = counter-clockwise)
        var perimeter = 0.0
        for (s in segments) {
            twice += s.start.e * s.end.n - s.end.e * s.start.n
            perimeter += s.length
            if (s is ArcSegment) {
                val theta = Math.toRadians(s.delta)
                val segArea = s.radius * s.radius / 2 * (theta - sin(theta))
                twice += 2 * if (s.clockwise) -segArea else segArea
            }
        }
        return AreaResult(abs(twice) / 2, perimeter, clockwise = twice < 0)
    }

    /**
     * Cuts a parcel of [area] off a straight-edged polygon with a line from the vertex at
     * [hingeIndex], walking the perimeter in the polygon's point order.
     */
    public fun subdivideFromHinge(points: List<Coord>, hingeIndex: Int, area: Double): Subdivision {
        val n = points.size
        val total = polygon(points).area
        require(area > 0 && area < total) { "The new area must be between 0 and the total area ($total)" }
        val h = points[hingeIndex]
        var cumulative = 0.0
        for (k in 1 until n - 1) {
            val a = points[(hingeIndex + k) % n]
            val b = points[(hingeIndex + k + 1) % n]
            val tri = abs(triArea(h, a, b))
            if (cumulative + tri >= area - 1e-12) {
                val t = (area - cumulative) / tri
                val p = Coord(a.n + t * (b.n - a.n), a.e + t * (b.e - a.e))
                val parcel = listOf(h) + (1..k).map { points[(hingeIndex + it) % n] } + p
                val remainder = listOf(p) + ((k + 1) until n).map { points[(hingeIndex + it) % n] } + h
                return Subdivision(parcel, remainder.distinct(), listOf(p))
            }
            cumulative += tri
        }
        error("Area not reached")
    }

    /**
     * Cuts a parcel of [area] off a straight-edged polygon with a line parallel to the edge
     * starting at [edgeIndex] (from point edgeIndex to the next), moving the line into the figure.
     */
    public fun subdivideParallel(points: List<Coord>, edgeIndex: Int, area: Double): Subdivision {
        val total = polygon(points).area
        require(area > 0 && area < total) { "The new area must be between 0 and the total area ($total)" }
        val a = points[edgeIndex]
        val b = points[(edgeIndex + 1) % points.size]
        val edge = LineSegment(a, b)
        // Inward is the side where the polygon lies: check the centroid's offset sign.
        val cn = points.sumOf { it.n } / points.size
        val ce = points.sumOf { it.e } / points.size
        val inward = if (edge.project(Coord(cn, ce)).offset >= 0) 1.0 else -1.0
        val maxDepth = points.maxOf { inward * edge.project(it).offset }

        fun clipped(depth: Double): List<Coord> = clip(points) { inward * edge.project(it).offset <= depth }
        var lo = 0.0
        var hi = maxDepth
        repeat(200) {
            val mid = (lo + hi) / 2
            val c = clipped(mid)
            val got = if (c.size >= 3) polygon(c).area else 0.0
            if (got < area) lo = mid else hi = mid
            if (hi - lo < 1e-10 * (1 + maxDepth)) return@repeat
        }
        val depth = (lo + hi) / 2
        val parcel = clipped(depth)
        val remainder = clip(points) { inward * edge.project(it).offset >= depth }
        val newPoints = parcel.filter { p -> points.none { it.horizontalDistanceTo(p) < 1e-9 } }
        return Subdivision(parcel, remainder, newPoints)
    }

    private fun triArea(a: Coord, b: Coord, c: Coord): Double =
        ((b.e - a.e) * (c.n - a.n) - (c.e - a.e) * (b.n - a.n)) / 2

    /** Sutherland–Hodgman clip of a polygon against a half-plane given by [inside] (straight edges). */
    private fun clip(points: List<Coord>, inside: (Coord) -> Boolean): List<Coord> {
        val out = ArrayList<Coord>()
        for (i in points.indices) {
            val cur = points[i]
            val prev = points[(i - 1 + points.size) % points.size]
            val curIn = inside(cur); val prevIn = inside(prev)
            if (curIn) {
                if (!prevIn) out += crossing(prev, cur, inside)
                out += cur
            } else if (prevIn) {
                out += crossing(prev, cur, inside)
            }
        }
        return out
    }

    /** Point on p–q where [inside] flips, found by bisection (the boundary is a straight line). */
    private fun crossing(p: Coord, q: Coord, inside: (Coord) -> Boolean): Coord {
        var lo = 0.0; var hi = 1.0
        val pIn = inside(p)
        repeat(80) {
            val m = (lo + hi) / 2
            val c = Coord(p.n + m * (q.n - p.n), p.e + m * (q.e - p.e))
            if (inside(c) == pIn) lo = m else hi = m
        }
        val t = (lo + hi) / 2
        return Coord(p.n + t * (q.n - p.n), p.e + t * (q.e - p.e))
    }
}
