// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.survey

import java.time.Duration
import java.time.Instant
import kotlin.math.hypot

/**
 * Decides when continuous topo stores the next point: after the rod has moved [distanceMeters]
 * horizontally from the last stored point, after [interval] has passed, or whichever comes
 * first when both are set. Distances are measured on the ellipsoid, so it works before the
 * job has a coordinate system.
 */
public class ContinuousTrigger(
    public val distanceMeters: Double? = 5.0,
    public val interval: Duration? = null,
) {
    init {
        require(distanceMeters != null || interval != null) { "Set a distance, a time interval, or both" }
        require(distanceMeters == null || distanceMeters > 0) { "Distance must be positive" }
        require(interval == null || !interval.isNegative && !interval.isZero) { "Interval must be positive" }
    }

    private var lastLat: Double? = null
    private var lastLon: Double? = null
    private var lastTime: Instant? = null

    /** True when a point should be stored at this position and time. The first call is always true. */
    public fun isDue(latitude: Double, longitude: Double, time: Instant): Boolean {
        val lat0 = lastLat ?: return true
        val lon0 = lastLon!!
        val t0 = lastTime!!
        val byDistance = distanceMeters?.let { horizontalMeters(lat0, lon0, latitude, longitude) >= it } ?: false
        val byTime = interval?.let { Duration.between(t0, time) >= it } ?: false
        return byDistance || byTime
    }

    /** Call after a point was actually stored (a rejected epoch must not reset the trigger). */
    public fun stored(latitude: Double, longitude: Double, time: Instant) {
        lastLat = latitude
        lastLon = longitude
        lastTime = time
    }

    public fun reset() {
        lastLat = null
        lastLon = null
        lastTime = null
    }

    public companion object {
        /** One epoch per point, slightly looser precision than a static shot. */
        public val STYLE: SurveyStyle = SurveyStyle(
            name = "Continuous",
            epochs = 1,
            maxHorizontalSigma = 0.03,
            maxVerticalSigma = 0.05,
            maxConsecutiveRejections = 1_000_000,
        )

        public fun horizontalMeters(lat0: Double, lon0: Double, lat1: Double, lon1: Double): Double {
            val mid = Math.toRadians((lat0 + lat1) / 2)
            return hypot(
                (lat1 - lat0) * Geodesy.metersPerDegreeLatitude(mid),
                (lon1 - lon0) * Geodesy.metersPerDegreeLongitude(mid),
            )
        }
    }
}
