// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: GPL-3.0-or-later

package org.opensurvey.platform.gnss.transport

import java.io.Closeable
import java.io.IOException

/**
 * A two-way byte pipe to a receiver: NMEA (and later binary) in, RTCM corrections out.
 * Bluetooth SPP is the first implementation; BLE, USB-OTG and TCP plug in the same way.
 *
 * All calls block and must run on an IO thread. [close] may be called from any thread
 * and must unblock a pending [connect] or [read]; that is how cancellation works.
 */
interface GnssTransport : Closeable {
    /** Human-readable name for the status screen, e.g. "R12i (SPP 00:11:22:...)". */
    val description: String

    @Throws(IOException::class)
    fun connect()

    /** Reads into [buffer]; returns bytes read, or -1 when the link closed. */
    @Throws(IOException::class)
    fun read(buffer: ByteArray): Int

    @Throws(IOException::class)
    fun write(bytes: ByteArray)

    override fun close()
}
