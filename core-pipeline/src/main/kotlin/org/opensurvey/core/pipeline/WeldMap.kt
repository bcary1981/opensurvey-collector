// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.pipeline

import java.time.Instant

public enum class MapKind(public val label: String) { WELD("Weld"), BEND("Bend"), LOOSE_END("Loose end") }

/** Which way the crew is working along the pipe: downstream follows the flow. */
public enum class Direction { DOWNSTREAM, UPSTREAM }

/** How the next weld ID is offered. */
public enum class WeldIdDefault { INCREASING, DECREASING, NONE }

/**
 * One weld-map record. A weld joins [jointBack] (upstream side) and [jointAhead] (downstream
 * side). A bend is in one joint ([jointAhead]); a loose end has one joint, on the side that is
 * still welded to the line. [fields] holds the extra details recorded with it (welder, date,
 * X-ray number…), named like the library attributes they fill.
 */
public data class MapRecord(
    val kind: MapKind,
    val id: String,
    val jointBack: String? = null,
    val jointAhead: String? = null,
    val fields: Map<String, String> = emptyMap(),
    /** Cut out and replaced: kept for the record, out of the sequence. */
    val cutOut: Boolean = false,
    val fix: Fix? = null,
    /** The as-built point measured on it, once surveyed. */
    val surveyedPoint: String? = null,
    val note: String = "",
) {
    public val joints: List<String> get() = listOfNotNull(jointBack, jointAhead).filter { it.isNotBlank() }
}

/** Something to tell the crew about a record before it's stored. [blocking] ones can't be stored. */
public data class MapProblem(val message: String, val blocking: Boolean = false)

/**
 * The weld map ("joint map"): which joints each weld joins, plus bends and loose ends, as a CSV.
 * Recorded while the string is welded up, before it's lowered in, so that during the as-built
 * the crew only types the weld (X-ray) number. Immutable.
 */
public class WeldMap(public val records: List<MapRecord>, public val fieldNames: List<String> = emptyList()) {
    private val byId: Map<String, MapRecord> by lazy { records.filter { !it.cutOut }.associateBy { Tally.key(it.id) } }

    /** The active (not cut-out) record with this ID. */
    public operator fun get(id: String): MapRecord? = byId[Tally.key(id)]

    public val active: List<MapRecord> get() = records.filter { !it.cutOut }

    /** Checks a record before it's stored. */
    public fun validate(r: MapRecord, tally: Tally?, replacing: String? = null): List<MapProblem> {
        val out = ArrayList<MapProblem>()
        if (r.id.isBlank()) out += MapProblem("Enter the ${r.kind.label.lowercase()} ID", blocking = true)
        get(r.id)?.takeIf { replacing == null || Tally.key(replacing) != Tally.key(it.id) }?.let {
            out += MapProblem("${r.id} is already in the weld map (${it.kind.label.lowercase()})", blocking = true)
        }
        when (r.kind) {
            MapKind.WELD -> {
                if (r.jointBack.isNullOrBlank() || r.jointAhead.isNullOrBlank()) out += MapProblem("A weld needs the joint behind and the joint ahead", blocking = true)
                else if (Tally.key(r.jointBack) == Tally.key(r.jointAhead)) out += MapProblem("The joint behind and ahead are the same joint", blocking = true)
            }
            MapKind.BEND, MapKind.LOOSE_END -> if (r.joints.size != 1) out += MapProblem("A ${r.kind.label.lowercase()} names one joint", blocking = true)
        }
        if (tally != null) for (j in r.joints) if (j !in tally) out += MapProblem("Joint $j isn't in the tally")
        // A joint has one weld behind it and one ahead of it, at most.
        val others = active.filter { it.kind == MapKind.WELD && (replacing == null || Tally.key(it.id) != Tally.key(replacing)) }
        if (r.kind == MapKind.WELD) {
            r.jointAhead?.let { j -> others.firstOrNull { it.jointAhead?.let(::jkey) == Tally.key(j) }?.let { out += MapProblem("Joint $j already has a weld behind it (${it.id})") } }
            r.jointBack?.let { j -> others.firstOrNull { it.jointBack?.let(::jkey) == Tally.key(j) }?.let { out += MapProblem("Joint $j already has a weld ahead of it (${it.id})") } }
        }
        return out
    }

    /** Adds or replaces (by [replacing] ID) a record. Throws when [validate] finds a blocking problem. */
    public fun put(r: MapRecord, tally: Tally?, replacing: String? = null): WeldMap {
        validate(r, tally, replacing).firstOrNull { it.blocking }?.let { throw IllegalArgumentException(it.message) }
        val list = records.toMutableList()
        val at = replacing?.let { id -> list.indexOfFirst { !it.cutOut && Tally.key(it.id) == Tally.key(id) } } ?: -1
        if (at >= 0) list[at] = r else list += r
        return WeldMap(list, (fieldNames + r.fields.keys).distinct())
    }

