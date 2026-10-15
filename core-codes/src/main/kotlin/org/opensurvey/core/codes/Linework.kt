// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.codes

/** One feature named in a code field, with the control words that followed it. */
public data class CodeToken(
    /** The code as typed, without the string number (e.g. "EP" from "EP1"). */
    public val code: String,
    /** String number: "EP1" and "EP2" are separate lines. Empty when none was typed. */
    public val string: String,
    public val controls: Set<String>,
    /** Library entry, or null for a free code. */
    public val feature: FeatureCode?,
) {
    /** Identifies one line: code plus string number. */
    public val key: String get() = code.uppercase() + "#" + string
}

public data class ParsedCodes(public val features: List<CodeToken>, public val unknownControls: List<String>)

/**
 * Splits a code field such as "EP1 ST BC2 POC" into features and their control words.
 *
 * A word that is a library code (optionally followed by digits for the string number) starts a
 * new feature; a control word applies to the feature before it. Codes are matched longest
 * first, so a library with both "EP" and "EP1" keeps "EP1" as its own code.
 */
public object CodeParser {
    public fun parse(field: String, library: FeatureLibrary?): ParsedCodes {
        val controls = (library?.control ?: ControlCodes()).all
        val out = ArrayList<CodeToken>()
        val orphans = ArrayList<String>()
        for (word in field.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }) {
            val upper = word.uppercase()
            if (upper in controls) {
                if (out.isEmpty()) orphans += word
                else out[out.lastIndex] = out.last().let { it.copy(controls = it.controls + upper) }
                continue
            }
            val exact = library?.find(word)
            if (exact != null) {
                out += CodeToken(exact.code, "", emptySet(), exact)
                continue
            }
            val m = Regex("^(.*?)(\\d+)$").matchEntire(word)
            val base = m?.groupValues?.get(1)?.takeIf { it.isNotEmpty() }
            val baseFeature = base?.let { library?.find(it) }
            out += if (baseFeature != null) CodeToken(baseFeature.code, m.groupValues[2], emptySet(), baseFeature)
            else CodeToken(word, "", emptySet(), null)
        }
        return ParsedCodes(out, orphans)
    }
}

/** A coded point in measurement order. Coordinates in the job's grid. */
public data class CodedPoint(public val name: String, public val n: Double, public val e: Double, public val z: Double?, public val codeField: String)

public enum class VertexKind {
    /** An ordinary vertex: the line may change direction here. */
    LINE,
    /** POL: on a straight run between its neighbours. */
    ON_LINE,
    /** PI outside a curve: an angle point. */
    CORNER,
    /** POC: the curve begins. */
    ARC_START,
    /** A point on the curve. */
    ON_ARC,
    /** MP: the midpoint shot that defines the curve. */
    MID_ARC,
    /** PI inside a curve: the tangents' intersection, used to build the curve and not drawn. */
    ARC_PI,
    /** PT: the curve ends. */
    ARC_END,
}

public data class Vertex(public val point: CodedPoint, public val kind: VertexKind)

/** A built line or polygon. Curves are marked on their vertices: POC, points on it (MP, PI), PT. */
public data class Linework(
    public val code: String,
    public val string: String,
    public val type: FeatureType,
    public val vertices: List<Vertex>,
    public val closed: Boolean,
)

/**
 * Turns coded points into lines and polygons, the way a crew codes in the field:
 *
 * - Points with the same line code and string number join in measurement order.
 * - A start word begins a fresh string (any open one with that code and number ends first).
 * - An end word adds the point and finishes the string; a close word also joins back to the start.
 * - An arc-start word marks the start of a curve; every point until the arc-end word lies on it.
 * - A point may carry several codes ("EP1 BC1"); each feeds its own string.
 * - Polygon codes close automatically when their string ends.
 * Strings with a single point are dropped (nothing to draw).
 */
public object LineworkBuilder {
    public fun build(points: List<CodedPoint>, library: FeatureLibrary): List<Linework> {
        val c = library.control
        val open = LinkedHashMap<String, MutableList<Vertex>>()
        val inArc = HashMap<String, Boolean>()
        val meta = HashMap<String, CodeToken>()
        val done = ArrayList<Linework>()

        fun finish(key: String, closed: Boolean) {
            val v = open.remove(key) ?: return
            inArc.remove(key)
            val t = meta.getValue(key)
            val type = t.feature?.type ?: FeatureType.LINE
            if (v.size >= 2) done += Linework(t.code, t.string, type, v.toList(), closed || type == FeatureType.POLYGON)
        }

        for (p in points) {
            for (t in CodeParser.parse(p.codeField, library).features) {
                val f = t.feature ?: continue
                if (f.type == FeatureType.POINT) continue
                val key = t.key
                val ctl = t.controls
                if (c.start.uppercase() in ctl) finish(key, closed = false)
                meta[key] = t
                val list = open.getOrPut(key) { mutableListOf() }
                val arcOpen = inArc[key] == true
                fun has(word: String) = word.uppercase() in ctl
                val kind = when {
                    // A POC while a curve is open ends that curve and starts the next (compound or reverse curve).
                    has(c.arcStart) -> { inArc[key] = true; VertexKind.ARC_START }
                    has(c.arcEnd) && arcOpen -> { inArc[key] = false; VertexKind.ARC_END }
                    arcOpen && has(c.pi) -> VertexKind.ARC_PI
                    arcOpen && has(c.midCurve) -> VertexKind.MID_ARC
                    arcOpen -> VertexKind.ON_ARC
                    has(c.pi) -> VertexKind.CORNER
                    has(c.pointOnLine) -> VertexKind.ON_LINE
                    else -> VertexKind.LINE
                }
                list += Vertex(p, kind)
                when {
                    c.close.uppercase() in ctl -> finish(key, closed = true)
                    c.end.uppercase() in ctl -> finish(key, closed = false)
                }
            }
        }
        open.keys.toList().forEach { finish(it, closed = false) }
        return done
    }
}
