// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.cogo

import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * All elements of a simple circular curve from its radius and central angle (degrees).
 * Lengths are in the job unit; degree of curve uses a 100-unit arc or chord, the US convention.
 */
public data class CurveElements(public val radius: Double, public val delta: Double) {
    init { require(radius > 0 && delta > 0 && delta < 360) { "Radius must be positive and delta between 0 and 360" } }

    private val d: Double get() = Math.toRadians(delta)
    public val length: Double get() = radius * d
    public val chord: Double get() = 2 * radius * sin(d / 2)
    public val tangent: Double get() = radius * tan(d / 2)
    public val external: Double get() = radius * (1 / cos(d / 2) - 1)
    public val middleOrdinate: Double get() = radius * (1 - cos(d / 2))
    /** Central angle subtending a 100-unit arc. */
    public val degreeOfCurveArc: Double get() = Math.toDegrees(100.0 / radius)
    /** Central angle subtending a 100-unit chord (null when the radius is under 50). */
    public val degreeOfCurveChord: Double? get() = if (radius < 50) null else Math.toDegrees(2 * asin(50.0 / radius))
    public val sectorArea: Double get() = radius * radius * d / 2
    /** Area between the arc and its chord. */
    public val segmentArea: Double get() = radius * radius / 2 * (d - sin(d))

    /** Deflection angle from the back tangent at the PC to a point [arcDistance] along the curve. */
    public fun deflectionAt(arcDistance: Double): Double = Math.toDegrees(arcDistance / (2 * radius))

    /** Chord length from the PC to a point [arcDistance] along the curve. */
    public fun chordAt(arcDistance: Double): Double = 2 * radius * sin(arcDistance / (2 * radius))

    /** Stakeout table from the PC every [interval] of station (plus the PT): station, deflection, chord from PC. */
    public fun deflectionTable(pcStation: Double, interval: Double): List<Triple<Double, Double, Double>> {
        require(interval > 0)
        val rows = ArrayList<Triple<Double, Double, Double>>()
        var next = (Math.floor(pcStation / interval) + 1) * interval
        while (next < pcStation + length - 1e-9) {
            val l = next - pcStation
            rows += Triple(next, deflectionAt(l), chordAt(l))
            next += interval
        }
        rows += Triple(pcStation + length, deflectionAt(length), chordAt(length))
        return rows
    }

    public companion object {
        public fun fromRadiusLength(radius: Double, length: Double): CurveElements = CurveElements(radius, Math.toDegrees(length / radius))
        public fun fromRadiusChord(radius: Double, chord: Double): CurveElements {
            require(chord <= 2 * radius) { "Chord longer than the diameter" }
            return CurveElements(radius, Math.toDegrees(2 * asin(chord / (2 * radius))))
        }
        public fun fromRadiusTangent(radius: Double, tangent: Double): CurveElements = CurveElements(radius, Math.toDegrees(2 * kotlin.math.atan(tangent / radius)))
        public fun fromDeltaLength(delta: Double, length: Double): CurveElements = CurveElements(length / Math.toRadians(delta), delta)
        public fun fromDeltaChord(delta: Double, chord: Double): CurveElements = CurveElements(chord / (2 * sin(Math.toRadians(delta) / 2)), delta)
        public fun fromDeltaTangent(delta: Double, tangent: Double): CurveElements = CurveElements(tangent / tan(Math.toRadians(delta) / 2), delta)
        public fun fromDegreeOfCurveArc(degree: Double, delta: Double): CurveElements = CurveElements(100.0 / Math.toRadians(degree), delta)
    }
}

/** A solved triangle: sides a, b, c opposite angles A, B, C (degrees). */
public data class Triangle(
    public val a: Double, public val b: Double, public val c: Double,
    public val angleA: Double, public val angleB: Double, public val angleC: Double,
) {
    public val area: Double get() = 0.5 * b * c * sin(Math.toRadians(angleA))
    public val perimeter: Double get() = a + b + c

    public companion object {
        /** Three sides. Null if they can't form a triangle. */
        public fun sss(a: Double, b: Double, c: Double): Triangle? {
            if (a <= 0 || b <= 0 || c <= 0 || a + b <= c || a + c <= b || b + c <= a) return null
            val angA = Math.toDegrees(acos(((b * b + c * c - a * a) / (2 * b * c)).coerceIn(-1.0, 1.0)))
            val angB = Math.toDegrees(acos(((a * a + c * c - b * b) / (2 * a * c)).coerceIn(-1.0, 1.0)))
            return Triangle(a, b, c, angA, angB, 180 - angA - angB)
        }

        /** Two sides and the included angle: sides b, c and angle A between them. */
        public fun sas(b: Double, angleA: Double, c: Double): Triangle? {
            if (b <= 0 || c <= 0 || angleA <= 0 || angleA >= 180) return null
            val a = sqrt(b * b + c * c - 2 * b * c * cos(Math.toRadians(angleA)))
            return sss(a, b, c)
        }

        /** Two angles and the included side: angles B, C and side a between them. */
        public fun asa(angleB: Double, a: Double, angleC: Double): Triangle? {
            val angA = 180 - angleB - angleC
            if (a <= 0 || angleB <= 0 || angleC <= 0 || angA <= 0) return null
            val k = a / sin(Math.toRadians(angA))
            return Triangle(a, k * sin(Math.toRadians(angleB)), k * sin(Math.toRadians(angleC)), angA, angleB, angleC)
        }

        /** Two angles A, B and the side a opposite A. */
        public fun aas(angleA: Double, angleB: Double, a: Double): Triangle? {
            val angC = 180 - angleA - angleB
            if (a <= 0 || angleA <= 0 || angleB <= 0 || angC <= 0) return null
            val k = a / sin(Math.toRadians(angleA))
            return Triangle(a, k * sin(Math.toRadians(angleB)), k * sin(Math.toRadians(angC)), angleA, angleB, angC)
        }

        /**
         * Two sides a, b and the angle A opposite a (the ambiguous case): zero, one or two
         * triangles. Both are returned so the crew picks the one that fits the ground.
         */
        public fun ssa(a: Double, b: Double, angleA: Double): List<Triangle> {
            if (a <= 0 || b <= 0 || angleA <= 0 || angleA >= 180) return emptyList()
            val sinB = b * sin(Math.toRadians(angleA)) / a
            if (sinB > 1 + 1e-12) return emptyList()
            val b1 = Math.toDegrees(asin(sinB.coerceAtMost(1.0)))
            return listOf(b1, 180 - b1).distinctBy { Math.round(it * 1e9) }.mapNotNull { angB ->
                val angC = 180 - angleA - angB
                if (angC <= 1e-9) null else aas(angleA, angB, a)
            }
        }
    }
}
