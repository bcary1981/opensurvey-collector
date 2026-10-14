// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.survey

import org.opensurvey.core.nmea.FixQuality
import java.time.Instant
import java.time.LocalTime

/** One accepted epoch, kept raw so the point can be recomputed or audited later. */
public data class ObservedEpoch(
    public val time: Instant,
    public val latitude: Double,
    public val longitude: Double,
    /** As reported by the receiver (ARP or phase centre), not reduced to the ground. */
    public val ellipsoidHeight: Double,
    public val horizontalSigma: Double?,
    public val verticalSigma: Double?,
    public val pdop: Double?,
    public val satellites: Int?,
    public val fix: FixQuality,
    public val correctionAgeSeconds: Double?,
)

/** What the crew asked for when they pressed Measure. */
public data class MeasureRequest(
    public val pointName: String,
    public val code: String = "",
    public val attributes: Map<String, String> = emptyMap(),
    public val antenna: AntennaSetup,
    public val style: SurveyStyle,
) {
    init {
        require(pointName.isNotBlank()) { "Point name is required" }
        require(pointName.length <= 32) { "Point names are limited to 32 characters" }
    }
}

/** A finished GNSS measurement, ready to store. Coordinates are geodetic (receiver datum). */
public data class MeasuredPoint(
    public val request: MeasureRequest,
    public val epochs: List<ObservedEpoch>,
    public val latitude: Double,
    public val longitude: Double,
    /** Mean reported height at the antenna reference. */
    public val antennaEllipsoidHeight: Double,
    /** [antennaEllipsoidHeight] reduced to the mark with the antenna setup. */
    public val groundEllipsoidHeight: Double,
    /** RMS of the per-epoch GST sigmas, metres. */
    public val horizontalSigma: Double?,
    public val verticalSigma: Double?,
    /** RMS scatter of the epochs about their mean, metres. */
    public val horizontalScatterRms: Double,
    public val verticalScatterRms: Double,
    public val maxHorizontalDeviation: Double,
    public val maxVerticalDeviation: Double,
    public val pdopMax: Double?,
    public val satellitesMin: Int?,
    public val worstFix: FixQuality,
    public val correctionAgeMax: Double?,
    public val baseStationId: String?,
    /** Times the collection restarted because the fix was lost. */
    public val restarts: Int,
    public val rejectedEpochs: Int,
) {
    public val startTime: Instant get() = epochs.first().time
    public val endTime: Instant get() = epochs.last().time
}

public sealed interface MeasureProgress {
    public data class Collecting(
        public val accepted: Int,
        public val required: Int,
        public val lastRejection: Rejection?,
        public val horizontalSigma: Double?,
        public val verticalSigma: Double?,
        public val restarts: Int,
    ) : MeasureProgress

    public data class Completed(public val point: MeasuredPoint) : MeasureProgress

    public data class Failed(public val reason: String) : MeasureProgress
}

/** Converts a receiver UTC time-of-day plus date into an instant. */
internal fun epochInstant(date: java.time.LocalDate, time: LocalTime): Instant =
    date.atTime(time).toInstant(java.time.ZoneOffset.UTC)
