// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.io

import org.opensurvey.core.codes.CodedPoint
import org.opensurvey.core.codes.FeatureLibrary
import org.opensurvey.core.codes.FeatureType
import org.opensurvey.core.codes.Linework
import org.opensurvey.core.codes.LineworkBuilder
import org.opensurvey.core.codes.Vertex
import org.opensurvey.core.codes.VertexKind
import org.opensurvey.core.cogo.Angles
import org.opensurvey.core.cogo.ArcSegment
import org.opensurvey.core.cogo.Coord
import org.opensurvey.core.survey.JobPoint
import org.opensurvey.core.survey.LengthUnit
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.tan

/**
 * Everything an export needs: the points (grid in the job unit), the linework built from their
 * codes, and how to place grid positions on the globe for the geographic formats.
 */
public class ExportData(
    public val jobName: String,
    /** Points in measurement order. */
    public val points: List<JobPoint>,
    public val linework: List<Linework>,
    public val unit: LengthUnit?,
    /** EPSG code the grid matches exactly, if known. */
    public val epsg: Int?,
    /** Grid (northing, easting) in the job unit to (latitude, longitude); null without a coordinate system. */
    public val toLatLon: ((Double, Double) -> Pair<Double, Double>?)?,
    public val library: FeatureLibrary?,
) {
    /** Points that have grid coordinates (the rest can't go in a grid export). */
    public val gridPoints: List<JobPoint> get() = points.filter { it.hasGrid }
    public val pointsWithoutGrid: List<String> get() = points.filter { !it.hasGrid }.map { it.name }

    public companion object {
        /** Builds linework from the points' codes. Points are taken in measurement order. */
        public fun build(
            jobName: String,
            points: List<JobPoint>,
            library: FeatureLibrary?,
            unit: LengthUnit?,
            epsg: Int?,
            toLatLon: ((Double, Double) -> Pair<Double, Double>?)?,
        ): ExportData {
            val ordered = points.sortedBy { it.storedAt }
            val lines = if (library == null) emptyList() else LineworkBuilder.build(
                ordered.filter { it.hasGrid }.map { CodedPoint(it.name, it.northing!!, it.easting!!, it.elevation, it.code) },
                library,
            )
            return ExportData(jobName, ordered, lines, unit, epsg, toLatLon, library)
        }
    }
}

/** A vertex of a drawable path. [bulge] describes the segment to the next vertex (0 = straight). */
public data class PathVertex(public val n: Double, public val e: Double, public val z: Double?, public val bulge: Double, public val name: String)

/**
 * Arc pieces of a path, as found in the codes: drawn vertices [startIndex] to [endIndex] (indices
 * into [LineGeometry.drawn]) lie on one circle.
 */
public data class ArcRun(public val startIndex: Int, public val endIndex: Int, public val arc: ArcSegment, public val definedBy: CurveDefinition)

/** What fixed a curve's circle. */
public enum class CurveDefinition { PI, MIDPOINT, POINT_ON_CURVE }

/** Something about a line's coding a crew should look at. Distances in the job unit. */
public data class LineworkIssue(public val line: String, public val point: String, public val message: String, public val misclosure: Double? = null)

public object LineGeometry {
    /** The vertices that are drawn: a PI inside a curve is construction only. */
    public fun drawn(line: Linework): List<Vertex> = line.vertices.filter { it.kind != VertexKind.ARC_PI }

    private val inside = setOf(VertexKind.ON_ARC, VertexKind.MID_ARC, VertexKind.ARC_PI)

    /** One curve in the full vertex list: POC at [start], PT (or the next POC, or the last point) at [end]. */
    private data class Span(val start: Int, val end: Int, val terminated: Boolean)

    private fun spans(v: List<Vertex>): List<Span> {
        val out = ArrayList<Span>()
        var i = 0
        while (i < v.size) {
            if (v[i].kind != VertexKind.ARC_START) { i++; continue }
            var j = i + 1
            while (j < v.size && v[j].kind in inside) j++
            val terminated = j < v.size && (v[j].kind == VertexKind.ARC_END || v[j].kind == VertexKind.ARC_START)
            var end = if (terminated) j else j - 1
            while (end > i && v[end].kind == VertexKind.ARC_PI) end-- // an open curve can't end on its PI
            out += Span(i, end, terminated)
            i = if (terminated && v[j].kind == VertexKind.ARC_START) j else maxOf(end, i + 1)
        }
        return out
    }

    private fun c(x: Vertex) = Coord(x.point.n, x.point.e, x.point.z)

