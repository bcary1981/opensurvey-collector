// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.pipeline

import kotlin.math.abs
import kotlin.math.hypot

/**
 * Which feature attributes carry pipeline links. Found by name in the library ("X-Ray #",
 * "Joint# Back", "Heat# Ahead"…) so crews don't have to set them up; any can be overridden.
 */
public data class Links(
    /** The weld (or X-ray) number: typing it pulls the weld-map record. */
    val weldId: Set<String> = emptySet(),
    val jointBack: Set<String> = emptySet(),
    val jointAhead: Set<String> = emptySet(),
    /** The one joint of a bend, valve, fitting, loose end… */
    val joint: Set<String> = emptySet(),
    val heatBack: Set<String> = emptySet(),
    val heatAhead: Set<String> = emptySet(),
    val heat: Set<String> = emptySet(),
    /** Computed values written into attributes when the code has them. */
    val station: Set<String> = emptySet(),
    val offset: Set<String> = emptySet(),
    val cover: Set<String> = emptySet(),
) {
    /** A code is "on the pipe" (gets joint details and cover) when it has a weld or joint link. */
    public fun isPipeFeature(attributeNames: Collection<String>): Boolean =
        attributeNames.any { it in weldId || it in jointBack || it in jointAhead || it in joint }

    public companion object {
        public fun detect(attributeNames: Collection<String>): Links {
            val n = attributeNames.distinct().map { it to norm(it) }
            fun pick(test: (String) -> Boolean) = n.filter { test(it.second) }.map { it.first }.toSet()
            val back = listOf("back", "behind", "bk", "upstream")
            val ahead = listOf("ahead", "ah", "fwd", "forward", "downstream")
            fun side(s: String, words: List<String>) = words.any { w -> s.endsWith(w) || s.contains(w + "joint") || s.contains(w + "heat") || (w.length > 2 && w in s) }
            val joints = n.filter { it.second.startsWith("joint") || it.second.startsWith("jt") }
            val heats = n.filter { it.second.startsWith("heat") }
            return Links(
                weldId = pick { it in setOf("xray", "xraynumber", "xrayno", "xrayid", "weldid", "weldnumber", "weldno", "weld", "xraynum", "nde", "ndenumber") || it.startsWith("xray") },
                jointBack = joints.filter { side(it.second, back) }.map { it.first }.toSet(),
                jointAhead = joints.filter { side(it.second, ahead) }.map { it.first }.toSet(),
                joint = joints.filter { !side(it.second, back) && !side(it.second, ahead) && it.second in setOf("joint", "jointid", "jointnumber", "jointno", "jt", "jtno", "jointnum") }.map { it.first }.toSet(),
                heatBack = heats.filter { side(it.second, back) }.map { it.first }.toSet(),
                heatAhead = heats.filter { side(it.second, ahead) }.map { it.first }.toSet(),
                heat = heats.filter { !side(it.second, back) && !side(it.second, ahead) }.map { it.first }.toSet(),
                station = pick { it == "station" || it == "sta" || it == "stationing" || it == "chainage" },
                offset = pick { it == "offset" || it == "off" || it == "offsetfromcl" },
                cover = pick { it == "cover" || it == "depthofcover" || it == "doc" || it.startsWith("cover") || it == "coverdepth" },
            )
        }
    }
}

/** How the depth of cover is found when a point on the pipe is stored. */
public enum class CoverMethod(public val label: String) {
    OFF("Off"),
    LAST_GROUND("Last ground shot"),
    CLOSEST_GROUND("Closest ground shot"),
    SURFACE("Surface model"),
    PROFILE("Alignment profile"),
}

/** Pipeline settings for a project. Lengths in the job unit. */
public data class LedgerSettings(
    val direction: Direction = Direction.DOWNSTREAM,
    val weldIdDefault: WeldIdDefault = WeldIdDefault.INCREASING,
    /** Offer the joint after the last one in the tally. Only for lines laid in tally order: joints are usually shifted, cut and laid out of order. */
    val nextJointFromTally: Boolean = false,
    val warnJointNotInTally: Boolean = true,
    /** Measured weld-to-weld distance vs the tally length (default 0.2 m in feet or metres by job). */
    val jointLengthTolerance: Double = 0.2,
    val minPupLength: Double = 1.0,
    val coverMethod: CoverMethod = CoverMethod.CLOSEST_GROUND,
    /** Ground shots must carry this code (blank: any point not on the pipe). */
    val groundCode: String = "NG",
    /** Ground shots farther than this from the pipe point are flagged. */
    val maxGroundDistance: Double = 3.0,
    val minimumCover: Double? = null,
    /** Minimum cover by station: (from station, minimum), sorted. Overrides [minimumCover] where it applies. */
    val minimumCoverByStation: List<Pair<Double, Double>> = emptyList(),
    /** Corridor half-widths from the alignment; null = no corridor check. */
    val corridorLeft: Double? = null,
    val corridorRight: Double? = null,
    /** Pipe outside diameter, to report cover to top of pipe when shots are on the centre (0 = shots are on top). */
    val shotsToTopOfPipe: Double = 0.0,
) {
    public fun minimumCoverAt(station: Double?): Double? {
        if (station != null && minimumCoverByStation.isNotEmpty()) {
            minimumCoverByStation.lastOrNull { it.first <= station + 1e-9 }?.let { return it.second }
        }
        return minimumCover
    }
}

