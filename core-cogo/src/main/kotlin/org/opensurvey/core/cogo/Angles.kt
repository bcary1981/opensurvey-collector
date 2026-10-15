// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.cogo

import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.floor
import kotlin.math.hypot

/**
 * A grid position. Northing first, as surveyors write it. [z] is null for 2D points.
 * Units are whatever the job uses; every routine here is unit-agnostic.
 */
public data class Coord(public val n: Double, public val e: Double, public val z: Double? = null) {
    public fun horizontalDistanceTo(o: Coord): Double = hypot(o.n - n, o.e - e)
}

/**
 * Angles in decimal degrees. Azimuths are measured clockwise from grid north, 0 ≤ az < 360.
 */
public object Angles {
    public fun normalize(deg: Double): Double {
        val r = deg % 360.0
        val v = if (r < 0) r + 360.0 else r
        return if (v >= 360.0) 0.0 else v
    }

    /** Signed difference b − a wrapped to (−180, 180]. */
    public fun difference(a: Double, b: Double): Double {
        var d = (b - a) % 360.0
        if (d <= -180.0) d += 360.0
        if (d > 180.0) d -= 360.0
        return d
    }

    public fun azimuth(from: Coord, to: Coord): Double =
        normalize(Math.toDegrees(atan2(to.e - from.e, to.n - from.n)))

    public fun reverse(az: Double): Double = normalize(az + 180.0)

    // --- DMS --------------------------------------------------------------------------------

    /** Degrees, minutes, seconds with sign applied to the whole angle. */
    public data class Dms(public val negative: Boolean, public val degrees: Int, public val minutes: Int, public val seconds: Double)

    public fun toDms(deg: Double, secondDecimals: Int = 1): Dms {
        val neg = deg < 0
        val scale = Math.pow(10.0, secondDecimals.toDouble())
        // Round once, in seconds, so 59.99" never prints as 60".
        var totalSec = Math.round(abs(deg) * 3600.0 * scale) / scale
        val d = floor(totalSec / 3600.0).toInt()
        totalSec -= d * 3600.0
        val m = floor(totalSec / 60.0 + 1e-12).toInt()
        val s = totalSec - m * 60.0
        return Dms(neg, d, m, if (abs(s) < 1e-9) 0.0 else s)
    }

    /** "123°45'06.0"" */
    public fun formatDms(deg: Double, secondDecimals: Int = 1): String {
        val v = toDms(deg, secondDecimals)
        val sec = "%0${if (secondDecimals > 0) 3 + secondDecimals else 2}.${secondDecimals}f".format(Locale.US, v.seconds)
        return "${if (v.negative) "-" else ""}${v.degrees}°${"%02d".format(v.minutes)}'$sec\""
    }

    /**
     * Parses an angle as crews type it: "123.4506" (DDD.MMSS), "123°45'06\"", "123 45 06",
     * "123-45-06" or decimal degrees with a trailing "d" ("123.7517d"). Returns decimal degrees.
     */
    public fun parse(text: String): Double? {
        val t = text.trim()
        if (t.isEmpty()) return null
        val neg = t.startsWith("-")
        val body = t.removePrefix("-").removePrefix("+").trim()
        val value: Double? = when {
            body.endsWith("d", ignoreCase = true) -> body.dropLast(1).trim().toDoubleOrNull()
            body.any { it == '°' || it == '\'' || it == '"' || it == ' ' || it == '-' } -> {
                val parts = body.split('°', '\'', '"', ' ', '-').filter { it.isNotBlank() }
                if (parts.isEmpty() || parts.size > 3) null else {
                    val d = parts[0].toDoubleOrNull()
                    val m = parts.getOrNull(1)?.toDoubleOrNull() ?: 0.0
                    val s = parts.getOrNull(2)?.toDoubleOrNull() ?: 0.0
                    if (d == null || m !in 0.0..<60.0 || s !in 0.0..<60.0) null else d + m / 60 + s / 3600
                }
            }
            else -> fromDddMmss(body)
        }
        return value?.let { if (neg) -it else it }
    }

    /** DDD.MMSSss, the calculator convention: 123.4506 = 123°45'06". */
    public fun fromDddMmss(s: String): Double? {
        val dot = s.indexOf('.')
        val d = (if (dot < 0) s else s.substring(0, dot)).toIntOrNull() ?: return null
        val frac = if (dot < 0) "" else s.substring(dot + 1)
        if (frac.any { !it.isDigit() }) return null
        val padded = frac.padEnd(4, '0')
        val m = padded.substring(0, 2).toInt()
        val sec = (padded.substring(2, 4) + "." + padded.substring(4).ifEmpty { "0" }).toDouble()
        if (m >= 60 || sec >= 60) return null
        return d + m / 60.0 + sec / 3600.0
    }

    // --- Quadrant bearings ------------------------------------------------------------------

    /** Azimuth to a quadrant bearing such as "N 45°30'15.0" E". */
    public fun formatBearing(az: Double, secondDecimals: Int = 1): String {
        val a = normalize(az)
        val (ns, angle, ew) = when {
            a <= 90.0 -> Triple("N", a, "E")
            a <= 180.0 -> Triple("S", 180.0 - a, "E")
            a <= 270.0 -> Triple("S", a - 180.0, "W")
            else -> Triple("N", 360.0 - a, "W")
        }
        return "$ns ${formatDms(angle, secondDecimals)} $ew"
    }

    /** Parses "N45-30-15E", "S 12°00'00\" W", "n45.3015w" into an azimuth. */
    public fun parseBearing(text: String): Double? {
        val t = text.trim().uppercase()
        if (t.length < 3) return null
        val ns = t.first()
        val ew = t.last()
        if (ns !in "NS" || ew !in "EW") return null
        val angle = parse(t.substring(1, t.length - 1).trim()) ?: return null
        if (angle !in 0.0..90.0) return null
        return normalize(
            when ("$ns$ew") {
                "NE" -> angle
                "SE" -> 180.0 - angle
                "SW" -> 180.0 + angle
                else -> 360.0 - angle
            },
        )
    }
}
