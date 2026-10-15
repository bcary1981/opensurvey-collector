// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.cogo

import kotlin.math.cos
import kotlin.math.sin

/**
 * Navigation from where the rod is to where it should be.
 *
 * Sign conventions, all "how far to go":
 * - [goNorth] / [goEast]: positive means move north / east.
 * - [goForward] / [goRight]: relative to [referenceAzimuth] (the direction the crew is
 *   walking or facing); positive means move forward / right.
 * - [cutFill]: current elevation minus design elevation. Positive = cut (ground is high),
 *   negative = fill.
 */
public data class StakeDeltas(
    public val goNorth: Double,
    public val goEast: Double,
    public val goForward: Double?,
    public val goRight: Double?,
    public val horizontalDistance: Double,
    public val azimuthToTarget: Double,
    public val cutFill: Double?,
    public val designElevation: Double?,
    public val referenceAzimuth: Double?,
) {
    /** Within [tolerance] horizontally: the crew can store the as-staked point. */
    public fun isOnTarget(tolerance: Double): Boolean = horizontalDistance <= tolerance
}

/** Deltas to a line, arc or polyline, plus the stationing that defines them. */
public data class LineStakeDeltas(
    /** Station of the rod's perpendicular foot on the item. */
    public val station: Double,
    /** Rod's offset from the item, positive right of its direction. */
    public val offset: Double,
    /** Move this far to get onto the item (positive = move right, relative to the item's direction). */
    public val goRightToLine: Double,
    /** Horizontal distance from the foot to the item's end (negative past the end). */
    public val distanceToEnd: Double,
    /** Grade from the rod to the item's design elevation at the foot, percent (null without elevations). */
    public val gradeToLinePercent: Double?,
    public val cutFill: Double?,
    public val designElevation: Double?,
    /** True when the foot is before the start or past the end of the item. */
    public val outsideItem: Boolean,
)

public object Stakeout {

    /**
     * Deltas from [current] to [target]. [referenceAzimuth] is usually the direction of travel
     * (from the last two positions) or the azimuth from a backsight; null skips forward/right.
     * [designElevation] overrides the target's own elevation for cut/fill.
     */
    public fun toPoint(current: Coord, target: Coord, referenceAzimuth: Double? = null, designElevation: Double? = target.z): StakeDeltas {
        val dn = target.n - current.n
        val de = target.e - current.e
        val (fwd, right) = if (referenceAzimuth == null) null to null else {
            val r = Math.toRadians(referenceAzimuth)
            (dn * cos(r) + de * sin(r)) to (de * cos(r) - dn * sin(r))
        }
        return StakeDeltas(
            goNorth = dn,
            goEast = de,
            goForward = fwd,
            goRight = right,
            horizontalDistance = current.horizontalDistanceTo(target),
            azimuthToTarget = Angles.azimuth(current, target),
            cutFill = if (current.z != null && designElevation != null) current.z - designElevation else null,
            designElevation = designElevation,
            referenceAzimuth = referenceAzimuth,
        )
    }

    /** Deltas to a line, arc or chain of them ("stake to the line"). */
    public fun toItem(current: Coord, item: Polyline): LineStakeDeltas {
        val p = item.project(current)
        val endStation = item.startStation + item.length
        val design = p.foot.z
        val hd = current.horizontalDistanceTo(p.foot)
        return LineStakeDeltas(
            station = p.along,
            offset = p.offset,
            goRightToLine = -p.offset,
            distanceToEnd = endStation - p.along,
            gradeToLinePercent = if (current.z != null && design != null && hd > 1e-9) 100.0 * (design - current.z) / hd else null,
            cutFill = if (current.z != null && design != null) current.z - design else null,
            designElevation = design,
            outsideItem = p.along < item.startStation - 1e-9 || p.along > endStation + 1e-9,
        )
    }

    /** The point to stake for a station and offset on an item (offset positive right). */
    public fun stationOffsetTarget(item: Polyline, station: Double, offset: Double = 0.0): Coord =
        item.pointAtStation(station, offset)

    /**
     * Skew offset: from the point at [station] on the item, go [distance] along a direction
     * turned [skewAngle] clockwise from the item's forward direction.
     */
    public fun skewOffsetTarget(item: Polyline, station: Double, skewAngle: Double, distance: Double): Coord {
        val onLine = item.pointAtStation(station)
        val ahead = item.pointAtStation(station + 1e-3)
        val az = Angles.azimuth(onLine, ahead)
        return polar(onLine, az + skewAngle, distance).copy(z = onLine.z)
    }

    /**
     * Direction of travel from recent positions (oldest first). Null until the rod has moved at
     * least [minMove], so standing still doesn't spin the display.
     */
    public fun travelAzimuth(recent: List<Coord>, minMove: Double = 0.3): Double? {
        if (recent.size < 2) return null
        val last = recent.last()
        val from = recent.reversed().firstOrNull { it.horizontalDistanceTo(last) >= minMove } ?: return null
        return Angles.azimuth(from, last)
    }
}
