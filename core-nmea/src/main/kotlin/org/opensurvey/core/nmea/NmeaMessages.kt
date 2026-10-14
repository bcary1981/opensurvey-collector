// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.nmea

import java.time.LocalDate
import java.time.LocalTime

/** A decoded NMEA sentence. Every message keeps its source [sentence] for raw logging. */
public sealed interface NmeaMessage {
    public val sentence: NmeaSentence
}

/** GGA quality indicator (field 6). Values are the NMEA 0183 definitions. */
public enum class FixQuality(public val code: Int, public val label: String) {
    INVALID(0, "No fix"),
    AUTONOMOUS(1, "Autonomous"),
    DGPS(2, "DGNSS"),
    PPS(3, "PPS"),
    RTK_FIXED(4, "RTK fixed"),
    RTK_FLOAT(5, "RTK float"),
    ESTIMATED(6, "Dead reckoning"),
    MANUAL(7, "Manual input"),
    SIMULATION(8, "Simulator"),
    UNKNOWN(-1, "Unknown");

    public val isRtk: Boolean get() = this == RTK_FIXED || this == RTK_FLOAT

    public companion object {
        public fun of(code: Int?): FixQuality = entries.firstOrNull { it.code == code } ?: UNKNOWN
    }
}

/**
 * GGA: position fix. [altitudeMsl] is height above the *receiver's* geoid model;
 * the app recomputes orthometric height from [ellipsoidHeight] with its own geoid.
 */
public data class GgaMessage(
    override val sentence: NmeaSentence,
    public val utcTime: LocalTime?,
    public val latitude: Double?,
    public val longitude: Double?,
    public val fixQuality: FixQuality,
    public val satellitesUsed: Int?,
    public val hdop: Double?,
    public val altitudeMsl: Double?,
    public val geoidSeparation: Double?,
    public val correctionAgeSeconds: Double?,
    public val baseStationId: String?,
) : NmeaMessage {
    /** Ellipsoid height = MSL altitude + geoid separation (both from the receiver). */
    public val ellipsoidHeight: Double?
        get() = if (altitudeMsl != null && geoidSeparation != null) altitudeMsl + geoidSeparation else null

    public val hasPosition: Boolean
        get() = latitude != null && longitude != null && fixQuality != FixQuality.INVALID
}

/** GST: pseudorange error statistics, the receiver's own 1-sigma precision estimates in metres. */
public data class GstMessage(
    override val sentence: NmeaSentence,
    public val utcTime: LocalTime?,
    public val rangeRms: Double?,
    public val semiMajorSigma: Double?,
    public val semiMinorSigma: Double?,
    public val semiMajorOrientationDeg: Double?,
    public val sigmaLatitude: Double?,
    public val sigmaLongitude: Double?,
    public val sigmaHeight: Double?,
) : NmeaMessage {
    /** Horizontal 1-sigma: root-sum-square of the latitude and longitude sigmas. */
    public val horizontalSigma: Double?
        get() = if (sigmaLatitude != null && sigmaLongitude != null) {
            kotlin.math.sqrt(sigmaLatitude * sigmaLatitude + sigmaLongitude * sigmaLongitude)
        } else null
}

public enum class GsaFixType { NONE, FIX_2D, FIX_3D, UNKNOWN }

/** GSA: DOPs and the satellites used. Multi-constellation receivers send one per system. */
public data class GsaMessage(
    override val sentence: NmeaSentence,
    public val autoMode: Boolean?,
    public val fixType: GsaFixType,
    public val satelliteIds: List<Int>,
    public val pdop: Double?,
    public val hdop: Double?,
    public val vdop: Double?,
    /** NMEA 4.10+ system ID (1 GPS, 2 GLONASS, 3 Galileo, 4 BeiDou, 5 QZSS, 6 NavIC), if present. */
    public val systemId: Int?,
) : NmeaMessage

/** RMC: recommended minimum data. Used here for the date, speed and course. */
public data class RmcMessage(
    override val sentence: NmeaSentence,
    public val utcTime: LocalTime?,
    public val valid: Boolean,
    public val latitude: Double?,
    public val longitude: Double?,
    public val speedKnots: Double?,
    public val courseTrueDeg: Double?,
    public val date: LocalDate?,
    /** NMEA 2.3+ mode: A autonomous, D differential, R RTK fixed, F RTK float, N not valid... */
    public val modeIndicator: Char?,
) : NmeaMessage {
    public val speedMetersPerSecond: Double? get() = speedKnots?.let { it * KNOTS_TO_MPS }

    private companion object {
        const val KNOTS_TO_MPS = 1852.0 / 3600.0
    }
}

public data class SatelliteInView(
    public val id: Int,
    public val elevationDeg: Int?,
    public val azimuthDeg: Int?,
    public val snrDbHz: Int?,
)

/** GSV: one part of a multi-sentence satellites-in-view report. */
public data class GsvMessage(
    override val sentence: NmeaSentence,
    public val totalMessages: Int,
    public val messageNumber: Int,
    public val satellitesInView: Int?,
    public val satellites: List<SatelliteInView>,
    /** NMEA 4.10+ signal ID, if present. */
    public val signalId: String?,
) : NmeaMessage

/** A valid sentence this version doesn't interpret. Still raw-logged. */
public data class UnsupportedMessage(override val sentence: NmeaSentence) : NmeaMessage