    /**
     * The circle of one curve, in order of preference:
     * - a PI: tangent at the POC towards the PI, through the PT (the classic PC–PI–PT curve);
     * - an MP: through POC, MP and PT;
     * - otherwise the middle shot on the curve.
     * A curve with only its two ends is drawn straight.
     */
    private fun circle(v: List<Vertex>, s: Span): Pair<ArcSegment, CurveDefinition>? {
        if (s.end - s.start < 1) return null
        val a = c(v[s.start]); val b = c(v[s.end])
        val between = (s.start + 1 until s.end).map { v[it] }
        between.firstOrNull { it.kind == VertexKind.ARC_PI }?.let { pi ->
            return tangentArc(a, c(pi), b)?.let { it to CurveDefinition.PI }
        }
        between.firstOrNull { it.kind == VertexKind.MID_ARC }?.let { mp ->
            return ArcSegment.throughThreePoints(a, c(mp), b)?.let { it to CurveDefinition.MIDPOINT }
        }
        val on = between.filter { it.kind == VertexKind.ON_ARC }
        if (on.isEmpty()) return null
        return ArcSegment.throughThreePoints(a, c(on[on.size / 2]), b)?.let { it to CurveDefinition.POINT_ON_CURVE }
    }

    /** Arc leaving [a] towards [pi] and passing through [b]. Null when b is on the tangent. */
    internal fun tangentArc(a: Coord, pi: Coord, b: Coord): ArcSegment? {
        val tn = pi.n - a.n; val te = pi.e - a.e
        val t = kotlin.math.hypot(tn, te)
        if (t < 1e-9) return null
        // Left normal of the tangent (x = east, y = north): (−te, tn)/t in (e, n).
        val ln = te / t; val le = -tn / t
        val dn = b.n - a.n; val de = b.e - a.e
        val dot = ln * dn + le * de
        if (abs(dot) < 1e-9 * (1 + dn * dn + de * de)) return null
        val r = (dn * dn + de * de) / (2 * dot) // signed: > 0 centre to the left
        val center = Coord(a.n + r * ln, a.e + r * le)
        return ArcSegment(a, b, center, clockwise = r < 0)
    }

    /**
     * The circles of a line's curves, with indices into [drawn]. A POC while a curve is open ends
     * that curve and starts the next, so compound and reverse curves need no PT in between.
     */
    public fun arcs(line: Linework): List<ArcRun> {
        val v = line.vertices
        val drawnIndex = IntArray(v.size)
        var k = 0
        for (i in v.indices) drawnIndex[i] = if (v[i].kind == VertexKind.ARC_PI) -1 else k++
        return spans(v).mapNotNull { s ->
            circle(v, s)?.let { (arc, how) -> ArcRun(drawnIndex[s.start], drawnIndex[s.end], arc, how) }
        }
    }

    /**
     * Checks a crew can act on before leaving the site, at [tolerance] in the job unit:
     * POL points off the straight between their neighbours, PTs off the tangent from the PI
     * (unequal tangent lengths), curve shots off the circle, and curves that can't be drawn.
     */
    public fun checks(line: Linework, tolerance: Double): List<LineworkIssue> {
        val name = line.code + if (line.string.isNotEmpty()) line.string else ""
        val v = line.vertices
        val d = drawn(line)
        val out = ArrayList<LineworkIssue>()
        for ((i, x) in d.withIndex()) {
            if (x.kind != VertexKind.ON_LINE) continue
            if (i == 0 || i == d.lastIndex) {
                out += LineworkIssue(name, x.point.name, "Point on line at the end of the line: nothing to check it against")
                continue
            }
            val off = offsetFromChord(c(d[i - 1]), c(d[i + 1]), c(x))
            if (abs(off) > tolerance) out += LineworkIssue(name, x.point.name, "Point on line is off the straight between ${d[i - 1].point.name} and ${d[i + 1].point.name}", off)
        }
        for (s in spans(v)) {
            val poc = v[s.start].point.name
            if (!s.terminated) out += LineworkIssue(name, poc, "Curve from $poc has no PT; it ends at ${v[s.end].point.name}")
            val fit = circle(v, s)
            if (fit == null) {
                out += LineworkIssue(name, poc, "Curve from $poc has no MP, PI or shot on the curve, or they are in line; drawn straight")
                continue
            }
            val (arc, how) = fit
            if (how == CurveDefinition.PI) {
                val pi = (s.start + 1 until s.end).map { v[it] }.first { it.kind == VertexKind.ARC_PI }
                val t1 = c(pi).horizontalDistanceTo(c(v[s.start]))
                val t2 = c(pi).horizontalDistanceTo(c(v[s.end]))
                if (abs(t1 - t2) > tolerance) out += LineworkIssue(name, v[s.end].point.name, "PT is not tangent to the PI ${pi.point.name}: tangents differ", t2 - t1)
            }
            for (k in s.start + 1 until s.end) {
                val x = v[k]
                if (x.kind == VertexKind.ARC_PI) continue
                val off = arc.center.horizontalDistanceTo(c(x)) - arc.radius
                if (abs(off) > tolerance) out += LineworkIssue(name, x.point.name, "Shot is off the curve (radius ${"%.3f".format(java.util.Locale.US, arc.radius)})", off)
            }
        }
        return out
    }

