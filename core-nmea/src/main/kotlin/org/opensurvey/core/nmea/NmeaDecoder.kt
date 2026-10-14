// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.nmea

import org.opensurvey.core.nmea.NmeaFields.double
import org.opensurvey.core.nmea.NmeaFields.int

/**
 * Interprets a parsed [NmeaSentence]. Accepts any talker ID (GP, GN, GL, GA, GB, GQ...),
 * so a GPS-only receiver and a full multi-constellation receiver decode the same way.
 */
public object NmeaDecoder {

    public fun decode(s: NmeaSentence): NmeaMessage = when (s.type) {
        "GGA" -> gga(s)
        "GST" -> gst(s)
        "GSA" -> gsa(s)
        "RMC" -> rmc(s)
        "GSV" -> gsv(s) ?: UnsupportedMessage(s)
        else -> UnsupportedMessage(s)
    }

    private fun gga(s: NmeaSentence): GgaMessage = GgaMessage(
        sentence = s,
        utcTime = NmeaFields.utcTime(s.field(0)),
        latitude = NmeaFields.latitude(s.field(1), s.field(2)),
        longitude = NmeaFields.longitude(s.field(3), s.field(4)),
        fixQuality = FixQuality.of(int(s.field(5))),
        satellitesUsed = int(s.field(6)),
        hdop = double(s.field(7)),
        altitudeMsl = double(s.field(8)),
        geoidSeparation = double(s.field(10)),
        correctionAgeSeconds = double(s.field(12)),
        baseStationId = s.field(13).ifEmpty { null },
    )

    private fun gst(s: NmeaSentence): GstMessage = GstMessage(
        sentence = s,
        utcTime = NmeaFields.utcTime(s.field(0)),
        rangeRms = double(s.field(1)),
        semiMajorSigma = double(s.field(2)),
        semiMinorSigma = double(s.field(3)),
        semiMajorOrientationDeg = double(s.field(4)),
        sigmaLatitude = double(s.field(5)),
        sigmaLongitude = double(s.field(6)),
        sigmaHeight = double(s.field(7)),
    )

    private fun gsa(s: NmeaSentence): GsaMessage {
        val ids = (2..13).mapNotNull { int(s.field(it)) }
        return GsaMessage(
            sentence = s,
            autoMode = when (s.field(0)) { "A" -> true; "M" -> false; else -> null },
            fixType = when (s.field(1)) {
                "1" -> GsaFixType.NONE
                "2" -> GsaFixType.FIX_2D
                "3" -> GsaFixType.FIX_3D
                else -> GsaFixType.UNKNOWN
            },
            satelliteIds = ids,
            pdop = double(s.field(14)),
            hdop = double(s.field(15)),
            vdop = double(s.field(16)),
            systemId = int(s.field(17)),
        )
    }

    private fun rmc(s: NmeaSentence): RmcMessage = RmcMessage(
        sentence = s,
        utcTime = NmeaFields.utcTime(s.field(0)),
        valid = s.field(1) == "A",
        latitude = NmeaFields.latitude(s.field(2), s.field(3)),
        longitude = NmeaFields.longitude(s.field(4), s.field(5)),
        speedKnots = double(s.field(6)),
        courseTrueDeg = double(s.field(7)),
        date = NmeaFields.date(s.field(8)),
        modeIndicator = s.field(11).firstOrNull(),
    )

    private fun gsv(s: NmeaSentence): GsvMessage? {
        val total = int(s.field(0)) ?: return null
        val number = int(s.field(1)) ?: return null
        val inView = int(s.field(2))
        // After the 3 header fields come groups of 4; NMEA 4.10 appends one signal-ID field.
        val rest = s.fields.size - 3
        val signalId = if (rest > 0 && rest % 4 == 1) s.fields.last().ifEmpty { null } else null
        val groups = rest / 4
        val sats = (0 until groups).mapNotNull { g ->
            val base = 3 + g * 4
            val id = int(s.field(base)) ?: return@mapNotNull null
            SatelliteInView(
                id = id,
                elevationDeg = int(s.field(base + 1)),
                azimuthDeg = int(s.field(base + 2)),
                snrDbHz = int(s.field(base + 3)),
            )
        }
        return GsvMessage(s, total, number, inView, sats, signalId)
    }
}
