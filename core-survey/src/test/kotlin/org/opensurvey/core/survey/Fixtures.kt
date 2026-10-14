// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.survey

import org.opensurvey.core.nmea.FixQuality
import org.opensurvey.core.nmea.GnssState
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset

internal const val LAT = 39.7392
internal const val LON = -104.9903
internal const val H = 1609.3440

internal val FIXED_CLOCK: Clock = Clock.fixed(Instant.parse("2026-10-13T17:00:00Z"), ZoneOffset.UTC)

/** A good RTK-fixed epoch at second [sec] past 17:28, optionally offset north/up in metres. */
internal fun epoch(
    sec: Int,
    fix: FixQuality = FixQuality.RTK_FIXED,
    northM: Double = 0.0,
    upM: Double = 0.0,
    sigmaLat: Double? = 0.006,
    sigmaLon: Double? = 0.008,
    sigmaH: Double? = 0.015,
    pdop: Double? = 1.4,
    age: Double? = 1.0,
    sats: Int? = 18,
    paired: Boolean = true,
    date: LocalDate? = LocalDate.of(2026, 10, 13),
): GnssState {
    val mPerDeg = Geodesy.metersPerDegreeLatitude(Math.toRadians(LAT))
    return GnssState(
        epochTime = LocalTime.of(17, 28, 0).plusSeconds(sec.toLong()),
        date = date,
        latitude = LAT + northM / mPerDeg,
        longitude = LON,
        ellipsoidHeight = H + upM,
        fixQuality = fix,
        satellitesUsed = sats,
        pdop = pdop,
        sigmaLatitude = sigmaLat,
        sigmaLongitude = sigmaLon,
        sigmaHeight = sigmaH,
        precisionMatchesEpoch = paired,
        correctionAgeSeconds = age,
        baseStationId = "0001",
    )
}

internal fun request(
    name: String = "100",
    style: SurveyStyle = SurveyStyle.TOPO,
    antenna: AntennaSetup = AntennaSetup.TWO_METER_POLE,
    code: String = "EP",
) = MeasureRequest(pointName = name, code = code, antenna = antenna, style = style)

internal fun measure(req: MeasureRequest, vararg epochs: GnssState): MeasureProgress {
    val s = MeasureSession(req, FIXED_CLOCK)
    var p = s.progress
    for (e in epochs) p = s.onEpoch(e)
    return p
}
