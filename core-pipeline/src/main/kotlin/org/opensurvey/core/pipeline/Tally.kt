// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.pipeline

import java.time.Instant

/** Where and when something was recorded. Grid and station are filled when the job has them. */
public data class Fix(
    val at: Instant,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val height: Double? = null,
    val northing: Double? = null,
    val easting: Double? = null,
    val elevation: Double? = null,
    val station: Double? = null,
)

/**
 * Which tally columns mean what. Only [idColumn] is required; the rest switch on checks that
 * need them (joint length against measured welds, PUP prompts, heat numbers on welds).
 */
public data class TallyColumns(
    /** Unique joint ID: the value crews write on the pipe and weld maps refer to. */
    val idColumn: String,
    /** The mill's joint or pipe number, when it isn't the unique ID. */
    val pipeNumberColumn: String? = null,
    val lengthColumn: String? = null,
    val heatColumn: String? = null,
) {
    public companion object {
        /** Picks columns by their names; the ID falls back to the first column. */
        public fun guess(columns: List<String>): TallyColumns {
            fun pick(vararg keys: String, not: List<String> = emptyList()): String? {
                val cands = columns.filter { c -> not.none { it in norm(c) } }
                return keys.firstNotNullOfOrNull { k -> cands.firstOrNull { norm(it) == k } }
                    ?: keys.firstNotNullOfOrNull { k -> cands.firstOrNull { norm(it).startsWith(k) } }
            }
            val id = pick("uniqueid", "uniquejointid", "jointid", "joint", "jointnumber", "jointno", "id", not = listOf("length", "heat", "ahead", "back", "type"))
                ?: columns.firstOrNull() ?: throw IllegalArgumentException("The tally has no columns")
            return TallyColumns(
                idColumn = id,
                pipeNumberColumn = pick("pipenumber", "pipeno", "pipeid", "millnumber", "millno", "pipe", not = listOf("size", "type", "grade", "spec")).takeIf { it != id },
                lengthColumn = pick("length", "jointlength", "lengthft", "lengthm", "len"),
                heatColumn = pick("heat", "heatnumber", "heatno"),
            )
        }
    }
}

/** One length of pipe ("joint") in the tally. [values] is keyed by tally column. */
public data class Joint(
    val values: Map<String, String>,
    val checked: Boolean = false,
    val modified: Boolean = false,
    /** For a PUP (partial unit of pipe): the joint it was cut from. */
    val pupOf: String? = null,
    /** When and where it was last checked or recorded. */
    val fix: Fix? = null,
) {
    public val isPup: Boolean get() = pupOf != null
    public operator fun get(column: String?): String? = column?.let { values[it] }?.takeIf { it.isNotBlank() }
}

/** A PUP the app offers to add when a joint was shortened by more than the minimum PUP length. */
public data class PupSuggestion(val motherId: String, val suggestedId: String, val length: Double)

/** A field where the tally and the mill manifest disagree. */
public data class ManifestDiff(val column: String, val tally: String, val manifest: String)

/**
 * The joint tally: every joint delivered to the job with its stencilled details. Read from
 * the mill manifest or built in the field, kept as a CSV a spreadsheet can open. Our status
 * columns (checked, PUP, fix) are appended with an `OS_` prefix and never touch the mill's
 * columns. Immutable: every change returns a new tally.
 */
