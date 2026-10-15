// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.instruments

/**
 * A laser rangefinder shot: horizontal distance, azimuth (degrees, as the device reports it,
 * usually magnetic), inclination (degrees, up positive) and slope distance, distances in metres.
 * Missing values are null (e.g. a unit without a compass).
 */
public data class LaserShot(
    public val horizontalDistance: Double?,
    public val azimuth: Double?,
    public val inclination: Double?,
    public val slopeDistance: Double?,
    public val raw: String,
) {
    /** Height difference from the laser to the target point, metres. */
    public val verticalDistance: Double?
        get() = when {
            slopeDistance != null && inclination != null -> slopeDistance * kotlin.math.sin(Math.toRadians(inclination))
            horizontalDistance != null && inclination != null -> horizontalDistance * kotlin.math.tan(Math.toRadians(inclination))
            else -> null
        }

    public val horizontal: Double?
        get() = horizontalDistance ?: if (slopeDistance != null && inclination != null) slopeDistance * kotlin.math.cos(Math.toRadians(inclination)) else null
}

/**
 * Reads laser rangefinder output in the widely used `$PLTIT,HV,…` sentence (horizontal
 * vector: HD, unit, AZ, unit, INC, unit, SD, unit), with or without a checksum. Units F (feet),
 * Y (yards) and M (metres) are converted to metres; angle units must be D (degrees).
 */
public object LaserParser {
    public fun parse(line: String): LaserShot? {
        val t = line.trim()
        if (!t.startsWith("\$PLTIT,HV,")) return null
        val star = t.lastIndexOf('*')
        val body = if (star > 0) t.substring(1, star) else t.substring(1)
        if (star > 0) {
            val given = t.substring(star + 1).take(2).toIntOrNull(16) ?: return null
            if (body.fold(0) { acc, c -> acc xor c.code } != given) return null
        }
        val f = body.split(',')
        if (f.size < 10) return null
        fun dist(v: String, u: String): Double? {
            val x = v.toDoubleOrNull() ?: return null
            return when (u.uppercase()) {
                "M" -> x
                "F" -> x * 0.3048
                "Y" -> x * 0.9144
                else -> null
            }
        }
        fun ang(v: String, u: String): Double? = if (u.uppercase() == "D") v.toDoubleOrNull() else null
        return LaserShot(dist(f[2], f[3]), ang(f[4], f[5]), ang(f[6], f[7]), dist(f[8], f[9]), t)
            .takeIf { it.horizontalDistance != null || it.slopeDistance != null }
    }
}
