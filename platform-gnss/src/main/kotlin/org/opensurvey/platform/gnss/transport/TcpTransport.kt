// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: GPL-3.0-or-later

package org.opensurvey.platform.gnss.transport

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException

/**
 * TCP client to a receiver's data port: the receiver's own Wi-Fi hotspot (Emlid Reach,
 * Septentrio, many Chinese receivers) or the same network. NMEA in, RTCM and commands out.
 */
class TcpTransport(private val host: String, private val port: Int) : GnssTransport {
    @Volatile private var socket: Socket? = null
    @Volatile private var input: InputStream? = null
    @Volatile private var output: OutputStream? = null
    @Volatile private var closed = false
    private val writeLock = Any()

    override val description: String get() = "TCP $host:$port"

    @Throws(IOException::class)
    override fun connect() {
        if (closed) throw IOException("Transport closed")
        val s = Socket()
        socket = s
        try {
            s.tcpNoDelay = true
            s.keepAlive = true
            s.connect(InetSocketAddress(host, port), 8_000)
            // Short read timeout so read() returns 0 periodically and the watchdog stays in charge.
            s.soTimeout = 500
            input = s.getInputStream()
            output = s.getOutputStream()
        } catch (e: IOException) {
            runCatching { s.close() }
            throw IOException("Can't reach $host:$port: ${e.message}", e)
        }
        if (closed) { runCatching { s.close() }; throw IOException("Transport closed") }
    }

    override fun read(buffer: ByteArray): Int {
        val i = input ?: throw IOException("Not connected")
        return try {
            i.read(buffer)
        } catch (_: SocketTimeoutException) {
            0
        }
    }

    override fun write(bytes: ByteArray) {
        val o = output ?: throw IOException("Not connected")
        synchronized(writeLock) {
            o.write(bytes)
            o.flush()
        }
    }

    override fun close() {
        closed = true
        runCatching { socket?.close() }
        socket = null
        input = null
        output = null
    }
}