    public fun delete(id: String): WeldMap = WeldMap(records.filter { it.cutOut || Tally.key(it.id) != Tally.key(id) }, fieldNames)

    /** Marks a weld cut out. It stays listed (and reported) but leaves the sequence; its joints are free for the replacement weld. */
    public fun cutOut(id: String, note: String = ""): WeldMap {
        val r = get(id) ?: throw IllegalArgumentException("$id isn't in the weld map")
        return WeldMap(records.filter { it !== r } + r.copy(cutOut = true, note = listOf(r.note, note).filter { it.isNotBlank() }.joinToString("; ")), fieldNames)
    }

    /** Swaps a record's joint behind and ahead. */
    public fun swap(id: String): WeldMap {
        val r = get(id) ?: throw IllegalArgumentException("$id isn't in the weld map")
        return WeldMap(records.map { if (it === r) r.copy(jointBack = r.jointAhead, jointAhead = r.jointBack) else it }, fieldNames)
    }

    public fun markSurveyed(id: String, point: String?): WeldMap {
        val r = get(id) ?: return this
        return WeldMap(records.map { if (it === r) r.copy(surveyedPoint = point) else it }, fieldNames)
    }

    public fun renameJoint(old: String, new: String): WeldMap {
        fun f(j: String?) = if (j != null && Tally.key(j) == Tally.key(old)) new else j
        return WeldMap(records.map { it.copy(jointBack = f(it.jointBack), jointAhead = f(it.jointAhead)) }, fieldNames)
    }

    /** Where a joint is used: the weld behind it and the weld ahead of it. */
    public fun weldsOn(joint: String): Pair<MapRecord?, MapRecord?> {
        val k = Tally.key(joint)
        val w = active.filter { it.kind == MapKind.WELD }
        return w.firstOrNull { it.jointAhead?.let(::jkey) == k } to w.firstOrNull { it.jointBack?.let(::jkey) == k }
    }

    /**
     * What the next record should start with, after [last]: working downstream the last joint
     * ahead becomes the next joint behind (upstream, the reverse); the other joint is the next
     * one in the tally when [fromTally]; the ID steps by [idDefault].
     */
    public fun nextDefaults(last: MapRecord?, direction: Direction, idDefault: WeldIdDefault, tally: Tally?, fromTally: Boolean = false): MapRecord {
        if (last == null) return MapRecord(MapKind.WELD, "")
        val id = when (idDefault) {
            WeldIdDefault.INCREASING -> step(last.id, +1)
            WeldIdDefault.DECREASING -> step(last.id, -1)
            WeldIdDefault.NONE -> ""
        }.let { if (it.isNotEmpty() && get(it) != null) "" else it }
        val carried = when (direction) {
            Direction.DOWNSTREAM -> last.jointAhead
            Direction.UPSTREAM -> last.jointBack ?: last.jointAhead
        }?.takeIf { it.isNotBlank() && (tally == null || it in tally) }
        // The tally is taken to be in laying order: downstream the next joint follows, upstream it precedes.
        val other = if (fromTally && carried != null && tally != null) {
            (if (direction == Direction.DOWNSTREAM) tally.after(carried) else tally.before(carried))?.let { tally.id(it) }
        } else null
        return when (direction) {
            Direction.DOWNSTREAM -> MapRecord(MapKind.WELD, id, jointBack = carried, jointAhead = other)
            Direction.UPSTREAM -> MapRecord(MapKind.WELD, id, jointBack = other, jointAhead = carried)
        }
    }

    /**
     * Records in pipeline order: chains of welds linked joint to joint (each chain from its
     * upstream end), bends after the weld behind their joint, loose ends at the end of their
     * chain, then anything unlinked, then cut-outs.
     */
    public fun sequence(): List<MapRecord> {
        val welds = active.filter { it.kind == MapKind.WELD }
        val byBack = welds.groupBy { Tally.key(it.jointBack.orEmpty()) }
        val aheadKeys = welds.mapNotNull { it.jointAhead?.let(::jkey) }.toSet()
        val bends = active.filter { it.kind == MapKind.BEND }.groupBy { Tally.key(it.jointAhead ?: it.jointBack.orEmpty()) }
        val ends = active.filter { it.kind == MapKind.LOOSE_END }
        val used = LinkedHashSet<MapRecord>()
        val out = ArrayList<MapRecord>()
        fun emit(r: MapRecord) { if (used.add(r)) out += r }
        fun endsOn(joint: String?) = ends.filter { e -> joint != null && e.joints.any { Tally.key(it) == Tally.key(joint) } }
        val starts = welds.filter { Tally.key(it.jointBack.orEmpty()) !in aheadKeys }
        for (s in starts) {
            endsOn(s.jointBack).forEach(::emit)
            bends[Tally.key(s.jointBack.orEmpty())]?.forEach(::emit)
            var w: MapRecord? = s
            while (w != null && w !in used) {
                emit(w)
                bends[Tally.key(w.jointAhead.orEmpty())]?.forEach(::emit)
                val nextJoint = w.jointAhead
                w = byBack[Tally.key(nextJoint.orEmpty())]?.firstOrNull { it !in used }
                if (w == null) endsOn(nextJoint).forEach(::emit)
            }
        }
        active.forEach(::emit) // loops and unlinked records
        records.filter { it.cutOut }.forEach { out += it }
        return out
    }