    /** Checks for every line. */
    public fun checks(lines: List<Linework>, tolerance: Double): List<LineworkIssue> = lines.flatMap { checks(it, tolerance) }

    private fun offsetFromChord(a: Coord, b: Coord, p: Coord): Double {
        val dn = b.n - a.n; val de = b.e - a.e
        val len = kotlin.math.hypot(dn, de)
        if (len < 1e-12) return p.horizontalDistanceTo(a)
        // Positive right of travel a → b.
        return ((p.e - a.e) * dn - (p.n - a.n) * de) / len
    }

    /** The line as a path with DXF-style bulges (positive = counter-clockwise seen from above). */
    public fun path(line: Linework): List<PathVertex> {
        val v = drawn(line)
        val bulges = DoubleArray(v.size)
        for (run in arcs(line)) {
            for (k in run.startIndex until run.endIndex) {
                val delta = sweep(run.arc, Coord(v[k].point.n, v[k].point.e), Coord(v[k + 1].point.n, v[k + 1].point.e))
                bulges[k] = tan(Math.toRadians(delta) / 4) * if (run.arc.clockwise) -1 else 1
            }
        }
        return v.mapIndexed { i, x -> PathVertex(x.point.n, x.point.e, x.point.z, bulges[i], x.point.name) }
    }

    /** Angle swept from [a] to [b] around the arc's centre in the arc's own direction, degrees. */
    private fun sweep(arc: ArcSegment, a: Coord, b: Coord): Double {
        val az0 = Angles.azimuth(arc.center, a)
        val az1 = Angles.azimuth(arc.center, b)
        return if (arc.clockwise) Angles.normalize(az1 - az0) else Angles.normalize(az0 - az1)
    }

    /**
     * The path as straight pieces, arcs broken into chords of at most [maxStepDeg]. Elevations
     * are interpolated along each arc piece.
     */
    public fun densify(path: List<PathVertex>, closed: Boolean, maxStepDeg: Double = 5.0): List<Coord> {
        if (path.isEmpty()) return emptyList()
        val out = ArrayList<Coord>()
        val n = path.size
        val last = if (closed) n else n - 1
        for (i in 0 until last) {
            val a = path[i]
            val b = path[(i + 1) % n]
            out += Coord(a.n, a.e, a.z)
            if (abs(a.bulge) < 1e-12) continue
            // Sweep angle = 4 atan(bulge); centre from chord geometry.
            val theta = 4 * kotlin.math.atan(a.bulge)
            val steps = ceil(Math.toDegrees(abs(theta)) / maxStepDeg).toInt().coerceAtLeast(1)
            val chordE = b.e - a.e
            val chordN = b.n - a.n
            val chord = kotlin.math.hypot(chordE, chordN)
            if (chord < 1e-12) continue
            val r = chord / (2 * kotlin.math.sin(abs(theta) / 2))
            val h = r * kotlin.math.cos(abs(theta) / 2) // centre's distance from the chord midpoint
            // Unit normal to the left of the chord (x = east, y = north): a CCW arc has its centre on the left.
            val nx = -chordN / chord
            val ny = chordE / chord
            val sign = if (theta > 0) 1 else -1
            val cx = (a.e + b.e) / 2 + sign * nx * h
            val cy = (a.n + b.n) / 2 + sign * ny * h
            val start = kotlin.math.atan2(a.n - cy, a.e - cx)
            for (s in 1 until steps) {
                val t = s.toDouble() / steps
                val ang = start + theta * t
                val z = if (a.z != null && b.z != null) a.z + (b.z - a.z) * t else null
                out += Coord(cy + r * kotlin.math.sin(ang), cx + r * kotlin.math.cos(ang), z)
            }
        }
        if (!closed) path.last().let { out += Coord(it.n, it.e, it.z) } else path.first().let { out += Coord(it.n, it.e, it.z) }
        return out
    }

    public fun isClosed(line: Linework): Boolean = line.closed || line.type == FeatureType.POLYGON
}

/** The attribute text exports carry: code then name=value pairs. */
internal fun description(p: JobPoint): String = buildList {
    if (p.code.isNotBlank()) add(p.code.trim())
    p.attributes.entries.sortedBy { it.key }.forEach { (k, v) -> if (v.isNotBlank()) add("$k=${v.trim()}") }
}.joinToString(" ")

internal fun xml(s: String): String = buildString(s.length) {
    for (c in s) when (c) {
        '&' -> append("&amp;"); '<' -> append("&lt;"); '>' -> append("&gt;")
        '"' -> append("&quot;"); '\'' -> append("&apos;")
        else -> if (c < ' ' && c != '\n' && c != '\t' && c != '\r') append(' ') else append(c)
    }
}