/** A point in the job, as the pipeline checks see it: grid in the job unit. */
public data class PipePoint(val name: String, val code: String, val n: Double, val e: Double, val z: Double?, val attributes: Map<String, String>)

/** What the checks found for a pipe point about to be stored. */
public data class AsBuiltCheck(
    /** Values for linked attributes (station, offset, cover), ready to store. */
    val computed: Map<String, String>,
    val warnings: List<String>,
    val cover: CoverResult?,
    val station: Double?,
    val offset: Double?,
    val jointLength: JointLengthResult?,
)

public data class CoverResult(val cover: Double, val groundElevation: Double, val source: String, val minimum: Double?) {
    public val belowMinimum: Boolean get() = minimum != null && cover < minimum - 1e-9
}

public data class JointLengthResult(val joint: String, val fromPoint: String, val measured: Double, val tally: Double) {
    public val difference: Double get() = measured - tally
}

/**
 * A pipeline project: the tally, the weld map and their settings, and everything the field
 * screens need from them. Immutable.
 */
public data class Ledger(
    val name: String,
    val tally: Tally?,
    val weldMap: WeldMap = WeldMap(emptyList()),
    val settings: LedgerSettings = LedgerSettings(),
) {
    /** What a typed joint number resolves to. */
    public sealed interface JointMatch {
        public data class Found(val id: String) : JointMatch
        public data class Several(val ids: List<String>) : JointMatch
        public data object None : JointMatch
    }

    /**
     * Resolves what a crew typed for a joint, since joints go in out of order: the exact ID,
     * else a unique match by mill number or last digits ("347" → J-10347). When several match,
     * joints still free on the needed side (no weld [ahead] / behind them yet) are preferred.
     */
    public fun resolveJoint(text: String, ahead: Boolean? = null): JointMatch {
        val t = tally ?: return JointMatch.None
        val q = text.trim()
        if (q.isEmpty()) return JointMatch.None
        t[q]?.let { return JointMatch.Found(t.id(it)) }
        val all = t.search(q).map(t::id)
        if (all.size <= 1) return all.firstOrNull()?.let { JointMatch.Found(it) } ?: JointMatch.None
        val free = all.filter { id ->
            val (behind, aheadWeld) = weldMap.weldsOn(id)
            when (ahead) {
                true -> behind == null // it will be the joint ahead of the new weld: no weld behind it yet
                false -> aheadWeld == null
                null -> behind == null || aheadWeld == null
            }
        }
        return if (free.size == 1) JointMatch.Found(free[0]) else JointMatch.Several(free.ifEmpty { all })
    }

    /** Cuts pipe off a joint (tally [Tally.cut]); the shortened joint keeps its welds. */
    public fun cut(id: String, cutLength: Double, keepPup: Boolean = true, pupId: String? = null, fix: Fix? = null): Pair<Ledger, CutResult> {
        val t = tally ?: throw IllegalArgumentException("Load a tally first")
        val r = t.cut(id, cutLength, keepPup, pupId, fix)
        return copy(tally = r.tally) to r
    }

    /** Renames a joint in the tally and every weld-map record that uses it. */
    public fun renameJoint(old: String, new: String): Ledger =
        copy(tally = tally?.rename(old, new), weldMap = weldMap.renameJoint(old, new))

    /**
     * Fills a pipe feature's attributes from a weld number: the joints behind and ahead from
     * the weld map, their heat numbers from the tally, and any weld detail (welder, date…) the
     * map holds under an attribute's name. Returns only what it can fill.
     */
    public fun fillFromWeld(weldId: String, attributeNames: Collection<String>, links: Links = Links.detect(attributeNames)): Map<String, String> {
        val r = weldMap[weldId] ?: return emptyMap()
        val out = LinkedHashMap<String, String>()
        r.jointBack?.let { j -> links.jointBack.forEach { out[it] = j } }
        r.jointAhead?.let { j -> links.jointAhead.forEach { out[it] = j } }
        if (r.kind != MapKind.WELD) r.joints.firstOrNull()?.let { j -> links.joint.forEach { out[it] = j } }
        val t = tally
        if (t != null) {
            r.jointBack?.let { t[it] }?.let(t::heat)?.let { h -> links.heatBack.forEach { out[it] = h } }
            r.jointAhead?.let { t[it] }?.let(t::heat)?.let { h -> links.heatAhead.forEach { out[it] = h } }
            if (r.kind != MapKind.WELD) r.joints.firstOrNull()?.let { t[it] }?.let(t::heat)?.let { h -> links.heat.forEach { out[it] = h } }
        }
        val byNorm = r.fields.entries.associate { norm(it.key) to it.value }
        for (a in attributeNames) if (a !in out && a !in links.weldId) byNorm[norm(a)]?.takeIf { it.isNotBlank() }?.let { out[a] = it }
        return out
    }

    /** Heat numbers (and the like) for a joint typed into a single-joint attribute. */
    public fun fillFromJoint(joint: String, attributeNames: Collection<String>, links: Links = Links.detect(attributeNames)): Map<String, String> {
        val t = tally ?: return emptyMap()
        val j = t[joint] ?: return emptyMap()
        val out = LinkedHashMap<String, String>()
        t.heat(j)?.let { h -> links.heat.forEach { out[it] = h } }
        return out
    }

    /**
     * The weld the crew is most likely shooting next, from the last pipe point with the same
     * code: downstream, the weld whose joint behind is that point's joint ahead.
     */
    public fun nextWeldAfter(previous: Map<String, String>, links: Links): MapRecord? {
        fun first(names: Set<String>) = names.firstNotNullOfOrNull { previous[it]?.takeIf { v -> v.isNotBlank() } }
        val welds = weldMap.active.filter { it.kind == MapKind.WELD }
        return when (settings.direction) {
            Direction.DOWNSTREAM -> first(links.jointAhead)?.let { j -> welds.firstOrNull { it.jointBack?.let(::jkey) == jkey(j) } }
            Direction.UPSTREAM -> first(links.jointBack)?.let { j -> welds.firstOrNull { it.jointAhead?.let(::jkey) == jkey(j) } }
        } ?: first(links.weldId)?.let { weldMap.neighbour(it, settings.direction == Direction.DOWNSTREAM) }?.takeIf { it.kind == MapKind.WELD }
    }

    /**
     * The checks run when a point on the pipe is stored:
     * - joint length: the distance to the weld at the other end of a joint, against its tally length;
     * - depth of cover from a ground shot, a surface or the alignment profile, against the minimum;
     * - station and offset from the alignment, and whether the point is inside the corridor.
     * [stationOffset] and [surfaceElevation] come from the job's design (null when it has none);
     * [profileElevation] gives the ground on the alignment's profile at a station.
     */
    public fun check(
        point: PipePoint,
        jobPoints: List<PipePoint>,
        links: Links,
        stationOffset: ((Double, Double) -> Pair<Double, Double>?)? = null,
        surfaceElevation: ((Double, Double) -> Double?)? = null,
        profileElevation: ((Double) -> Double?)? = null,
    ): AsBuiltCheck {
        val warnings = ArrayList<String>()
        val computed = LinkedHashMap<String, String>()
        val so = stationOffset?.invoke(point.n, point.e)
        so?.let { (s, o) ->
            links.station.forEach { computed[it] = fmt(s, 2) }
            links.offset.forEach { computed[it] = fmt(o, 2) }
            settings.corridorLeft?.let { if (o < -it - 1e-9) warnings += "Outside the corridor: ${fmt(-o - it)} left of its edge" }
            settings.corridorRight?.let { if (o > it + 1e-9) warnings += "Outside the corridor: ${fmt(o - it)} right of its edge" }
        }
        val onPipe = links.isPipeFeature(point.attributes.keys)
        val jl = if (onPipe) jointLength(point, jobPoints, links) else null
        jl?.let { if (abs(it.difference) > settings.jointLengthTolerance) warnings += "Joint ${it.joint}: ${fmt(it.measured)} measured from ${it.fromPoint}, tally says ${fmt(it.tally)} (${if (it.difference > 0) "+" else ""}${fmt(it.difference)})" }
        val cover = if (onPipe && point.z != null) cover(point, jobPoints, links, so?.first, surfaceElevation, profileElevation, warnings) else null
        cover?.let { c ->
            links.cover.forEach { computed[it] = fmt(c.cover, 2) }
            if (c.belowMinimum) warnings += "Cover ${fmt(c.cover)} is under the ${fmt(c.minimum!!)} minimum"
        }
        if (onPipe && settings.warnJointNotInTally && tally != null) {
            val js = (links.jointBack + links.jointAhead + links.joint).mapNotNull { point.attributes[it]?.takeIf { v -> v.isNotBlank() } }
            js.filter { it !in tally }.forEach { warnings += "Joint $it isn't in the tally" }
            links.weldId.mapNotNull { point.attributes[it]?.takeIf { v -> v.isNotBlank() } }.firstOrNull()?.let { w ->
                val r = weldMap[w]
                if (r == null) warnings += "Weld $w isn't in the weld map"
                else if (r.surveyedPoint != null && r.surveyedPoint != point.name) warnings += "Weld $w was already surveyed as point ${r.surveyedPoint}"
            }
        }
        return AsBuiltCheck(computed, warnings, cover, so?.first, so?.second, jl)
    }

    /** The other end of a joint of this point, measured earlier, and the distance between them. */
    public fun jointLength(point: PipePoint, jobPoints: List<PipePoint>, links: Links): JointLengthResult? {
        val t = tally ?: return null
        fun v(p: PipePoint, names: Set<String>) = names.firstNotNullOfOrNull { p.attributes[it]?.takeIf { s -> s.isNotBlank() } }
        val candidates = listOfNotNull(
            v(point, links.jointBack)?.let { j -> j to links.jointAhead },
            v(point, links.jointAhead)?.let { j -> j to links.jointBack },
        )
        for ((joint, otherSide) in candidates) {
            val len = t[joint]?.let(t::length) ?: continue
            val other = jobPoints.lastOrNull { p -> p.name != point.name && v(p, otherSide)?.let(::jkey) == jkey(joint) } ?: continue
            val h = hypot(point.n - other.n, point.e - other.e)
            val d = if (point.z != null && other.z != null) hypot(h, point.z - other.z) else h
            return JointLengthResult(joint, other.name, d, len)
        }
        return null
    }

    private fun cover(
        point: PipePoint,
        jobPoints: List<PipePoint>,
        links: Links,
        station: Double?,
        surfaceElevation: ((Double, Double) -> Double?)?,
        profileElevation: ((Double) -> Double?)?,
        warnings: MutableList<String>,
    ): CoverResult? {
        val z = point.z ?: return null
        val top = z + settings.shotsToTopOfPipe
        val min = settings.minimumCoverAt(station)
        fun isGround(p: PipePoint) = p.name != point.name && p.z != null &&
            (if (settings.groundCode.isBlank()) !links.isPipeFeature(p.attributes.keys) else p.code.split(Regex("\\s+")).any { it.equals(settings.groundCode, true) })
        return when (settings.coverMethod) {
            CoverMethod.OFF -> null
            CoverMethod.LAST_GROUND, CoverMethod.CLOSEST_GROUND -> {
                val ground = jobPoints.filter(::isGround).let { gs ->
                    if (settings.coverMethod == CoverMethod.LAST_GROUND) gs.lastOrNull()
                    else gs.minByOrNull { hypot(it.n - point.n, it.e - point.e) }
                } ?: run { warnings += "No ground shot${if (settings.groundCode.isNotBlank()) " coded ${settings.groundCode}" else ""} to compute cover from"; return null }
                val d = hypot(ground.n - point.n, ground.e - point.e)
                if (d > settings.maxGroundDistance) warnings += "Ground shot ${ground.name} is ${fmt(d)} from the pipe point (over ${fmt(settings.maxGroundDistance)})"
                CoverResult(ground.z!! - top, ground.z, "ground shot ${ground.name}", min)
            }
            CoverMethod.SURFACE -> surfaceElevation?.invoke(point.n, point.e)?.let { CoverResult(it - top, it, "surface", min) }
                ?: run { warnings += "The point is off the surface model; cover not computed"; null }
            CoverMethod.PROFILE -> station?.let { s -> profileElevation?.invoke(s) }?.let { CoverResult(it - top, it, "alignment profile", min) }
                ?: run { warnings += "No alignment profile at this point; cover not computed"; null }
        }
    }

    /** Overall progress for the status line and reports. */
    public data class Progress(val joints: Int, val checked: Int, val pups: Int, val welds: Int, val bends: Int, val looseEnds: Int, val cutOuts: Int, val surveyed: Int, val tallyLength: Double?)

    public fun progress(): Progress {
        val s = tally?.stats()
        val a = weldMap.active
        return Progress(
            s?.joints ?: 0, s?.checked ?: 0, s?.pups ?: 0,
            a.count { it.kind == MapKind.WELD }, a.count { it.kind == MapKind.BEND }, a.count { it.kind == MapKind.LOOSE_END },
            weldMap.records.count { it.cutOut }, a.count { it.surveyedPoint != null }, s?.totalLength,
        )
    }
}
