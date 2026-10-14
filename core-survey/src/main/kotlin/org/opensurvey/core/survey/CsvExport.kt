// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.survey

import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Geodetic CSV export: latitude, longitude and ellipsoid height in the receiver's datum.
 * Grid (State Plane, UTM, local) exports arrive with the coordinate-system milestone.
 */
public object CsvExport {
    private val time = DateTimeFormatter.ISO_INSTANT

    public val GEODETIC_HEADER: List<String> = listOf(
        "Name", "Latitude", "Longitude", "EllipsoidHeight_m", "Code",
        "HPrecision_m", "VPrecision_m", "Observations", "ObservedUTC",
    )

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
