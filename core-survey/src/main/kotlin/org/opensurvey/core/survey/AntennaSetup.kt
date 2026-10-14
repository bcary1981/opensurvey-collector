// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.survey

/**
 * How the antenna sits over the point.
 *
 * Convention (state it on the receiver too): the receiver's own antenna height is set to 0,
 * so its reported position is at the antenna reference point (ARP), or at the phase centre
 * when [phaseCenterOffsetMeters] is non-zero. The app applies the height itself, so the
 * pole height is recorded with every observation and can be corrected later.
 *
 * Ground height = reported height − phase-centre offset − [heightToArpMeters].
 */
public data class AntennaSetup(
    /** Vertical distance from the mark to the ARP (e.g. fixed pole height), metres. */
    public val heightToArpMeters: Double,
    /** Receiver-reported reference above the ARP (L1 PCO), metres; 0 when it reports the ARP. */
    public val phaseCenterOffsetMeters: Double = 0.0,
    /** Free text such as an NGS antenna code, for the record. */
    public val antennaModel: String = "",
) {
    init {
        require(heightToArpMeters in 0.0..100.0) { "Antenna height must be between 0 and 100 m" }
        require(phaseCenterOffsetMeters in -1.0..1.0) { "Phase-centre offset must be within ±1 m" }
    }

    public fun groundHeight(reportedEllipsoidHeight: Double): Double =
        reportedEllipsoidHeight - phaseCenterOffsetMeters - heightToArpMeters

    public companion object {
        /** 2 m fixed-height pole, the most common topo setup. */
        public val TWO_METER_POLE: AntennaSetup = AntennaSetup(2.0)
    }
}
