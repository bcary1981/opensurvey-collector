// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.cogo

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

// --- Averaging ---------------------------------------------------------------------------------

/** One position of a point with its 1σ precisions (null = use the defaults). */
public data class AveragedInput(
    public val label: String,
    public val position: Coord,
    public val sigmaH: Double? = null,
    public val sigmaV: Double? = null,
    public val include: Boolean = true,
)

public data class AverageResult(
    public val position: Coord,
    /** Observed minus mean, per input (null components for excluded inputs). */
    public val residuals: List<Triple<String, Coord, Boolean>>,
    /** Standard error of the mean in N, E, Z from the scatter of the inputs (null with one input). */
    public val standardErrorN: Double?,
    public val standardErrorE: Double?,
    public val standardErrorZ: Double?,
    public val count: Int,
) {
    /** Largest horizontal distance from any included input to the mean. */
    public val maxHorizontalResidual: Double get() = residuals.filter { it.third }.maxOfOrNull { hypot(it.second.n, it.second.e) } ?: 0.0
}

public object Averaging {
    /**
     * Weighted (1/σ²) or unweighted mean of several positions of the same point. Inputs without
     * precisions use [defaultSigmaH] and [defaultSigmaV] (10 mm and 20 mm in metres; pass values
     * in the job unit). Elevation is averaged over the inputs that have one.
     */
    public fun average(
        inputs: List<AveragedInput>,
        weighted: Boolean = true,
        defaultSigmaH: Double = 0.010,
        defaultSigmaV: Double = 0.020,
    ): AverageResult {
        val used = inputs.filter { it.include }
        require(used.isNotEmpty()) { "Select at least one position to average" }
        fun wH(i: AveragedInput) = if (weighted) 1.0 / (i.sigmaH ?: defaultSigmaH).let { it * it } else 1.0
        fun wV(i: AveragedInput) = if (weighted) 1.0 / (i.sigmaV ?: defaultSigmaV).let { it * it } else 1.0

        val sw = used.sumOf { wH(it) }
        val n = used.sumOf { wH(it) * it.position.n } / sw
        val e = used.sumOf { wH(it) * it.position.e } / sw
        val withZ = used.filter { it.position.z != null }
        val swz = withZ.sumOf { wV(it) }
        val z = if (withZ.isEmpty()) null else withZ.sumOf { wV(it) * it.position.z!! } / swz
        val mean = Coord(n, e, z)

        val residuals = inputs.map { i ->
            Triple(i.label, Coord(i.position.n - n, i.position.e - e, if (i.position.z != null && z != null) i.position.z - z else null), i.include)
        }
        fun se(values: List<Pair<Double, Double>>): Double? { // (weight, residual)
            if (values.size < 2) return null
            val swv = values.sumOf { it.first }
            return sqrt(values.sumOf { it.first * it.second * it.second } / ((values.size - 1) * swv))
        }
        return AverageResult(
            position = mean,
            residuals = residuals,
            standardErrorN = se(used.map { wH(it) to (it.position.n - n) }),
            standardErrorE = se(used.map { wH(it) to (it.position.e - e) }),
            standardErrorZ = if (z == null) null else se(withZ.map { wV(it) to (it.position.z!! - z) }),
            count = used.size,
        )
    }
}

// --- Traverse ----------------------------------------------------------------------------------

public enum class TraverseAdjustment {
    /** Bowditch: corrections proportional to cumulative leg length. */
    COMPASS,
    /** Corrections proportional to each leg's |ΔN| and |ΔE|. */
    TRANSIT,
}

/**
 * A traverse observed with angles right and horizontal distances.
 *
 * At station 0 (= [start]) the instrument backsights along [startBacksightAzimuth] and turns
 * `angles[0]` to the first leg; at station i it backsights the previous station and turns
 * `angles[i]`. If [closingAngle] and [closingAzimuth] are given, the angle turned at the last
 * station from its backsight to a known closing direction gives the angular misclosure.
 * For a loop, [end] is [start] and the closing direction is usually [startBacksightAzimuth].
 */
