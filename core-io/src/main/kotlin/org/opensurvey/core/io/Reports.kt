// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.io

import org.opensurvey.core.geodesy.SiteCalibration
import org.opensurvey.core.survey.JobPoint
import org.opensurvey.core.survey.PointSource
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot

/** What every report states at the top. */
public data class ReportHeader(
    public val jobName: String,
    public val generatedAt: Instant,
    /** e.g. "NAD83 / Colorado Central (US survey feet), geoid GEOID18, EPSG:2232". */
    public val coordinateSystem: String,
    public val unitSymbol: String,
    public val zone: ZoneId = ZoneId.systemDefault(),
    public val application: String = "OpenSurvey Collector",
)

/** A check shot against a stored point. Differences are measured minus stored, job unit. */
public data class CheckRow(
    public val point: String,
    public val at: Instant,
    public val dNorth: Double,
    public val dEast: Double,
    public val dElevation: Double?,
)

/**
 * Field reports as self-contained HTML: open in any browser, print or save as PDF, attach to
 * an email. No scripts, no external files.
 */
public object Reports {
    public fun survey(
        h: ReportHeader,
        points: List<JobPoint>,
        checks: List<CheckRow> = emptyList(),
        calibration: SiteCalibration? = null,
        checkTolerance: Double? = null,
        /** Linework coding checks ([LineGeometry.checks]). */
        lineworkIssues: List<LineworkIssue> = emptyList(),
    ): String = page(h, "Survey report") {
        val measured = points.count { it.source == PointSource.GNSS }
        summary(
            listOf(
                "Points" to "${points.size} (${measured} measured, ${points.size - measured} keyed, computed or imported)",
                "Check shots" to checks.size.toString(),
            ),
        )
        if (calibration != null) {
            append("<h2>Site calibration</h2>")
            summary(
                listOf(
                    "Horizontal points" to calibration.horizontalPointCount.toString(),
                    "Vertical points" to calibration.verticalPointCount.toString(),
                    "Scale" to "%.8f (%+.1f ppm)".format(Locale.US, calibration.scale, calibration.scalePpm),
                    "Rotation" to "%.6f°".format(Locale.US, calibration.rotationDeg),
                    "Vertical shift at centroid" to f(calibration.verticalShift) + " " + h.unitSymbol,
                    "Slope north / east" to "%.2f / %.2f ppm".format(Locale.US, calibration.slopeNorth * 1e6, calibration.slopeEast * 1e6),
                ),
            )
            table(
                listOf("Point", "ΔE", "ΔN", "ΔH (horiz.)", "ΔZ"),
                calibration.residuals.map { r -> listOf(r.name, f(r.dEasting), f(r.dNorthing), f(r.horizontal), f(r.dHeight)) },
                numericFrom = 1,
            )
            append("<p class=note>Residuals are local minus calibrated, ${esc(h.unitSymbol)}.</p>")
        }
        if (checks.isNotEmpty()) {
            append("<h2>Check shots</h2>")
            table(
                listOf("Point", "Time", "ΔN", "ΔE", "ΔZ", "Horizontal", "Result"),
                checks.map { c ->
                    val hz = hypot(c.dNorth, c.dEast)
                    val ok = checkTolerance?.let { hz <= it && (c.dElevation == null || abs(c.dElevation) <= it * 1.5) }
                    listOf(c.point, time(h, c.at), f(c.dNorth), f(c.dEast), f(c.dElevation), f(hz), when (ok) { null -> ""; true -> "OK"; false -> "OUT" })
                },
                numericFrom = 2,
                flagColumn = 6,
            )
            if (checkTolerance != null) append("<p class=note>OUT: horizontal over ${f(checkTolerance)} or vertical over ${f(checkTolerance * 1.5)} ${esc(h.unitSymbol)}.</p>")
        }
        if (lineworkIssues.isNotEmpty()) {
            append("<h2>Linework checks</h2>")
            table(
                listOf("Line", "Point", "Off by", "Check"),
                lineworkIssues.map { listOf(it.line, it.point, f(it.misclosure), it.message) },
                numericFrom = 2, numericTo = 2,
            )
        }
        append("<h2>Points</h2>")
        table(
            listOf("Point", "Northing", "Easting", "Elevation", "Code / attributes", "Source", "H σ (m)", "V σ (m)", "Obs"),
            points.sortedBy { it.storedAt }.map { p ->
                listOf(
                    p.name, f(p.northing), f(p.easting), f(p.elevation), description(p),
                    p.source.name.lowercase() + if (p.note.isNotBlank()) ": " + p.note else "",
                    f(p.horizontalSigma), f(p.verticalSigma), if (p.source == PointSource.GNSS) p.observationCount.toString() else "",
                )
            },
            numericFrom = 1, numericTo = 3,
        )
    }

