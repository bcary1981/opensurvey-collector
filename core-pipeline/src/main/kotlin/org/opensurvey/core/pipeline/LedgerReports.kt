// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.pipeline

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** A pipe point as measured, for the as-built report. */
public data class AsBuiltRow(val point: String, val code: String, val n: Double?, val e: Double?, val z: Double?, val attributes: Map<String, String>)

/**
 * Pipeline reports as self-contained HTML (open anywhere, print to PDF): tally, weld map in
 * pipeline order, and the as-built with the joint details behind and ahead of every weld.
 */
public object LedgerReports {
    public fun tally(l: Ledger, generated: Instant, zone: ZoneId = ZoneId.systemDefault()): String {
        val t = l.tally ?: return page(l, "Tally report", generated, zone) { append("<p>No tally loaded.</p>") }
        val p = l.progress()
        return page(l, "Tally report", generated, zone) {
            summary(
                "Joints" to p.joints.toString(), "Checked" to "${p.checked} of ${p.joints}", "PUPs" to p.pups.toString(),
                "Total length" to (p.tallyLength?.let { fmt(it) } ?: "–"), "Mapped in welds" to t.joints.count { j -> l.weldMap.weldsOn(t.id(j)).let { it.first != null || it.second != null } }.toString(),
            )
            val head = t.columns + listOf("Checked", "PUP of", "Length before cut", "Weld behind", "Weld ahead", "Recorded")
            table(head, t.joints.map { j ->
                val (behind, ahead) = l.weldMap.weldsOn(t.id(j))
                t.columns.map { j.values[it].orEmpty() } + listOf(if (j.checked) "✓" else "", j.pupOf.orEmpty(), if (j.pupOf == null) j.originalLength?.let { fmt(it) }.orEmpty() else "", behind?.id.orEmpty(), ahead?.id.orEmpty(), j.fix?.at?.let { time(it, zone) }.orEmpty())
            }, flag = { row -> row[t.columns.size].isEmpty() })
        }
    }

    public fun weldMap(l: Ledger, generated: Instant, zone: ZoneId = ZoneId.systemDefault()): String {
        val t = l.tally
        val seq = l.weldMap.sequence()
        val fields = l.weldMap.fieldNames
        return page(l, "Weld map report", generated, zone) {
            val p = l.progress()
            summary("Welds" to p.welds.toString(), "Bends" to p.bends.toString(), "Loose ends" to p.looseEnds.toString(), "Cut out" to p.cutOuts.toString(), "Surveyed" to "${p.surveyed} of ${p.welds + p.bends + p.looseEnds}")
            val head = listOf("Type", "ID", "Joint behind", "Heat behind", "Joint ahead", "Heat ahead") + fields + listOf("Surveyed as", "Station", "Recorded", "Note")
            table(head, seq.map { r ->
                fun heat(j: String?) = j?.let { t?.get(it) }?.let { t?.heat(it) }.orEmpty()
                listOf(r.kind.label + if (r.cutOut) " (cut out)" else "", r.id, r.jointBack.orEmpty(), heat(r.jointBack), r.jointAhead.orEmpty(), heat(r.jointAhead)) +
                    fields.map { r.fields[it].orEmpty() } + listOf(r.surveyedPoint.orEmpty(), r.fix?.station?.let { fmt(it) }.orEmpty(), r.fix?.at?.let { time(it, zone) }.orEmpty(), r.note)
            }, flag = { it[0].contains("cut out") })
        }
    }

    /** Every pipe point with its weld and the full tally record of the joint behind and ahead. */
    public fun asBuilt(l: Ledger, rows: List<AsBuiltRow>, links: Links, generated: Instant, zone: ZoneId = ZoneId.systemDefault()): String {
        val t = l.tally
        val cols = t?.columns.orEmpty().filter { it != t?.spec?.idColumn }
        return page(l, "As-built pipe report", generated, zone) {
            summary("Pipe points" to rows.size.toString(), "Welds surveyed" to "${l.progress().surveyed} of ${l.progress().welds}")
            val head = listOf("Point", "Code", "Northing", "Easting", "Elevation", "Weld", "Joint behind") + cols.map { "Behind: $it" } + listOf("Joint ahead") + cols.map { "Ahead: $it" } + listOf("Cover", "Station")
            table(head, rows.map { r ->
                fun first(names: Set<String>) = names.firstNotNullOfOrNull { r.attributes[it]?.takeIf { v -> v.isNotBlank() } }.orEmpty()
                val jb = first(links.jointBack).ifEmpty { first(links.joint) }
                val ja = first(links.jointAhead)
                fun details(j: String) = cols.map { c -> t?.get(j)?.values?.get(c).orEmpty() }
                listOf(r.point, r.code, r.n?.let { fmt(it, 3) }.orEmpty(), r.e?.let { fmt(it, 3) }.orEmpty(), r.z?.let { fmt(it, 3) }.orEmpty(), first(links.weldId), jb) +
                    details(jb) + listOf(ja) + details(ja) + listOf(first(links.cover), first(links.station))
            })
        }
    }

    private fun page(l: Ledger, title: String, generated: Instant, zone: ZoneId, body: StringBuilder.() -> Unit): String = buildString {
        append("<!doctype html><html><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">")
        append("<title>").append(esc("$title – ${l.name}")).append("</title><style>")
        append("body{font-family:system-ui,-apple-system,Segoe UI,Roboto,Arial,sans-serif;margin:24px;color:#14202b}h1{font-size:20px;margin:0 0 4px}")
        append(".sub{color:#5a6573;font-size:12px;margin-bottom:16px}table{border-collapse:collapse;font-size:11px;width:100%}")
        append("th{background:#14202b;color:#fff;text-align:left;padding:4px 6px;position:sticky;top:0}td{padding:3px 6px;border-bottom:1px solid #d0d7e2;white-space:nowrap}")
        append("tr.flag td{background:#fff4e5}.sum{display:flex;flex-wrap:wrap;gap:8px;margin-bottom:14px}.sum div{background:#eef2f7;padding:8px 12px;border-radius:6px}")
        append(".sum b{display:block;font-size:16px;color:#0b5fc5}@media print{th{position:static}}</style></head><body>")
        append("<h1>").append(esc(title)).append("</h1><div class=sub>").append(esc(l.name)).append(" · ").append(time(generated, zone)).append(" · OpenSurvey Collector Pipe Ledger</div>")
        body()
        append("</body></html>")
    }

    private fun StringBuilder.summary(vararg items: Pair<String, String>) {
        append("<div class=sum>")
        for ((k, v) in items) append("<div><b>").append(esc(v)).append("</b>").append(esc(k)).append("</div>")
        append("</div>")
    }

    private fun StringBuilder.table(head: List<String>, rows: List<List<String>>, flag: (List<String>) -> Boolean = { false }) {
        append("<table><thead><tr>")
        head.forEach { append("<th>").append(esc(it)).append("</th>") }
        append("</tr></thead><tbody>")
        for (r in rows) {
            append(if (flag(r)) "<tr class=flag>" else "<tr>")
            r.forEach { append("<td>").append(esc(it)).append("</td>") }
            append("</tr>")
        }
        append("</tbody></table>")
    }

    private fun time(t: Instant, zone: ZoneId) = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(zone).format(t)

    private fun esc(s: String) = buildString(s.length) {
        for (c in s) when (c) { '&' -> append("&amp;"); '<' -> append("&lt;"); '>' -> append("&gt;"); '"' -> append("&quot;"); else -> append(c) }
    }
}