public data class TraverseInput(
    public val start: Coord,
    public val startBacksightAzimuth: Double,
    public val angles: List<Double>,
    public val distances: List<Double>,
    public val heightDifferences: List<Double>? = null,
    public val end: Coord? = null,
    public val closingAngle: Double? = null,
    public val closingAzimuth: Double? = null,
) {
    init {
        require(angles.size == distances.size && angles.isNotEmpty()) { "Each leg needs an angle and a distance" }
        require(heightDifferences == null || heightDifferences.size == distances.size)
        require((closingAngle == null) == (closingAzimuth == null)) { "Closing angle and azimuth go together" }
    }
}

public data class TraverseResult(
    /** Unadjusted coordinates of every station after the start (angles adjusted if angular closure was given). */
    public val unadjusted: List<Coord>,
    public val adjusted: List<Coord>,
    /** Computed minus known closing azimuth, degrees (null without angular closure). */
    public val angularMisclosure: Double?,
    public val angularCorrectionPerAngle: Double?,
    /** Computed end minus known end. */
    public val misclosureN: Double?,
    public val misclosureE: Double?,
    public val misclosureZ: Double?,
    public val totalLength: Double,
) {
    public val linearMisclosure: Double? get() = if (misclosureN != null && misclosureE != null) hypot(misclosureN, misclosureE) else null

    /** Precision as 1 : N (N = length / misclosure); null when the traverse closes exactly or isn't closed. */
    public val precisionRatio: Double? get() = linearMisclosure?.let { if (it < 1e-12) null else totalLength / it }
}

public object Traverse {

    public fun compute(input: TraverseInput, method: TraverseAdjustment = TraverseAdjustment.COMPASS): TraverseResult {
        val nAngles = input.angles.size + (if (input.closingAngle != null) 1 else 0)

        // Angular closure: carry the azimuth through all angles including the closing one.
        var angularMis: Double? = null
        var corr = 0.0
        if (input.closingAngle != null) {
            var back = input.startBacksightAzimuth
            for (a in input.angles) back = Angles.reverse(Angles.normalize(back + a))
            // back is now the azimuth from the last station to the one before it.
            val closing = Angles.normalize(back + input.closingAngle)
            angularMis = Angles.difference(input.closingAzimuth!!, closing)
            corr = -angularMis / nAngles
        }

        // Forward computation with corrected angles.
        val legsAz = ArrayList<Double>()
        var back = input.startBacksightAzimuth
        for (a in input.angles) {
            val fore = Angles.normalize(back + a + corr)
            legsAz += fore
            back = Angles.reverse(fore)
        }
        val raw = ArrayList<Coord>()
        var cur = input.start
        for ((i, az) in legsAz.withIndex()) {
            cur = polar(cur, az, input.distances[i], input.heightDifferences?.get(i))
            raw += cur
        }
        val total = input.distances.sum()

        val end = input.end ?: return TraverseResult(raw, raw, angularMis, if (angularMis != null) corr else null, null, null, null, total)
        val misN = raw.last().n - end.n
        val misE = raw.last().e - end.e
        val misZ = if (raw.last().z != null && end.z != null) raw.last().z!! - end.z else null

        val adjusted = ArrayList<Coord>()
        var cumL = 0.0
        var cumAbsN = 0.0; var cumAbsE = 0.0
        val sumAbsN = legsAz.indices.sumOf { abs(dN(legsAz[it], input.distances[it])) }
        val sumAbsE = legsAz.indices.sumOf { abs(dE(legsAz[it], input.distances[it])) }
        for (i in raw.indices) {
            cumL += input.distances[i]
            cumAbsN += abs(dN(legsAz[i], input.distances[i]))
            cumAbsE += abs(dE(legsAz[i], input.distances[i]))
            val (fN, fE) = when (method) {
                TraverseAdjustment.COMPASS -> (cumL / total) to (cumL / total)
                TraverseAdjustment.TRANSIT -> (if (sumAbsN > 0) cumAbsN / sumAbsN else 0.0) to (if (sumAbsE > 0) cumAbsE / sumAbsE else 0.0)
            }
            val zAdj = if (misZ != null) raw[i].z?.let { it - misZ * cumL / total } else raw[i].z
            adjusted += Coord(raw[i].n - misN * fN, raw[i].e - misE * fE, zAdj)
        }
        return TraverseResult(raw, adjusted, angularMis, if (angularMis != null) corr else null, misN, misE, misZ, total)
    }

    private fun dN(az: Double, d: Double) = d * kotlin.math.cos(Math.toRadians(az))
    private fun dE(az: Double, d: Double) = d * kotlin.math.sin(Math.toRadians(az))
}
