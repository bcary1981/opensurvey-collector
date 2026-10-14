// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.nmea

import java.time.LocalDate
import java.time.LocalTime

/**
 * Snapshot of everything the receiver has told us, merged across sentence types.
 * Immutable, so it can be published on a StateFlow and stored with an observation as-is.
 *
 * Heights: [ellipsoidHeight] is the value the app stores and works from.
 * [altitudeMsl] uses the receiver's internal geoid and is shown for reference only.
 */
public data class GnssState(
    /** UTC time of the latest GGA epoch. */
    public val epochTime: LocalTime? = null,
    /** UTC date from the latest RMC (GGA carries no date). */
    public val date: LocalDate? = null,
    public val latitude: Double? = null,
    public val longitude: Double? = null,
    public val ellipsoidHeight: Double? = null,
    public val altitudeMsl: Double? = null,
    public val geoidSeparation: Double? = null,
    public val fixQuality: FixQuality = FixQuality.INVALID,
    public val satellitesUsed: Int? = null,
    public val pdop: Double? = null,
    public val hdop: Double? = null,
    public val vdop: Double? = null,
    public val sigmaLatitude: Double? = null,
    public val sigmaLongitude: Double? = null,
    public val sigmaHeight: Double? = null,
    /**
     * True when the GST precision values carry the same UTC time as the GGA position.
     * Measurement acceptance should only trust precisions when this is true.
     */
    public val precisionMatchesEpoch: Boolean = false,
    public val correctionAgeSeconds: Double? = null,
    public val baseStationId: String? = null,
    public val speedMetersPerSecond: Double? = null,
    public val courseTrueDeg: Double? = null,
    /** Satellites used, keyed by GNSS system (GSA system ID, or talker when absent). */
    public val usedSatelliteIds: Map<String, List<Int>> = emptyMap(),
    /** Satellites in view, keyed by talker plus signal ID. Feeds the skyplot. */
    public val satellitesInView: Map<String, List<SatelliteInView>> = emptyMap(),
    /** Caller-supplied monotonic time (ms) when the latest GGA arrived; used for staleness. */
    public val receivedAtMillis: Long? = null,
) {
    /** Horizontal 1-sigma in metres from GST, or null when GST isn't enabled on the receiver. */
    public val horizontalSigma: Double?
        get() = if (sigmaLatitude != null && sigmaLongitude != null) {
            kotlin.math.sqrt(sigmaLatitude * sigmaLatitude + sigmaLongitude * sigmaLongitude)
        } else null

    public val hasPosition: Boolean
        get() = latitude != null && longitude != null && fixQuality != FixQuality.INVALID

    /** Age of the latest epoch relative to [nowMillis] (same clock as receivedAtMillis). */
    public fun ageMillis(nowMillis: Long): Long? = receivedAtMillis?.let { nowMillis - it }
}

/**
 * Folds decoded messages into [GnssState].
 *
 * Receivers differ in sentence order (some send GST before GGA, some after), so precision
 * values are paired to positions by UTC time rather than by arrival order.
 */
public class GnssStateAggregator {

    public var state: GnssState = GnssState()
        private set

    private var lastGstTime: LocalTime? = null
    private val gsvParts = HashMap<String, MutableList<SatelliteInView>>()

    /** Result of one message. [newEpoch] is true when the message was a GGA (a new position). */
    public data class Update(public val state: GnssState, public val newEpoch: Boolean)

    public fun accept(message: NmeaMessage, timestampMillis: Long): Update {
        var newEpoch = false
        state = when (message) {
            is GgaMessage -> {
                newEpoch = true
                val sameEpochPrecision = lastGstTime != null && lastGstTime == message.utcTime
                state.copy(
                    epochTime = message.utcTime,
                    latitude = message.latitude,
                    longitude = message.longitude,
                    ellipsoidHeight = message.ellipsoidHeight,
                    altitudeMsl = message.altitudeMsl,
                    geoidSeparation = message.geoidSeparation,
                    fixQuality = message.fixQuality,
                    satellitesUsed = message.satellitesUsed,
                    hdop = message.hdop ?: state.hdop,
                    correctionAgeSeconds = message.correctionAgeSeconds,
                    baseStationId = message.baseStationId,
                    precisionMatchesEpoch = sameEpochPrecision,
                    receivedAtMillis = timestampMillis,
                )
            }
            is GstMessage -> {
                lastGstTime = message.utcTime
                state.copy(
                    sigmaLatitude = message.sigmaLatitude,
                    sigmaLongitude = message.sigmaLongitude,
                    sigmaHeight = message.sigmaHeight,
                    precisionMatchesEpoch = message.utcTime != null && message.utcTime == state.epochTime,
                )
            }
            is GsaMessage -> {
                val key = message.systemId?.let { "SYS$it" } ?: message.sentence.talker
                state.copy(
                    pdop = message.pdop ?: state.pdop,
                    hdop = message.hdop ?: state.hdop,
                    vdop = message.vdop ?: state.vdop,
                    usedSatelliteIds = state.usedSatelliteIds + (key to message.satelliteIds),
                )
            }
            is RmcMessage -> state.copy(
                date = message.date ?: state.date,
                speedMetersPerSecond = message.speedMetersPerSecond,
                courseTrueDeg = message.courseTrueDeg,
            )
            is GsvMessage -> foldGsv(message)
            is UnsupportedMessage -> state
        }
        return Update(state, newEpoch)
    }

    private fun foldGsv(m: GsvMessage): GnssState {
        val key = m.sentence.talker + (m.signalId?.let { "/$it" } ?: "")
        if (m.messageNumber == 1) gsvParts[key] = ArrayList()
        val parts = gsvParts[key] ?: return state // missed part 1: wait for the next cycle
        parts.addAll(m.satellites)
        if (m.messageNumber < m.totalMessages) return state
        gsvParts.remove(key)
        return state.copy(satellitesInView = state.satellitesInView + (key to parts.toList()))
    }

    public fun reset() {
        state = GnssState()
        lastGstTime = null
        gsvParts.clear()
    }
}
