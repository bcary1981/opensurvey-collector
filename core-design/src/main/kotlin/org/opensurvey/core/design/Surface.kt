// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.design

import org.opensurvey.core.cogo.Coord
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Cut and fill volumes (positive numbers) and the plan areas involved, in the job unit. */
public data class Volumes(public val cut: Double, public val fill: Double, public val cutArea: Double, public val fillArea: Double) {
    public val net: Double get() = cut - fill
}

/**
 * A triangulated surface (TIN). Vertices carry elevations; triangles index into them.
 * Elevation lookups use a bin grid, so they stay fast for tens of thousands of triangles.
 */
public class Surface(
    public val name: String,
    public val vertices: List<Coord>,
    public val triangles: List<IntArray>,
) {
    init {
        require(vertices.all { it.z != null }) { "Every surface vertex needs an elevation" }
        require(triangles.all { t -> t.size == 3 && t.all { it in vertices.indices } }) { "Bad triangle index" }
    }

    private val minN = vertices.minOf { it.n }
    private val minE = vertices.minOf { it.e }
    private val maxN = vertices.maxOf { it.n }
    private val maxE = vertices.maxOf { it.e }
    private val cells = max(1, sqrt(triangles.size.toDouble()).toInt())
    private val cellN = max((maxN - minN) / cells, 1e-9)
    private val cellE = max((maxE - minE) / cells, 1e-9)
    private val bins: Array<MutableList<Int>> = Array(cells * cells) { mutableListOf() }

    init {
        triangles.forEachIndexed { idx, t ->
            val ns = t.map { vertices[it].n }
            val es = t.map { vertices[it].e }
            for (r in bin(ns.min(), cellN, minN)..bin(ns.max(), cellN, minN))
                for (c in bin(es.min(), cellE, minE)..bin(es.max(), cellE, minE)) bins[r * cells + c] += idx
        }
    }

    private fun bin(v: Double, size: Double, origin: Double) = floor((v - origin) / size).toInt().coerceIn(0, cells - 1)

    public val bounds: DoubleArray get() = doubleArrayOf(minN, minE, maxN, maxE)

    /** Plan area of the surface. */
    public val area: Double get() = triangles.sumOf { abs(signedArea(vertices[it[0]], vertices[it[1]], vertices[it[2]])) }

    /** Elevation at a plan position, or null outside the surface. */
    public fun elevationAt(n: Double, e: Double): Double? {
        if (n < minN - 1e-9 || n > maxN + 1e-9 || e < minE - 1e-9 || e > maxE + 1e-9) return null
        for (idx in bins[bin(n, cellN, minN) * cells + bin(e, cellE, minE)]) {
            val t = triangles[idx]
            val a = vertices[t[0]]; val b = vertices[t[1]]; val c = vertices[t[2]]
            val d = (b.e - a.e) * (c.n - a.n) - (b.n - a.n) * (c.e - a.e)
            if (abs(d) < 1e-15) continue
            val w1 = ((e - a.e) * (c.n - a.n) - (n - a.n) * (c.e - a.e)) / d
            val w2 = ((b.e - a.e) * (n - a.n) - (b.n - a.n) * (e - a.e)) / d
            val w0 = 1 - w1 - w2
            if (w0 >= -1e-9 && w1 >= -1e-9 && w2 >= -1e-9) return w0 * a.z!! + w1 * b.z!! + w2 * c.z!!
        }
        return null
    }

    /** Exact cut and fill of this surface against the level plane at [elevation]. */
    public fun volumesAgainstElevation(elevation: Double): Volumes {
        var cut = 0.0; var fill = 0.0; var cutA = 0.0; var fillA = 0.0
        for (t in triangles) {
            val p = t.map { vertices[it] }
            val d = p.map { it.z!! - elevation }
            // Integrate the positive and negative parts of the linear height function separately.
            for ((poly, sign) in listOf(clip(p, d, true) to 1, clip(p, d, false) to -1)) {
                if (poly.size < 3) continue
                for (k in 1 until poly.size - 1) {
                    val a = abs(signedArea(poly[0].first, poly[k].first, poly[k + 1].first))
                    val v = a * (poly[0].second + poly[k].second + poly[k + 1].second) / 3
                    if (sign > 0) { cut += v; cutA += a } else { fill += -v; fillA += a }
                }
            }
        }
        return Volumes(cut, fill, cutA, fillA)
    }

    /**
     * Cut and fill of this surface (e.g. existing ground) against [design] on a grid of
     * [spacing]: cut where this surface is above the design. Only where both surfaces exist.
     */
    public fun volumesAgainst(design: Surface, spacing: Double): Volumes {
        require(spacing > 0) { "Grid spacing must be positive" }
        val n0 = max(minN, design.minN); val n1 = min(maxN, design.maxN)
        val e0 = max(minE, design.minE); val e1 = min(maxE, design.maxE)
        var cut = 0.0; var fill = 0.0; var cutA = 0.0; var fillA = 0.0
        val cell = spacing * spacing
        var n = n0 + spacing / 2
        while (n < n1) {
            var e = e0 + spacing / 2
            while (e < e1) {
                val a = elevationAt(n, e)
                val b = design.elevationAt(n, e)
                if (a != null && b != null) {
                    val dz = a - b
                    if (dz > 0) { cut += dz * cell; cutA += cell } else if (dz < 0) { fill += -dz * cell; fillA += cell }
                }
                e += spacing
            }
            n += spacing
        }
        return Volumes(cut, fill, cutA, fillA)
    }

    public companion object {
        /** Builds a surface from points by Delaunay triangulation (points closer than 1 mm in plan are merged). */
        public fun fromPoints(name: String, points: List<Coord>): Surface {
            val unique = ArrayList<Coord>()
            val seen = HashSet<Pair<Long, Long>>()
            for (p in points) {
                require(p.z != null) { "Every surface point needs an elevation" }
                if (seen.add(Math.round(p.n * 1000) to Math.round(p.e * 1000))) unique += p
            }
            require(unique.size >= 3) { "A surface needs at least three points with elevations" }
            return Surface(name, unique, Delaunay.triangulate(unique))
        }

        internal fun signedArea(a: Coord, b: Coord, c: Coord): Double =
            ((b.e - a.e) * (c.n - a.n) - (c.e - a.e) * (b.n - a.n)) / 2

        /** The part of a triangle where the height difference is ≥ 0 (or ≤ 0), with the differences at its corners. */
        private fun clip(p: List<Coord>, d: List<Double>, positive: Boolean): List<Pair<Coord, Double>> {
            val out = ArrayList<Pair<Coord, Double>>()
            fun inside(v: Double) = if (positive) v >= 0 else v <= 0
            for (i in 0..2) {
                val j = (i + 1) % 3
                if (inside(d[i])) out += p[i] to d[i]
                if ((d[i] > 0 && d[j] < 0) || (d[i] < 0 && d[j] > 0)) {
                    val t = d[i] / (d[i] - d[j])
                    out += Coord(p[i].n + t * (p[j].n - p[i].n), p[i].e + t * (p[j].e - p[i].e)) to 0.0
                }
            }
            return out
        }
    }
}

