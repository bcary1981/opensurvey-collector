// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.survey

import org.opensurvey.core.nmea.FixQuality

/**
 * Acceptance rules for a measurement method, like a survey style in other collectors.
 * Every limit is per epoch except [maxHorizontalSpreadMeters], which checks the whole set.
 * A null limit means "not checked".
 */
public data class SurveyStyle(
    public val name: String,
    /** Accepted epochs to average. */
    public val epochs: Int,
    public val allowedFixes: Set<FixQuality> = setOf(FixQuality.RTK_FIXED),
    /** 1σ horizontal limit from GST, metres. */
    public val maxHorizontalSigma: Double? = 0.02,
    /** 1σ vertical limit from GST, metres. */
    public val maxVerticalSigma: Double? = 0.03,
    public val maxPdop: Double? = 6.0,
    public val maxCorrectionAgeSeconds: Double? = 10.0,
    public val minSatellites: Int? = 5,
    /**
     * Require GST precisions from the same epoch as the position. Off only for receivers that
     * can't output GST; then the precision limits above are skipped.
     */
    public val requirePrecision: Boolean = true,
    /**
     * Discard collected epochs if the fix drops to float/autonomous mid-measurement.
     * A new initialisation can land on a different integer solution, so mixing the two is unsafe.
     */
    public val restartOnFixLoss: Boolean = true,
    /** Largest allowed horizontal distance of any epoch from the mean, metres. */
    public val maxHorizontalSpreadMeters: Double? = null,
    public val maxVerticalSpreadMeters: Double? = null,
    /** Give up after this many consecutive rejected epochs (about seconds at 1 Hz). */
    public val maxConsecutiveRejections: Int = 60,
) {
    init {
        require(name.isNotBlank()) { "Style needs a name" }
        require(epochs >= 1) { "At least one epoch is required" }
        require(allowedFixes.isNotEmpty()) { "At least one fix type must be allowed" }
        require(maxConsecutiveRejections >= 1)
    }

    public companion object {
        public val TOPO: SurveyStyle = SurveyStyle(name = "Topo", epochs = 3)

        public val RAPID: SurveyStyle = SurveyStyle(
            name = "Rapid point",
            epochs = 1,
            maxHorizontalSigma = 0.03,
            maxVerticalSigma = 0.05,
        )

        public val OBSERVED_CONTROL: SurveyStyle = SurveyStyle(
            name = "Observed control",
            epochs = 180,
            maxHorizontalSigma = 0.015,
            maxVerticalSigma = 0.02,
            maxPdop = 4.0,
            maxCorrectionAgeSeconds = 5.0,
            minSatellites = 7,
            maxHorizontalSpreadMeters = 0.02,
            maxVerticalSpreadMeters = 0.03,
            maxConsecutiveRejections = 120,
        )

        public val PRESETS: List<SurveyStyle> = listOf(TOPO, RAPID, OBSERVED_CONTROL)
    }
}
