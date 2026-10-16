// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: GPL-3.0-or-later

package org.opensurvey.platform.gnss.transport

import android.annotation.SuppressLint
import android.content.Context
import android.location.GnssStatus
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import org.opensurvey.core.nmea.receivers.LocationFix
import org.opensurvey.core.nmea.receivers.LocationNmea
import java.io.IOException
import java.time.Instant

/**
 * Positions from Android's location services as an NMEA stream: the phone's own GNSS chip,
 * or a receiver whose maker ships a "mock location" app instead of an open serial protocol
 * (Trimble Mobile Manager, Leica Zeno Connect, Emlid Flow's mock location, and others).
 *
 * Android locations carry no RTK status, so every fix is reported as autonomous (GGA quality 1)
 * with the provider's accuracy as GST. RTK measurement styles therefore refuse this source;
 * it is for GIS-grade work and for checking a vendor app's output.
 */
@SuppressLint("MissingPermission") // callers hold ACCESS_FINE_LOCATION
class PhoneLocationTransport(private val context: Context) : GnssTransport {
    private val pipe = StreamPipe()
    private var thread: HandlerThread? = null
    @Volatile private var usedInFix: Int? = null
    @Volatile private var mock = false
    @Volatile private var closed = false
    private var manager: LocationManager? = null

    override val description: String get() = if (mock) "Vendor app location (mock provider)" else "Phone location (GNSS)"

    private val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            mock = if (Build.VERSION.SDK_INT >= 31) location.isMock else @Suppress("DEPRECATION") location.isFromMockProvider
            val fix = LocationFix(
                time = Instant.ofEpochMilli(location.time),
                latitude = location.latitude,
                longitude = location.longitude,
                ellipsoidHeight = if (location.hasAltitude()) location.altitude else null,
                horizontalAccuracy = if (location.hasAccuracy()) location.accuracy.toDouble() else null,
                verticalAccuracy = if (location.hasVerticalAccuracy()) location.verticalAccuracyMeters.toDouble() else null,
                satellites = usedInFix ?: location.extras?.getInt("satellites", -1)?.takeIf { it >= 0 },
                speedMetersPerSecond = if (location.hasSpeed()) location.speed.toDouble() else null,
                bearingDeg = if (location.hasBearing()) location.bearing.toDouble() else null,
            )
            val text = LocationNmea.sentences(fix).joinToString("")
            pipe.push(text.toByteArray(Charsets.US_ASCII))
        }

        @Deprecated("Android 10 and lower")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
        override fun onProviderEnabled(provider: String) = Unit
        override fun onProviderDisabled(provider: String) {
            pipe.close()
        }
    }

    private val status = object : GnssStatus.Callback() {
        override fun onSatelliteStatusChanged(s: GnssStatus) {
            usedInFix = (0 until s.satelliteCount).count { s.usedInFix(it) }
        }
    }

    @Throws(IOException::class)
    override fun connect() {
        if (closed) throw IOException("Transport closed")
        val lm = context.getSystemService(LocationManager::class.java) ?: throw IOException("No location service")
        if (!lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) throw IOException("Location is off: turn on Location in Android settings")
        val t = HandlerThread("phone-location").also { it.start() }
        thread = t
        manager = lm
        val handler = Handler(t.looper)
        try {
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1_000L, 0f, listener, t.looper)
            runCatching { lm.registerGnssStatusCallback(status, handler) }
        } catch (e: SecurityException) {
            close()
            throw IOException("Location permission not granted", e)
        }
    }

    override fun read(buffer: ByteArray): Int = pipe.read(buffer)

    /** Corrections can't be sent to the phone's chip or to a vendor app through Android. */
    override fun write(bytes: ByteArray) = Unit

    override fun close() {
        closed = true
        pipe.close()
        manager?.let { lm ->
            runCatching { lm.removeUpdates(listener) }
            runCatching { lm.unregisterGnssStatusCallback(status) }
        }
        manager = null
        thread?.quitSafely()
        thread = null
    }
}
