// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.survey

import org.opensurvey.core.nmea.FixQuality
import org.opensurvey.core.nmea.GnssState
import java.util.Locale

/** Why an epoch wasn't used. [message] is written for the person holding the pole. */
public sealed interface Rejection {
    public val message: String

    public data object NoPosition : Rejection {
        override val message: String = "No position"
    }
    public data class FixNotAllowed(public val fix: FixQuality) : Rejection {
        override val message: String get() = "${fix.label}: waiting for an allowed fix"
    }
    public data object NoPrecision : Rejection {
        override val message: String = "No precision for this epoch (is GST enabled?)"
    }
    public data class HorizontalPrecision(public val value: Double, public val limit: Double) : Rejection {
        override val message: String get() = "H precision ${m(value)} over ${m(limit)}"
    }
    public data class VerticalPrecision(public val value: Double, public val limit: Double) : Rejection {
        override val message: String get() = "V precision ${m(value)} over ${m(limit)}"
    }
    public data class Pdop(public val value: Double?, public val limit: Double) : Rejection {
        override val message: String get() = if (value == null) "No PDOP" else "PDOP ${"%.1f".format(Locale.US, value)} over ${"%.1f".format(Locale.US, limit)}"
    }
    public data class CorrectionAge(public val value: Double?, public val limit: Double) : Rejection {
        override val message: String get() = if (value == null) "No correction age" else "Corrections ${"%.0f".format(Locale.US, value)} s old"
    }
    public data class TooFewSatellites(public val value: Int?, public val limit: Int) : Rejection {
        override val message: String get() = "${value ?: 0} satellites, need $limit"
    }
}

private fun m(v: Double) = "%.3f m".format(Locale.US, v)

/** Applies a style's per-epoch limits. Returns the first failing rule, or null if accepted. */
public object EpochCheck {
    public fun check(s: GnssState, style: SurveyStyle): Rejection? {
        if (!s.hasPosition || s.ellipsoidHeight == null) return Rejection.NoPosition
        if (s.fixQuality !in style.allowedFixes) return Rejection.FixNotAllowed(s.fixQuality)

        if (style.requirePrecision) {
            val h = s.horizontalSigma
            val v = s.sigmaHeight
            if (!s.precisionMatchesEpoch || h == null || v == null) return Rejection.NoPrecision
            style.maxHorizontalSigma?.let { if (h > it) return Rejection.HorizontalPrecision(h, it) }
            style.maxVerticalSigma?.let { if (v > it) return Rejection.VerticalPrecision(v, it) }
        }
        style.maxPdop?.let { limit ->
            val p = s.pdop
            if (p == null || p > limit) return Rejection.Pdop(p, limit)
        }
        style.maxCorrectionAgeSeconds?.let { limit ->
            if (s.fixQuality.isRtk || s.fixQuality == FixQuality.DGPS) {
                val age = s.correctionAgeSeconds
                if (age == null || age > limit) return Rejection.CorrectionAge(age, limit)
            }
        }
        style.minSatellites?.let { limit ->
            val n = s.satellitesUsed
            if (n == null || n < limit) return Rejection.TooFewSatellites(n, limit)
        }
        return null
    }
}