/** Bowyer–Watson Delaunay triangulation in plan (northing, easting). */
public object Delaunay {
    public fun triangulate(points: List<Coord>): List<IntArray> {
        val n = points.size
        val minN = points.minOf { it.n }; val maxN = points.maxOf { it.n }
        val minE = points.minOf { it.e }; val maxE = points.maxOf { it.e }
        val span = max(maxN - minN, maxE - minE).coerceAtLeast(1.0)
        val midN = (minN + maxN) / 2; val midE = (minE + maxE) / 2
        // Work relative to the centre for numerical stability with State Plane-sized numbers.
        val xs = DoubleArray(n + 3); val ys = DoubleArray(n + 3)
        for (i in 0 until n) { xs[i] = points[i].e - midE; ys[i] = points[i].n - midN }
        xs[n] = -20 * span; ys[n] = -10 * span
        xs[n + 1] = 20 * span; ys[n + 1] = -10 * span
        xs[n + 2] = 0.0; ys[n + 2] = 20 * span

        data class Tri(val a: Int, val b: Int, val c: Int, val cx: Double, val cy: Double, val r2: Double)
        fun tri(a: Int, b: Int, c: Int): Tri {
            val ax = xs[a]; val ay = ys[a]; val bx = xs[b]; val by = ys[b]; val cx = xs[c]; val cy = ys[c]
            val d = 2 * (ax * (by - cy) + bx * (cy - ay) + cx * (ay - by))
            if (abs(d) < 1e-18) return Tri(a, b, c, 0.0, 0.0, Double.MAX_VALUE)
            val ux = ((ax * ax + ay * ay) * (by - cy) + (bx * bx + by * by) * (cy - ay) + (cx * cx + cy * cy) * (ay - by)) / d
            val uy = ((ax * ax + ay * ay) * (cx - bx) + (bx * bx + by * by) * (ax - cx) + (cx * cx + cy * cy) * (bx - ax)) / d
            return Tri(a, b, c, ux, uy, (ax - ux) * (ax - ux) + (ay - uy) * (ay - uy))
        }

        var tris = mutableListOf(tri(n, n + 1, n + 2))
        for (i in 0 until n) {
            val x = xs[i]; val y = ys[i]
            val bad = ArrayList<Tri>()
            val keep = ArrayList<Tri>(tris.size + 2)
            for (t in tris) {
                val dx = x - t.cx; val dy = y - t.cy
                if (dx * dx + dy * dy <= t.r2 * (1 + 1e-12)) bad += t else keep += t
            }
            // Boundary of the cavity: edges used by exactly one bad triangle.
            val edges = HashMap<Long, IntArray>()
            for (t in bad) for ((u, v) in listOf(t.a to t.b, t.b to t.c, t.c to t.a)) {
                val key = min(u, v).toLong() * (n + 3) + max(u, v)
                if (edges.remove(key) == null) edges[key] = intArrayOf(u, v)
            }
            for (e in edges.values) keep += tri(e[0], e[1], i)
            tris = keep
        }
        return tris.filter { it.a < n && it.b < n && it.c < n }
            .filter { t ->
                // Drop slivers with (numerically) zero area.
                abs((xs[t.b] - xs[t.a]) * (ys[t.c] - ys[t.a]) - (xs[t.c] - xs[t.a]) * (ys[t.b] - ys[t.a])) > 1e-12
            }
            .map { intArrayOf(it.a, it.b, it.c) }
    }
}