public class Tally(
    /** The mill's / crew's columns, in file order. */
    public val columns: List<String>,
    public val joints: List<Joint>,
    public val spec: TallyColumns,
    /** A shortening longer than this offers a PUP (job unit). */
    public val minPupLength: Double = 1.0,
) {
    private val index: Map<String, Int> by lazy {
        HashMap<String, Int>().also { m -> joints.forEachIndexed { i, j -> j[spec.idColumn]?.let { m.putIfAbsent(key(it), i) } } }
    }

    init {
        require(spec.idColumn in columns) { "The ID column ${spec.idColumn} isn't in the tally" }
    }

    public fun id(j: Joint): String = j[spec.idColumn].orEmpty()
    public fun length(j: Joint): Double? = parseLength(j[spec.lengthColumn])
    public fun heat(j: Joint): String? = j[spec.heatColumn]

    public operator fun get(id: String): Joint? = index[key(id)]?.let { joints[it] }
    public operator fun contains(id: String): Boolean = key(id) in index

    /**
     * Finds joints from what a crew types: an exact ID first; otherwise every joint whose ID
     * (or mill number) ends with or contains the text, so "347" finds "J-10347".
     */
    public fun search(text: String): List<Joint> {
        val t = text.trim()
        if (t.isEmpty()) return emptyList()
        get(t)?.let { return listOf(it) }
        val k = key(t)
        val cols = listOfNotNull(spec.idColumn, spec.pipeNumberColumn)
        fun matches(j: Joint, f: (String) -> Boolean) = cols.any { c -> j[c]?.let { f(key(it)) } == true }
        joints.filter { j -> matches(j) { it == k } }.takeIf { it.isNotEmpty() }?.let { return it }
        joints.filter { j -> matches(j) { it.endsWith(k) } }.takeIf { it.isNotEmpty() }?.let { return it }
        return joints.filter { j -> matches(j) { k in it } }
    }

    /** Joints matching every non-blank field given (contains, any case): Find with several fields. */
    public fun find(fields: Map<String, String>): List<Joint> {
        val wanted = fields.filterValues { it.isNotBlank() }
        if (wanted.isEmpty()) return emptyList()
        return joints.filter { j -> wanted.all { (c, v) -> j[c]?.contains(v.trim(), ignoreCase = true) == true } }
    }

    /** The joint after [id] in file order, for "default next joint". */
    public fun after(id: String): Joint? = index[key(id)]?.let { joints.getOrNull(it + 1) }

    /** The joint before [id] in file order (working upstream). */
    public fun before(id: String): Joint? = index[key(id)]?.let { joints.getOrNull(it - 1) }

    /** Adds a joint not in the mill data. */
    public fun add(values: Map<String, String>, fix: Fix?, checked: Boolean = true): Tally {
        val id = values[spec.idColumn]?.trim().orEmpty()
        require(id.isNotEmpty()) { "Enter the joint ID" }
        require(id !in this) { "Joint $id is already in the tally" }
        val cols = columns + values.keys.filter { it !in columns && !it.startsWith(STATUS_PREFIX) }
        return copy(columns = cols, joints = joints + Joint(values.filterKeys { it in cols }, checked = checked, fix = fix))
    }

    public data class Update(val tally: Tally, val pup: PupSuggestion?)

    /**
     * Saves edits to a joint and marks it checked (with [fix] when given). If its length was
     * cut by more than [minPupLength], offers a PUP of the remainder.
     */
    public fun update(id: String, values: Map<String, String>, fix: Fix?, check: Boolean = true): Update {
        val i = index[key(id)] ?: throw IllegalArgumentException("Joint $id isn't in the tally")
        val old = joints[i]
        require(values[spec.idColumn]?.let { key(it) == key(id) } ?: true) { "Use Rename to change a joint's ID" }
        val merged = old.values + values.filterKeys { it in columns && it != spec.idColumn }
        val changed = merged != old.values
        val j = old.copy(values = merged, checked = old.checked || check, modified = old.modified || changed, fix = fix ?: old.fix)
        val oldLen = length(old)
        val newLen = length(j)
        val pup = if (oldLen != null && newLen != null && oldLen - newLen > minPupLength + 1e-9) {
            PupSuggestion(id(old), nextPupId(id(old)), oldLen - newLen)
        } else null
        return Update(copy(joints = joints.toMutableList().also { it[i] = j }), pup)
    }

    /** Marks a joint checked without changing it. */
    public fun check(id: String, fix: Fix?): Tally = update(id, emptyMap(), fix).tally

    /** Adds a PUP cut from [motherId]: the mother's details, the given ID and length. */
    public fun addPup(motherId: String, pupId: String, length: Double, fix: Fix?, overrides: Map<String, String> = emptyMap()): Tally {
        val mother = get(motherId) ?: throw IllegalArgumentException("Joint $motherId isn't in the tally")
        require(pupId.isNotBlank() && pupId !in this) { "Joint $pupId is already in the tally" }
        val values = mother.values + overrides + buildMap {
            put(spec.idColumn, pupId.trim())
            spec.lengthColumn?.let { put(it, fmt(length)) }
        }
        return copy(joints = joints + Joint(values, checked = true, pupOf = id(mother), fix = fix))
    }

    /** A free PUP name: the mother's ID with A, B, C… */
    public fun nextPupId(motherId: String): String =
        ('A'..'Z').map { "$motherId$it" }.firstOrNull { it !in this } ?: "$motherId-PUP${joints.size}"

    /** Renames a joint (weld maps referring to it are renamed by [Ledger.renameJoint]). */
    public fun rename(id: String, newId: String): Tally {
        val i = index[key(id)] ?: throw IllegalArgumentException("Joint $id isn't in the tally")
        require(newId.isNotBlank()) { "Enter the new ID" }
        require(key(newId) == key(id) || newId !in this) { "Joint $newId is already in the tally" }
        val j = joints[i]
        return copy(joints = joints.toMutableList().also { it[i] = j.copy(values = j.values + (spec.idColumn to newId.trim()), modified = true) })
    }

    /**
     * Compares a joint with the mill manifest, matched by the mill number when there is one,
     * else by ID. Only columns both files have are compared; numbers compare as numbers.
     */
    public fun compare(joint: Joint, manifest: Tally): List<ManifestDiff> {
        val key = spec.pipeNumberColumn?.let { joint[it] } ?: id(joint)
        val m = manifest.search(key).singleOrNull() ?: return listOf(ManifestDiff("(joint)", key, "not in the manifest"))
        return columns.filter { it in manifest.columns && it != spec.idColumn }.mapNotNull { c ->
            val a = joint[c].orEmpty().trim()
            val b = m[c].orEmpty().trim()
            val same = a.equals(b, ignoreCase = true) || (a.toDoubleOrNull() != null && a.toDoubleOrNull() == b.toDoubleOrNull())
            if (same || (a.isEmpty() && b.isEmpty())) null else ManifestDiff(c, a, b)
        }
    }

    public data class Stats(val joints: Int, val checked: Int, val pups: Int, val totalLength: Double?, val checkedLength: Double?)

    public fun stats(): Stats {
        val lengths = joints.map { length(it) }
        return Stats(
            joints.size, joints.count { it.checked }, joints.count { it.isPup },
            lengths.filterNotNull().takeIf { it.isNotEmpty() }?.sum(),
            joints.filter { it.checked }.mapNotNull { length(it) }.takeIf { it.isNotEmpty() }?.sum(),
        )
    }

    public fun copy(columns: List<String> = this.columns, joints: List<Joint> = this.joints, spec: TallyColumns = this.spec, minPupLength: Double = this.minPupLength): Tally =
        Tally(columns, joints, spec, minPupLength)

    /** The tally as CSV: the mill's columns, then our OS_ status columns. */
    public fun toCsv(): String {
        val rows = ArrayList<List<String>>()
        rows += columns + STATUS_COLUMNS
        for (j in joints) {
            val f = j.fix
            rows += columns.map { j.values[it].orEmpty() } + listOf(
                if (j.checked) "Y" else "", if (j.modified) "Y" else "", j.pupOf.orEmpty(),
                f?.at?.toString().orEmpty(), f?.latitude?.let { "%.9f".format(java.util.Locale.US, it) }.orEmpty(),
                f?.longitude?.let { "%.9f".format(java.util.Locale.US, it) }.orEmpty(), f?.height?.let { fmt(it, 3) }.orEmpty(),
                f?.northing?.let { fmt(it, 3) }.orEmpty(), f?.easting?.let { fmt(it, 3) }.orEmpty(), f?.elevation?.let { fmt(it, 3) }.orEmpty(),
                f?.station?.let { fmt(it, 3) }.orEmpty(),
            )
        }
        return Csv.write(rows)
    }

    public companion object {
        public const val STATUS_PREFIX: String = "OS_"
        public val STATUS_COLUMNS: List<String> = listOf(
            "OS_CHECKED", "OS_MODIFIED", "OS_PUP_OF", "OS_TIME", "OS_LAT", "OS_LON", "OS_HEIGHT", "OS_NORTHING", "OS_EASTING", "OS_ELEVATION", "OS_STATION",
        )

        internal fun key(id: String): String = jkey(id)

        /**
         * Reads a tally or a mill manifest. Columns are picked by name unless [spec] says
         * otherwise. Rows without an ID are kept only when [keepBlankIds] (a manifest waiting
         * for unique IDs); duplicate IDs are reported.
         */
        public fun fromCsv(text: String, spec: TallyColumns? = null, minPupLength: Double = 1.0, keepBlankIds: Boolean = false): Pair<Tally, List<String>> {
            val rows = Csv.parse(text)
            require(rows.isNotEmpty()) { "The file is empty" }
            val header = rows[0].map { it.trim() }
            val userCols = header.filter { !it.startsWith(STATUS_PREFIX) && it.isNotEmpty() }.distinct()
            val s = spec ?: TallyColumns.guess(userCols)
            val warnings = ArrayList<String>()
            val seen = HashSet<String>()
            val joints = ArrayList<Joint>()
            for ((n, r) in rows.drop(1).withIndex()) {
                val all = header.indices.associate { header[it] to r.getOrElse(it) { "" }.trim() }
                val id = all[s.idColumn].orEmpty()
                if (id.isEmpty() && !keepBlankIds) { warnings += "Row ${n + 2}: no ${s.idColumn}; skipped"; continue }
                if (id.isNotEmpty() && !seen.add(key(id))) { warnings += "Row ${n + 2}: joint $id repeats; the first is used"; continue }
                fun st(c: String) = all[c].orEmpty()
                fun d(c: String) = st(c).toDoubleOrNull()
                val time = runCatching { Instant.parse(st("OS_TIME")) }.getOrNull()
                joints += Joint(
                    values = userCols.associateWith { all[it].orEmpty() },
                    checked = st("OS_CHECKED").equals("Y", true),
                    modified = st("OS_MODIFIED").equals("Y", true),
                    pupOf = st("OS_PUP_OF").ifEmpty { null },
                    fix = time?.let { Fix(it, d("OS_LAT"), d("OS_LON"), d("OS_HEIGHT"), d("OS_NORTHING"), d("OS_EASTING"), d("OS_ELEVATION"), d("OS_STATION")) },
                )
            }
            return Tally(userCols, joints, s, minPupLength) to warnings
        }

        /** An empty tally with the given columns, the first being the joint ID. */
        public fun empty(columns: List<String>, minPupLength: Double = 1.0): Tally {
            val cols = columns.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            require(cols.isNotEmpty()) { "Name at least the joint ID column" }
            return Tally(cols, emptyList(), TallyColumns.guess(cols).copy(idColumn = cols[0]), minPupLength)
        }

        /** Columns a new tally starts with when the crew has no manifest. */
        public val DEFAULT_COLUMNS: List<String> = listOf(
            "Joint #", "Pipe #", "Heat #", "Length", "Size", "Wall Thickness", "Grade", "Coating", "Seam", "Manufacturer", "Comments",
        )
    }
}
