// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.survey

/**
 * Length units. The two feet differ by 2 ppm (about 6 mm over 3 km of State Plane coordinate),
 * so they are never inferred: every job and every typed value carries its unit explicitly.
 */
public enum class LengthUnit(public val metersPerUnit: Double, public val symbol: String) {
    METER(1.0, "m"),
    INTERNATIONAL_FOOT(0.3048, "ift"),
    /** Deprecated by NIST/NGS at the end of 2022 but still in a great deal of legacy data. */
    US_SURVEY_FOOT(1200.0 / 3937.0, "sft");

    public fun toMeters(value: Double): Double = value * metersPerUnit
    public fun fromMeters(meters: Double): Double = meters / metersPerUnit
}
