// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.pipeline

import java.time.Instant

/** What a merge did, for the office to review. */
public data class MergeReport(
    val jointsAdded: Int,
    val jointsUpdated: Int,
    val recordsAdded: Int,
    val recordsUpdated: Int,
    /** Both sides changed the same joint or weld differently; the later one was kept. */
    val conflicts: List<String>,
)

/**
 * Brings crews' tallies and weld maps together into the primary set: no cloud needed, just
 * the files (email, USB, shared drive). Per joint or record the later change wins; a crew's
 * check or survey is never lost to an older copy; real disagreements are listed.
 */
public object Merge {
    public fun ledgers(primary: Ledger, crew: Ledger): Pair<Ledger, MergeReport> {
        val conflicts = ArrayList<String>()
        var added = 0; var updated = 0
        val t0 = primary.tally
        val t1 = crew.tally
        val tally = when {
            t0 == null -> t1
            t1 == null -> t0
            else -> {
                val cols = (t0.columns + t1.columns).distinct()
                val out = t0.joints.toMutableList()
                val pos = HashMap<String, Int>().also { m -> out.forEachIndexed { i, j -> m[jkey(t0.id(j))] = i } }
                for (j in t1.joints) {
                    val id = t1.id(j)
                    val i = pos[jkey(id)]
                    if (i == null) { out += j; pos[jkey(id)] = out.lastIndex; added++; continue }
                    val mine = out[i]
                    if (mine == j) continue
                    val newer = (j.fix?.at ?: Instant.MIN) > (mine.fix?.at ?: Instant.MIN)
                    val differ = cols.filter { (mine.values[it] ?: "") != (j.values[it] ?: "") }
                    if (differ.isNotEmpty() && mine.modified && j.modified) conflicts += "Joint $id: ${differ.joinToString()} differ; kept the ${if (newer) "crew's" else "primary"} values"
                    val win = if (newer) j else mine
                    out[i] = win.copy(checked = mine.checked || j.checked, modified = mine.modified || j.modified, pupOf = win.pupOf ?: mine.pupOf ?: j.pupOf, originalLength = mine.originalLength ?: j.originalLength)
                    updated++
                }
                t0.copy(columns = cols, joints = out)
            }
        }
        val recs = primary.weldMap.records.toMutableList()
        var rAdded = 0; var rUpdated = 0
        for (r in crew.weldMap.records) {
            val i = recs.indexOfFirst { jkey(it.id) == jkey(r.id) && it.cutOut == r.cutOut && it.kind == r.kind }
            if (i < 0) {
                // A weld the crew cut out replaces the primary's active copy.
                if (r.cutOut) recs.removeAll { !it.cutOut && jkey(it.id) == jkey(r.id) }
                recs += r; rAdded++; continue
            }
            val mine = recs[i]
            if (mine == r) continue
            val newer = (r.fix?.at ?: Instant.MIN) > (mine.fix?.at ?: Instant.MIN)
            if (mine.joints != r.joints && mine.fix != null && r.fix != null) conflicts += "Weld ${r.id}: joints ${mine.joints.joinToString("/")} vs ${r.joints.joinToString("/")}; kept the ${if (newer) "crew's" else "primary"}"
            val win = if (newer) r else mine
            recs[i] = win.copy(surveyedPoint = win.surveyedPoint ?: mine.surveyedPoint ?: r.surveyedPoint, fields = (if (newer) mine.fields + r.fields else r.fields + mine.fields))
            rUpdated++
        }
        val map = WeldMap(recs, (primary.weldMap.fieldNames + crew.weldMap.fieldNames).distinct())
        return primary.copy(tally = tally, weldMap = map) to MergeReport(added, updated, rAdded, rUpdated, conflicts)
    }
}
