// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.platform.ntrip

import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** Writes MSB-first bit fields, then frames them as an RTCM 3 message with CRC-24Q. */
internal class RtcmBuilder {
    private val bits = ArrayList<Boolean>()

    fun u(value: Long, n: Int) = apply { for (i in n - 1 downTo 0) bits += ((value ushr i) and 1L) == 1L }
    fun s(value: Long, n: Int) = u(value and ((1L shl n) - 1), n)

    fun frame(): ByteArray {
        val payload = ByteArray((bits.size + 7) / 8)
        bits.forEachIndexed { i, b -> if (b) payload[i / 8] = (payload[i / 8].toInt() or (0x80 ushr (i % 8))).toByte() }
        val out = ByteArrayOutputStream()
        out.write(0xD3)
        out.write((payload.size shr 8) and 0x03)
        out.write(payload.size and 0xFF)
        out.write(payload)
        val head = out.toByteArray()
        val crc = Rtcm3Monitor.crc24q(head, 0, head.size)
        out.write((crc shr 16) and 0xFF)
        out.write((crc shr 8) and 0xFF)
        out.write(crc and 0xFF)
        return out.toByteArray()
    }
}

/** RTCM 1005 (or 1006 with [antennaHeight]) for a base at the given ECEF, in metres. */
internal fun rtcm1005(id: Int, x: Double, y: Double, z: Double, antennaHeight: Double? = null): ByteArray {
    val b = RtcmBuilder()
        .u(if (antennaHeight == null) 1005 else 1006, 12)
        .u(id.toLong(), 12)
        .u(0, 6) // ITRF year
        .u(1, 1).u(1, 1).u(1, 1).u(0, 1) // GPS, GLO, GAL, ref station
        .s(Math.round(x * 10_000), 38)
        .u(0, 1).u(0, 1)
        .s(Math.round(y * 10_000), 38)
        .u(0, 2)
        .s(Math.round(z * 10_000), 38)
    if (antennaHeight != null) b.u(Math.round(antennaHeight * 10_000), 16)
    return b.frame()
}

/** An MSM-style message of the given type with filler payload. */
internal fun rtcmFiller(type: Int, bytes: Int = 40): ByteArray {
    val b = RtcmBuilder().u(type.toLong(), 12).u(1234, 12)
    repeat(bytes * 8 - 24) { b.u((it % 3 == 0).compareTo(false).toLong(), 1) }
    return b.frame()
}

/** A local caster on an ephemeral port. Each connection runs [handler] on its own thread. */
internal class FakeCaster(private val handler: FakeCaster.(Socket, Int) -> Unit) : AutoCloseable {
    private val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    val port: Int get() = server.localPort
    val connections = AtomicInteger()
    val requests = CopyOnWriteArrayList<String>()
    val ggaReceived = CopyOnWriteArrayList<String>()
    private val sockets = CopyOnWriteArrayList<Socket>()

    init {
        thread(isDaemon = true, name = "fake-caster") {
            while (!server.isClosed) {
                val s = runCatching { server.accept() }.getOrNull() ?: break
                sockets += s
                val n = connections.incrementAndGet()
                thread(isDaemon = true) { runCatching { handler(s, n) }; runCatching { s.close() } }
            }
        }
    }

    /** Reads the request headers (up to the blank line) and records them. */
    fun readRequest(s: Socket): String {
        val input = s.getInputStream()
        val sb = StringBuilder()
        while (!sb.endsWith("\r\n\r\n")) {
            val c = input.read()
            if (c < 0) break
            sb.append(c.toChar())
        }
        requests += sb.toString()
        return sb.toString()
    }

    /** Collects GGA lines the client sends after the request, on a background thread. */
    fun collectGga(s: Socket) = thread(isDaemon = true) {
        val input = s.getInputStream()
        val line = StringBuilder()
        while (true) {
            val c = runCatching { input.read() }.getOrDefault(-1)
            if (c < 0) break
            if (c == '\n'.code) {
                ggaReceived += line.toString().trimEnd('\r')
                line.setLength(0)
            } else line.append(c.toChar())
        }
    }

    fun config(mount: String = "RTCM3", version: NtripVersion = NtripVersion.V1, user: String = "brandon", pass: String = "secret") =
        NtripConfig(
            host = "127.0.0.1", port = port, mountpoint = mount, username = user, password = pass,
            version = version, ggaIntervalSeconds = 1, staleTimeoutMillis = 1_500, connectTimeoutMillis = 2_000,
        )

    override fun close() {
        runCatching { server.close() }
        sockets.forEach { runCatching { it.close() } }
    }
}

internal const val TEST_GGA =
    "\$GNGGA,172814.00,3731.12345,N,10501.54321,W,4,18,0.6,1609.344,M,-17.234,M,1.0,0001*"

internal fun validGga(): String {
    val body = TEST_GGA.removePrefix("$").removeSuffix("*")
    return "$" + body + "*" + org.opensurvey.core.nmea.NmeaChecksum.hex(body)
}
