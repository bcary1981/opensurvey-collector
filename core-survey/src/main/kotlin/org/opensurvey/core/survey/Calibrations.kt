// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.survey

import org.opensurvey.core.geodesy.CalibrationPoint
import org.opensurvey.core.geodesy.SiteCalibration

/** One calibration pair: a GNSS-measured point and the keyed point holding its local values. */
public data class CalibrationPair(
    public val measured: String,
    public val local: String,
    public val horizontal: Boolean = true,
    public val vertical: Boolean = true,
)

public sealed interface CalibrationOutcome {
    public data class Solved(public val calibration: SiteCalibration, public val warnings: List<String>) : CalibrationOutcome
    public data class Problem(public val message: String) : CalibrationOutcome
}

/**
 * Site calibration in the job: pairs are kept as a job setting and solved against the
 * projected grid (the job's system without calibration), in the job unit.
 */
public object Calibrations {
    public fun encode(pairs: List<CalibrationPair>): String =
        pairs.joinToString("\n") { listOf(it.measured, it.local, if (it.horizontal) "h" else "-", if (it.vertical) "v" else "-").joinToString("\t") }

    public fun decode(s: String?): List<CalibrationPair> = s.orEmpty().lines().mapNotNull { line ->
        val f = line.split('\t')
        if (f.size != 4 || f[0].isBlank() || f[1].isBlank()) null else CalibrationPair(f[0], f[1], f[2] == "h", f[3] == "v")
    }

    /**
     * Solves the pairs. [points] are the job's points as listed (keyed points carry their local
     * values as entered); [uncalibrated] is the job's converter without calibration.
     */
    public fun solve(pairs: List<CalibrationPair>, points: List<JobPoint>, uncalibrated: GridConverter): CalibrationOutcome {
        if (pairs.isEmpty()) return CalibrationOutcome.Problem("Add at least one pair")
        if (uncalibrated.isCalibrated) return CalibrationOutcome.Problem("Solve against the system without calibration")
        val byName = points.associateBy { it.name }
        val cps = ArrayList<CalibrationPoint>()
        val warnings = ArrayList<String>()
        for (p in pairs) {
            val m = byName[p.measured] ?: return CalibrationOutcome.Problem("No point ${p.measured}")
            val l = byName[p.local] ?: return CalibrationOutcome.Problem("No point ${p.local}")
            if (m.source != PointSource.GNSS || m.latitude == null || m.longitude == null || m.ellipsoidHeight == null) {
                return CalibrationOutcome.Problem("${p.measured} must be a point measured with GNSS")
            }
            if (l.source == PointSource.GNSS) return CalibrationOutcome.Problem("${p.local} must be a keyed or imported point with the local values")
            if (!l.hasGrid) return CalibrationOutcome.Problem("${p.local} has no grid coordinates")
            val g = uncalibrated.convert(m.latitude, m.longitude, m.ellipsoidHeight, decimalYear(m.storedAt))
            if (p.vertical && l.elevation == null) warnings += "${p.local} has no elevation: used horizontally only"
            if (p.vertical && g.heightType == HeightType.ELLIPSOIDAL) warnings += "${p.measured} has no geoid coverage: its ellipsoid height is used"
            cps += CalibrationPoint(
                name = p.measured,
                measuredEasting = g.easting, measuredNorthing = g.northing, measuredHeight = g.elevation,
                localEasting = l.easting!!, localNorthing = l.northing!!, localHeight = l.elevation,
                useHorizontal = p.horizontal, useVertical = p.vertical && l.elevation != null,
            )
        }
        if (cps.map { it.name }.toSet().size != cps.size) return CalibrationOutcome.Problem("Each measured point can be used only once")
        if (cps.none { it.useHorizontal }) return CalibrationOutcome.Problem("At least one pair must be used horizontally")
        val cal = runCatching { SiteCalibration.solve(cps) }.getOrElse { return CalibrationOutcome.Problem(it.message ?: "Calibration failed") }
        val h = cal.horizontalPointCount
        if (h == 1) warnings += "One horizontal point: a shift only, no rotation or scale. Use 3 or more points around the site."
        if (h == 2) warnings += "Two horizontal points: no redundancy, residuals will be zero. Use 3 or more."
        if (cal.verticalPointCount in 1..3) warnings += "${cal.verticalPointCount} vertical point(s): ${if (cal.verticalPointCount < 3) "a constant shift" else "an exact plane, no check"}. Use 4 or more."
        if (kotlin.math.abs(cal.scalePpm) > 1000) warnings += "Scale is %.0f ppm away from 1: check the pairs and units.".format(java.util.Locale.US, cal.scalePpm)
        return CalibrationOutcome.Solved(cal, warnings)
    }
}
