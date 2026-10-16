// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.nmea.receivers

import org.opensurvey.core.nmea.NmeaChecksum
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale
import kotlin.math.abs

/** A position from the phone's location services (its own GNSS or a vendor app's mock location). */
public data class LocationFix(
    public val time: Instant,
    public val latitude: Double,
    public val longitude: Double,
    /** Height above the WGS84 ellipsoid, as Android reports altitude. */
    public val ellipsoidHeight: Double?,
    /** Android's horizontal accuracy: radius of 68 % confidence, metres. */
    public val horizontalAccuracy: Double?,
    public val verticalAccuracy: Double?,
    public val satellites: Int?,
    /** GGA fix quality to report. Locations carry no RTK status, so this is 1 (autonomous) unless a vendor says otherwise. */
    public val fixQuality: Int = 1,
    public val speedMetersPerSecond: Double? = null,
    public val bearingDeg: Double? = null,
)

/**
 * Turns a location into GGA, GST and RMC sentences so a phone or vendor-app position runs
 * through the same parser, checks and logs as a receiver's NMEA. Height goes in GGA as the
 * ellipsoid height with zero geoid separation; Android's 68 % horizontal radius becomes GST
 * 1-sigma of radius/√2 per axis, so the app's horizontal σ equals that radius.
 */
public object LocationNmea {
    public fun sentences(f: LocationFix): List<String> {
        val t = f.time.atOffset(ZoneOffset.UTC)
        val hms = "%02d%02d%06.3f".format(Locale.US, t.hour, t.minute, t.second + t.nano / 1e9)
        val dmy = "%02d%02d%02d".format(Locale.US, t.dayOfMonth, t.monthValue, t.year % 100)
        val lat = dm(f.latitude, 2) + "," + if (f.latitude >= 0) "N" else "S"
        val lon = dm(f.longitude, 3) + "," + if (f.longitude >= 0) "E" else "W"
        val h = f.ellipsoidHeight?.let { "%.3f".format(Locale.US, it) }.orEmpty()
        val hdop = f.horizontalAccuracy?.let { "%.1f".format(Locale.US, (it / 3.0).coerceIn(0.5, 50.0)) }.orEmpty()
        val gga = "GPGGA,$hms,$lat,$lon,${f.fixQuality},${f.satellites?.let { "%02d".format(Locale.US, it) }.orEmpty()},$hdop,$h,M,0.000,M,,"
        val out = arrayListOf(wrap(gga))
        if (f.horizontalAccuracy != null) {
            val s = f.horizontalAccuracy / kotlin.math.sqrt(2.0)
            val v = f.verticalAccuracy?.let { "%.3f".format(Locale.US, it) }.orEmpty()
            out += wrap("GPGST,$hms,,,,,${"%.3f".format(Locale.US, s)},${"%.3f".format(Locale.US, s)},$v")
        }
        val sog = f.speedMetersPerSecond?.let { "%.2f".format(Locale.US, it / 0.514444) }.orEmpty()
        val cog = f.bearingDeg?.let { "%.1f".format(Locale.US, it) }.orEmpty()
        out += wrap("GPRMC,$hms,A,$lat,$lon,$sog,$cog,$dmy,,,${if (f.fixQuality >= 4) "R" else "A"}")
        return out
    }

    private fun dm(deg: Double, degDigits: Int): String {
        val a = abs(deg)
        var d = a.toInt()
        var m = (a - d) * 60.0
        if (m >= 59.9999999995) { d += 1; m = 0.0 }
        return "%0${degDigits}d%011.8f".format(Locale.US, d, m)
    }

    private fun wrap(body: String) = "\$$body*${NmeaChecksum.hex(body)}\r\n"
}