    /**
     * Stakeout report from as-staked points (those carrying a `stake_point` or `stake_line`
     * attribute). [tolerance] flags points whose horizontal miss is larger.
     */
    public fun stakeout(h: ReportHeader, points: List<JobPoint>, tolerance: Double): String = page(h, "Stakeout report") {
        val staked = points.filter { it.attributes.containsKey("stake_point") || it.attributes.containsKey("stake_line") }.sortedBy { it.storedAt }
        val byName = points.associateBy { it.name }
        val rows = staked.map { s ->
            val a = s.attributes
            val dN = a["dN"]?.toDoubleOrNull()
            val dE = a["dE"]?.toDoubleOrNull()
            val miss = if (dN != null && dE != null) hypot(dN, dE) else a["offset"]?.toDoubleOrNull()?.let(::abs)
            val design = a["stake_point"]?.let { byName[it] }
            val ok = miss?.let { it <= tolerance }
            listOf(
                s.name, time(h, s.storedAt), a["stake_point"] ?: ("line " + a["stake_line"].orEmpty()),
                f(design?.northing), f(design?.easting), f(design?.elevation),
                a["dN"].orEmpty(), a["dE"].orEmpty(), a["station"].orEmpty(), a["offset"].orEmpty(), a["cut_fill"].orEmpty(),
                f(miss), when (ok) { null -> ""; true -> "OK"; false -> "OUT" },
            )
        }
        val out = rows.count { it.last() == "OUT" }
        summary(
            listOf(
                "Staked points" to rows.size.toString(),
                "Tolerance" to "${f(tolerance)} ${h.unitSymbol} horizontal",
                "Out of tolerance" to out.toString(),
            ),
        )
        table(
            listOf("As-staked", "Time", "Design", "Design N", "Design E", "Design Z", "ΔN", "ΔE", "Station", "Offset", "Cut(+)/Fill(−)", "Miss", "Result"),
            rows,
            numericFrom = 3, numericTo = 11,
            flagColumn = 12,
        )
        append("<p class=note>Δ = staked minus design. Cut/fill = staked ground minus design elevation (positive: cut).</p>")
    }

    // --- HTML -------------------------------------------------------------------------------

    private fun page(h: ReportHeader, title: String, body: StringBuilder.() -> Unit): String = buildString {
        append("<!doctype html><html lang=en><head><meta charset=utf-8><meta name=viewport content=\"width=device-width,initial-scale=1\">")
        append("<title>").append(esc("$title · ${h.jobName}")).append("</title><style>")
        append(
            "body{font:13px/1.4 system-ui,sans-serif;margin:16px;color:#111}h1{font-size:20px;margin:0 0 4px}" +
                "h2{font-size:15px;margin:20px 0 6px;border-bottom:1px solid #999}table{border-collapse:collapse;width:100%;margin:4px 0}" +
                "th,td{border:1px solid #bbb;padding:3px 6px;text-align:left;vertical-align:top}th{background:#eee}" +
                "td.n{text-align:right;font-family:ui-monospace,monospace;white-space:nowrap}td.out{color:#b00020;font-weight:bold}" +
                "td.ok{color:#1b7f3b}.meta{color:#444}.note{color:#555;font-size:12px}dl{display:grid;grid-template-columns:max-content auto;gap:2px 12px}" +
                "dt{font-weight:600}dd{margin:0}@media print{body{margin:0}h2{break-after:avoid}tr{break-inside:avoid}}",
        )
        append("</style></head><body>")
        append("<h1>").append(esc(title)).append("</h1>")
        append("<div class=meta>").append(esc(h.jobName)).append(" · ").append(esc(time(h, h.generatedAt)))
            .append(" · ").append(esc(h.application)).append("</div>")
        append("<div class=meta>").append(esc(h.coordinateSystem)).append("</div>")
        body()
        append("</body></html>\n")
    }

    private fun StringBuilder.summary(rows: List<Pair<String, String>>) {
        append("<dl>")
        rows.forEach { (k, v) -> append("<dt>").append(esc(k)).append("</dt><dd>").append(esc(v)).append("</dd>") }
        append("</dl>")
    }

    private fun StringBuilder.table(head: List<String>, rows: List<List<String>>, numericFrom: Int = Int.MAX_VALUE, numericTo: Int = Int.MAX_VALUE, flagColumn: Int = -1) {
        append("<table><thead><tr>")
        head.forEach { append("<th>").append(esc(it)).append("</th>") }
        append("</tr></thead><tbody>")
        for (r in rows) {
            append("<tr>")
            r.forEachIndexed { i, c ->
                val cls = when {
                    i == flagColumn && c == "OUT" -> " class=out"
                    i == flagColumn && c == "OK" -> " class=ok"
                    i in numericFrom..numericTo -> " class=n"
                    else -> ""
                }
                append("<td").append(cls).append('>').append(esc(c)).append("</td>")
            }
            append("</tr>")
        }
        append("</tbody></table>")
    }

    private fun time(h: ReportHeader, t: Instant) =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss z", Locale.US).withZone(h.zone).format(t)

    private fun f(v: Double?) = v?.let { "%.3f".format(Locale.US, it) } ?: ""

    private fun esc(s: String) = xml(s)
}
