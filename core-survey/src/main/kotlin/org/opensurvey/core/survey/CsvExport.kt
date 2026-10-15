// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.survey

import java.time.format.DateTimeFormatter
import java.util.Locale

/** CSV exports. The default is PNEZD, the format survey CAD and office software import. */
public object CsvExport {
    private val time = DateTimeFormatter.ISO_INSTANT

    public val PNEZD_HEADER: List<String> = listOf("Point Number", "Northing", "Easting", "Elevation", "Attribute")

    /** Result of a grid export: the text, plus how many points had no geoid coverage. */
    public data class Export(public val text: String, public val ellipsoidHeightPoints: List<String>)

    /**
     * PNEZD: Point Number, Northing, Easting, Elevation, Attribute, in the job's unit.
     *
     * The attribute column is the feature code followed by any attributes as `name=value`.
     * No header row by default, because most CAD point importers read the first line as a point.
     * Points are written in the order they were measured.
     */
    public fun pnezd(
        points: List<SurveyPoint>,
        converter: GridConverter,
        decimals: Int = 4,
        header: Boolean = false,
    ): Export {
        require(decimals in 0..8)
        val fmt = "%.${decimals}f"
        val sb = StringBuilder()
        if (header) sb.append(PNEZD_HEADER.joinToString(",")).append("\r\n")
        val ellipsoidOnly = mutableListOf<String>()
        for (p in points.sortedBy { it.lastObservedAt }) {
            val g = converter.convert(p)
            if (g.heightType == HeightType.ELLIPSOIDAL) ellipsoidOnly += p.name
            val row = listOf(
                p.name,
                fmt.format(Locale.US, g.northing),
                fmt.format(Locale.US, g.easting),
                fmt.format(Locale.US, g.elevation),
                attribute(p),
            )
            sb.append(row.joinToString(",") { escape(it) }).append("\r\n")
        }
        return Export(sb.toString(), ellipsoidOnly)
    }

    /**
     * PNEZD for every point in the job, measured and keyed, in the order they were stored.
     * Points without grid coordinates are left out; a keyed point without elevation gets an
     * empty elevation field.
     */
    public fun pnezdAll(points: List<JobPoint>, decimals: Int = 4, header: Boolean = false): Export {
        require(decimals in 0..8)
        val fmt = "%.${decimals}f"
        val sb = StringBuilder()
        if (header) sb.append(PNEZD_HEADER.joinToString(",")).append("\r\n")
        val ellipsoidOnly = mutableListOf<String>()
        for (p in points.filter { it.hasGrid }.sortedBy { it.storedAt }) {
            if (p.heightType == HeightType.ELLIPSOIDAL) ellipsoidOnly += p.name
            val row = listOf(
                p.name,
                fmt.format(Locale.US, p.northing),
                fmt.format(Locale.US, p.easting),
                p.elevation?.let { fmt.format(Locale.US, it) }.orEmpty(),
                attribute(p.code, p.attributes),
            )
            sb.append(row.joinToString(",") { escape(it) }).append("\r\n")
        }
        return Export(sb.toString(), ellipsoidOnly)
    }

    /** Code plus attributes, e.g. `VALVE Size=8in Material=Steel`. */
    public fun attribute(p: SurveyPoint): String = attribute(p.code, p.attributes)

    public fun attribute(code: String, attributes: Map<String, String>): String = buildList {
        if (code.isNotBlank()) add(code.trim())
        attributes.entries.sortedBy { it.key }.forEach { (k, v) -> if (v.isNotBlank()) add("$k=${v.trim()}") }
    }.joinToString(" ")

    public val GEODETIC_HEADER: List<String> = listOf(
        "Name", "Latitude", "Longitude", "EllipsoidHeight_m", "Code",
        "HPrecision_m", "VPrecision_m", "Observations", "ObservedUTC",
    )

    /** Geodetic CSV: latitude, longitude and ellipsoid height in the receiver's datum, metres. */
    public fun geodetic(points: List<SurveyPoint>): String {
        val sb = StringBuilder()
        sb.append(GEODETIC_HEADER.joinToString(",")).append("\r\n")
        for (p in points.sortedBy { it.lastObservedAt }) {
            val row = listOf(
                p.name,
                "%.10f".format(Locale.US, p.latitude),
                "%.10f".format(Locale.US, p.longitude),
                "%.4f".format(Locale.US, p.ellipsoidHeight),
                p.code,
                p.horizontalSigma?.let { "%.4f".format(Locale.US, it) }.orEmpty(),
                p.verticalSigma?.let { "%.4f".format(Locale.US, it) }.orEmpty(),
                p.observationCount.toString(),
                time.format(p.lastObservedAt),
            )
            sb.append(row.joinToString(",") { escape(it) }).append("\r\n")
        }
        return sb.toString()
    }

    /** RFC 4180 quoting: wrap fields with commas, quotes or line breaks; double the quotes. */
    public fun escape(field: String): String =
        if (field.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) {
            "\"" + field.replace("\"", "\"\"") + "\""
        } else field
}
