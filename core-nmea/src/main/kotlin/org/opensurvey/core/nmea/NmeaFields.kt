// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.nmea

import java.time.LocalDate
import java.time.LocalTime

/**
 * Field-level conversions. Every function returns null for an empty or
 * malformed field rather than throwing: receivers routinely send empty
 * fields while they have no fix, and one bad field must not drop the epoch.
 */
internal object NmeaFields {

    fun double(s: String): Double? = if (s.isEmpty()) null else s.toDoubleOrNull()

    fun int(s: String): Int? = if (s.isEmpty()) null else s.toIntOrNull()

    /** `ddmm.mmmm` + `N`/`S` to signed decimal degrees. */
    fun latitude(value: String, hemisphere: String): Double? =
        angle(value, hemisphere, degreeDigits = 2, max = 90.0, negative = "S", positive = "N")

    /** `dddmm.mmmm` + `E`/`W` to signed decimal degrees. */
    fun longitude(value: String, hemisphere: String): Double? =
        angle(value, hemisphere, degreeDigits = 3, max = 180.0, negative = "W", positive = "E")

    private fun angle(
        value: String,
        hemisphere: String,
        degreeDigits: Int,
        max: Double,
        negative: String,
        positive: String,
    ): Double? {
        if (value.isEmpty()) return null
        val dot = value.indexOf('.').let { if (it < 0) value.length else it }
        // Degrees are everything before the two minute digits that precede the decimal point.
        val degEnd = dot - 2
        if (degEnd < 1 || degEnd > degreeDigits) return null
        val degrees = value.substring(0, degEnd).toIntOrNull() ?: return null
        val minutes = value.substring(degEnd).toDoubleOrNull() ?: return null
        if (minutes < 0.0 || minutes >= 60.0) return null
        val magnitude = degrees + minutes / 60.0
        if (magnitude > max) return null
        return when (hemisphere) {
            positive -> magnitude
            negative -> -magnitude
            else -> null
        }
    }

    /** `hhmmss`, `hhmmss.s`, `hhmmss.ss`... to a LocalTime (UTC), keeping fractional seconds. */
    fun utcTime(s: String): LocalTime? {
        if (s.length < 6) return null
        val h = s.substring(0, 2).toIntOrNull() ?: return null
        val m = s.substring(2, 4).toIntOrNull() ?: return null
        val sec = s.substring(4).toDoubleOrNull() ?: return null
        if (h !in 0..23 || m !in 0..59 || sec < 0.0 || sec >= 61.0) return null
        val whole = sec.toInt().coerceAtMost(59) // leap second folds into :59
        val nanos = Math.round((sec - sec.toInt()) * 1_000_000_000.0).coerceIn(0, 999_999_999).toInt()
        return LocalTime.of(h, m, whole, nanos)
    }

    /** RMC `ddmmyy` to a LocalDate. Two-digit years map to 1980..2079 (GPS era). */
    fun date(s: String): LocalDate? {
        if (s.length != 6) return null
        val d = s.substring(0, 2).toIntOrNull() ?: return null
        val mo = s.substring(2, 4).toIntOrNull() ?: return null
        val yy = s.substring(4, 6).toIntOrNull() ?: return null
        val year = if (yy >= 80) 1900 + yy else 2000 + yy
        return runCatching { LocalDate.of(year, mo, d) }.getOrNull()
    }
}