    /** Next / previous record in pipeline order. */
    public fun neighbour(id: String, forward: Boolean): MapRecord? {
        val seq = sequence().filter { !it.cutOut }
        val i = seq.indexOfFirst { Tally.key(it.id) == Tally.key(id) }
        return if (i < 0) null else seq.getOrNull(if (forward) i + 1 else i - 1)
    }

    public fun toCsv(): String {
        val extra = (fieldNames + records.flatMap { it.fields.keys }).distinct()
        val rows = ArrayList<List<String>>()
        rows += listOf("TYPE", "ID", "JOINT_BACK", "JOINT_AHEAD") + extra + listOf("CUT_OUT", "SURVEYED_POINT", "NOTE", "TIME", "LAT", "LON", "HEIGHT", "NORTHING", "EASTING", "ELEVATION", "STATION")
        for (r in records) {
            val f = r.fix
            rows += listOf(r.kind.name, r.id, r.jointBack.orEmpty(), r.jointAhead.orEmpty()) + extra.map { r.fields[it].orEmpty() } + listOf(
                if (r.cutOut) "Y" else "", r.surveyedPoint.orEmpty(), r.note, f?.at?.toString().orEmpty(),
                f?.latitude?.let { "%.9f".format(java.util.Locale.US, it) }.orEmpty(), f?.longitude?.let { "%.9f".format(java.util.Locale.US, it) }.orEmpty(),
                f?.height?.let { fmt(it, 3) }.orEmpty(), f?.northing?.let { fmt(it, 3) }.orEmpty(), f?.easting?.let { fmt(it, 3) }.orEmpty(),
                f?.elevation?.let { fmt(it, 3) }.orEmpty(), f?.station?.let { fmt(it, 3) }.orEmpty(),
            )
        }
        return Csv.write(rows)
    }

    public companion object {
        private val FIXED = setOf("TYPE", "ID", "JOINT_BACK", "JOINT_AHEAD", "CUT_OUT", "SURVEYED_POINT", "NOTE", "TIME", "LAT", "LON", "HEIGHT", "NORTHING", "EASTING", "ELEVATION", "STATION")

        public fun fromCsv(text: String): WeldMap {
            val rows = Csv.parse(text)
            if (rows.isEmpty()) return WeldMap(emptyList())
            val h = rows[0].map { it.trim() }
            val extra = h.filter { it.uppercase() !in FIXED }
            fun idx(n: String) = h.indexOfFirst { it.equals(n, true) }
            val records = rows.drop(1).mapNotNull { r ->
                fun v(n: String) = idx(n).takeIf { it >= 0 }?.let { r.getOrNull(it)?.trim() }.orEmpty()
                fun d(n: String) = v(n).toDoubleOrNull()
                val id = v("ID").ifEmpty { return@mapNotNull null }
                val kind = MapKind.entries.firstOrNull { it.name.equals(v("TYPE"), true) || it.label.equals(v("TYPE"), true) } ?: MapKind.WELD
                MapRecord(
                    kind, id, v("JOINT_BACK").ifEmpty { null }, v("JOINT_AHEAD").ifEmpty { null },
                    extra.associateWith { n -> r.getOrNull(h.indexOf(n))?.trim().orEmpty() }.filterValues { it.isNotEmpty() },
                    cutOut = v("CUT_OUT").equals("Y", true), surveyedPoint = v("SURVEYED_POINT").ifEmpty { null }, note = v("NOTE"),
                    fix = runCatching { Instant.parse(v("TIME")) }.getOrNull()?.let { Fix(it, d("LAT"), d("LON"), d("HEIGHT"), d("NORTHING"), d("EASTING"), d("ELEVATION"), d("STATION")) },
                )
            }
            return WeldMap(records, extra)
        }

        /** Steps the trailing number of an ID, keeping its zero padding: W0099 → W0100, 12-005 → 12-004. Empty when there's no number. */
        public fun step(id: String, by: Int): String {
            val m = Regex("^(.*?)(\\d+)(\\D*)$").matchEntire(id.trim()) ?: return ""
            val (pre, digits, post) = m.destructured
            val n = digits.toLong() + by
            if (n < 0) return ""
            return pre + n.toString().padStart(digits.length, '0') + post
        }
    }
}
