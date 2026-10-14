// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.survey

import org.opensurvey.core.nmea.FixQuality
import org.opensurvey.core.nmea.GnssState
import java.time.Clock
import java.time.LocalDate
import java.time.LocalTime
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sqrt

/**
 * One GNSS point measurement, driven by receiver epochs (one [GnssState] per GGA).
 *
 * Deterministic and free of threads and clocks except [clock], which only supplies the date
 * when the receiver hasn't sent RMC yet. Feed it epochs with [onEpoch] until it returns
 * [MeasureProgress.Completed] or [MeasureProgress.Failed]; further epochs are ignored.
 *
 * Rules:
 * - An epoch is used only if it passes every per-epoch limit of the style.
 * - The same UTC epoch is never counted twice.
 * - If the fix drops out of the allowed set after collection has started and the style says
 *   so, collected epochs are discarded and collection restarts.
 * - Too many consecutive rejections ends the measurement with the last reason.
 * - After the last epoch, the spread of the set is checked against the style's spread limits.
 */
public class MeasureSession(
    public val request: MeasureRequest,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val style = request.style
    private val accepted = ArrayList<ObservedEpoch>(style.epochs)
    private var lastEpochTime: LocalTime? = null
    private var consecutiveRejections = 0
    private var totalRejections = 0
    private var restarts = 0
    private var lastRejection: Rejection? = null
    private var baseStationId: String? = null

    public var progress: MeasureProgress = collecting(null, null)
        private set

    public val isFinished: Boolean
        get() = progress is MeasureProgress.Completed || progress is MeasureProgress.Failed

    /** Stops the measurement; the crew pressed Cancel or walked away. */
    public fun cancel(): MeasureProgress {
        if (!isFinished) progress = MeasureProgress.Failed("Cancelled")
        return progress
    }

    public fun onEpoch(s: GnssState): MeasureProgress {
        if (isFinished) return progress
        val t = s.epochTime
        if (t != null && t == lastEpochTime) return progress // same epoch delivered again
        lastEpochTime = t

        val rejection = EpochCheck.check(s, style) ?: if (t == null) Rejection.NoPosition else null
        if (rejection != null) {
            if (style.restartOnFixLoss && accepted.isNotEmpty() && rejection is Rejection.FixNotAllowed) {
                accepted.clear()
                restarts++
            }
            lastRejection = rejection
            consecutiveRejections++
            totalRejections++
            if (consecutiveRejections >= style.maxConsecutiveRejections) {
                progress = MeasureProgress.Failed(
                    "Tolerances not met for $consecutiveRejections epochs: ${rejection.message}",
                )
                return progress
            }
            progress = collecting(s.horizontalSigma, s.sigmaHeight)
            return progress
        }

        consecutiveRejections = 0
        lastRejection = null
        s.baseStationId?.let { baseStationId = it }
        val date = s.date ?: LocalDate.now(clock)
        accepted += ObservedEpoch(
            time = epochInstant(date, t!!),
            latitude = s.latitude!!,
            longitude = s.longitude!!,
            ellipsoidHeight = s.ellipsoidHeight!!,
            horizontalSigma = s.horizontalSigma,
            verticalSigma = s.sigmaHeight,
            pdop = s.pdop,
            satellites = s.satellitesUsed,
            fix = s.fixQuality,
            correctionAgeSeconds = s.correctionAgeSeconds,
        )

        progress = if (accepted.size < style.epochs) {
            collecting(s.horizontalSigma, s.sigmaHeight)
        } else {
            finish()
        }
        return progress
    }

    private fun collecting(h: Double?, v: Double?) = MeasureProgress.Collecting(
        accepted = accepted.size,
        required = style.epochs,
        lastRejection = lastRejection,
        horizontalSigma = h,
        verticalSigma = v,
        restarts = restarts,
    )

    private fun finish(): MeasureProgress {
        val n = accepted.size
        val lat = accepted.sumOf { it.latitude } / n
        val lon = accepted.sumOf { it.longitude } / n
        val h = accepted.sumOf { it.ellipsoidHeight } / n

        // Deviations in metres on a local tangent plane at the mean (ample at survey spreads).
        val latRad = Math.toRadians(lat)
        val mPerDegLat = Geodesy.metersPerDegreeLatitude(latRad)
        val mPerDegLon = Geodesy.metersPerDegreeLongitude(latRad)
        var sumH2 = 0.0
        var sumV2 = 0.0
        var maxH = 0.0
        var maxV = 0.0
        for (e in accepted) {
            val dn = (e.latitude - lat) * mPerDegLat
            val de = (e.longitude - lon) * mPerDegLon
            val dh2 = dn * dn + de * de
            val dv = e.ellipsoidHeight - h
            sumH2 += dh2
            sumV2 += dv * dv
            maxH = max(maxH, sqrt(dh2))
            maxV = max(maxV, abs(dv))
        }

        style.maxHorizontalSpreadMeters?.let {
            if (maxH > it) return MeasureProgress.Failed(
                "Epochs spread %.3f m horizontally (limit %.3f m). Check the pole and re-measure.".format(java.util.Locale.US, maxH, it),
            )
        }
        style.maxVerticalSpreadMeters?.let {
            if (maxV > it) return MeasureProgress.Failed(
                "Epochs spread %.3f m vertically (limit %.3f m). Check the pole and re-measure.".format(java.util.Locale.US, maxV, it),
            )
        }

        fun rms(values: List<Double?>): Double? {
            val v = values.filterNotNull()
            return if (v.size == values.size && v.isNotEmpty()) sqrt(v.sumOf { it * it } / v.size) else null
        }

        val point = MeasuredPoint(
            request = request,
            epochs = accepted.toList(),
            latitude = lat,
            longitude = lon,
            antennaEllipsoidHeight = h,
            groundEllipsoidHeight = request.antenna.groundHeight(h),
            horizontalSigma = rms(accepted.map { it.horizontalSigma }),
            verticalSigma = rms(accepted.map { it.verticalSigma }),
            horizontalScatterRms = sqrt(sumH2 / n),
            verticalScatterRms = sqrt(sumV2 / n),
            maxHorizontalDeviation = maxH,
            maxVerticalDeviation = maxV,
            pdopMax = accepted.mapNotNull { it.pdop }.maxOrNull(),
            satellitesMin = accepted.mapNotNull { it.satellites }.minOrNull(),
            worstFix = accepted.map { it.fix }.maxByOrNull { fixRank(it) } ?: FixQuality.UNKNOWN,
            correctionAgeMax = accepted.mapNotNull { it.correctionAgeSeconds }.maxOrNull(),
            baseStationId = baseStationId,
            restarts = restarts,
            rejectedEpochs = totalRejections,
        )
        return MeasureProgress.Completed(point)
    }

    /** Higher = worse solution. */
    private fun fixRank(f: FixQuality): Int = when (f) {
        FixQuality.RTK_FIXED -> 0
        FixQuality.RTK_FLOAT -> 1
        FixQuality.DGPS -> 2
        FixQuality.PPS -> 2
        FixQuality.AUTONOMOUS -> 3
        else -> 4
    }
}

/** Small ellipsoid helpers (GRS80); full geodesy arrives with the PROJ milestone. */
public object Geodesy {
    private const val A = 6378137.0
    private const val F = 1 / 298.257222101
    private const val E2 = F * (2 - F)

    /** Meridian arc length of one degree of latitude at [latRad], metres. */
    public fun metersPerDegreeLatitude(latRad: Double): Double {
        val s = kotlin.math.sin(latRad)
        val m = A * (1 - E2) / Math.pow(1 - E2 * s * s, 1.5)
        return Math.toRadians(1.0) * m
    }

    /** Parallel arc length of one degree of longitude at [latRad], metres. */
    public fun metersPerDegreeLongitude(latRad: Double): Double {
        val s = kotlin.math.sin(latRad)
        val n = A / sqrt(1 - E2 * s * s)
        return Math.toRadians(1.0) * n * cos(latRad)
    }
}
