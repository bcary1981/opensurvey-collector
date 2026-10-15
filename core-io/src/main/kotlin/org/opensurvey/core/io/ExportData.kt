// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.io

import org.opensurvey.core.codes.CodedPoint
import org.opensurvey.core.codes.FeatureLibrary
import org.opensurvey.core.codes.FeatureType
import org.opensurvey.core.codes.Linework
import org.opensurvey.core.codes.LineworkBuilder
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
 * Arc pieces of a path, as found in the codes: [startIndex] to [endIndex] lie on one circle.
 */
public data class ArcRun(public val startIndex: Int, public val endIndex: Int, public val arc: ArcSegment)

public object LineGeometry {
    /**
     * The circles of a line's arcs. An arc needs a point between its start and end (the crew
     * shoots at least one on-arc point); an arc with only its two ends is drawn straight.
     */
    public fun arcs(line: Linework): List<ArcRun> {
        val v = line.vertices
        val out = ArrayList<ArcRun>()
        var i = 0
        while (i < v.size) {
            if (v[i].kind != VertexKind.ARC_START) { i++; continue }
            var j = i + 1
            while (j < v.size && v[j].kind == VertexKind.ON_ARC) j++
            val end = if (j < v.size && v[j].kind == VertexKind.ARC_END) j else j - 1
            if (end - i >= 2) {
                val mid = v[(i + end) / 2].point
                val a = v[i].point
                val b = v[end].point
                ArcSegment.throughThreePoints(Coord(a.n, a.e, a.z), Coord(mid.n, mid.e, mid.z), Coord(b.n, b.e, b.z))
                    ?.let { out += ArcRun(i, end, it) }
            }
            i = maxOf(end, i + 1)
        }
        return out
    }

    /** The line as a path with DXF-style bulges (positive = counter-clockwise seen from above). */
    public fun path(line: Linework): List<PathVertex> {
        val v = line.vertices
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
