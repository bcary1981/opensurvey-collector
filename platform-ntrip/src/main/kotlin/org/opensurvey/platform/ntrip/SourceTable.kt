// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.platform.ntrip

import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** One `STR` record from a caster's source table. */
data class SourceTableEntry(
    val mountpoint: String,
    val identifier: String,
    val format: String,
    val formatDetails: String,
    val navSystems: String,
    val network: String,
    val country: String,
    val latitude: Double?,
    val longitude: Double?,
    /** The caster expects the rover's GGA (VRS or nearest-base). */
    val requiresGga: Boolean,
    /** 0 = single base, 1 = network solution. */
    val isNetworkSolution: Boolean,
    /** N none, B basic, D digest. */
    val authentication: String,
    val fee: Boolean,
    val bitrate: Int?,
) {
    /** Great-circle distance in km to a rover position, for sorting the nearest bases first. */
    fun distanceKmTo(lat: Double, lon: Double): Double? {
        val la = latitude ?: return null
        val lo = longitude ?: return null
        val r = 6371.0088
        val dLat = Math.toRadians(lat - la)
        val dLon = Math.toRadians(lon - lo)
        val a = sin(dLat / 2).pow(2) + cos(Math.toRadians(la)) * cos(Math.toRadians(lat)) * sin(dLon / 2).pow(2)
        return 2 * r * asin(sqrt(a.coerceIn(0.0, 1.0)))
    }
}

object SourceTable {

    /** Parses source table text; non-STR records (CAS, NET) and junk lines are skipped. */
    fun parse(text: String): List<SourceTableEntry> = text.lineSequence()
        .map { it.trimEnd('\r') }
        .takeWhile { !it.startsWith("ENDSOURCETABLE") }
        .filter { it.startsWith("STR;") }
        .mapNotNull(::parseStr)
        .toList()

    private fun parseStr(line: String): SourceTableEntry? {
        val f = line.split(';')
        if (f.size < 12) return null
        fun at(i: Int) = f.getOrElse(i) { "" }.trim()
        val mount = at(1).ifEmpty { return null }
        return SourceTableEntry(
            mountpoint = mount,
            identifier = at(2),
            format = at(3),
            formatDetails = at(4),
            navSystems = at(6),
            network = at(7),
            country = at(8),
            latitude = at(9).toDoubleOrNull(),
            longitude = at(10).toDoubleOrNull()?.let { if (it > 180) it - 360 else it },
            requiresGga = at(11) == "1",
            isNetworkSolution = at(12) == "1",
            authentication = at(15),
            fee = at(16).equals("Y", ignoreCase = true),
            bitrate = at(17).toIntOrNull(),
        )
    }

    /** Reads a source table body until ENDSOURCETABLE or EOF (some casters omit the marker). */
    fun read(body: InputStream, maxBytes: Int = 4 * 1024 * 1024): List<SourceTableEntry> {
        val sb = StringBuilder()
        val buf = ByteArray(8192)
        while (sb.length < maxBytes) {
            val n = body.read(buf)
            if (n < 0) break
            sb.append(String(buf, 0, n, Charsets.ISO_8859_1))
            if (sb.contains("ENDSOURCETABLE")) break
        }
        return parse(sb.toString())
    }

    /**
     * Fetches the caster's source table (GET /). Blocking: call on an IO dispatcher.
     * Throws [NtripException] with a user-facing message on failure.
     */
    fun fetch(config: NtripConfig, sockets: NtripSocketFactory = NtripSocketFactory.Default): List<SourceTableEntry> {
        val socket = sockets.open(config)
        socket.use { s ->
            s.soTimeout = config.connectTimeoutMillis
            s.getOutputStream().apply {
                write(NtripProtocol.buildRequest(config, path = ""))
                flush()
            }
            return when (val r = NtripProtocol.readResponse(s.getInputStream())) {
                is NtripResponse.SourceTable -> read(r.body)
                // Some casters answer GET / with a plain 200 text body.
                is NtripResponse.Stream -> read(r.stream)
                is NtripResponse.Unauthorized -> throw NtripException("Caster rejected the username or password")
                is NtripResponse.Error -> throw NtripException("Caster error: ${r.statusLine}")
            }
        }
    }
}

class NtripException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** Opens the TCP (or TLS) connection; swappable for tests. */
fun interface NtripSocketFactory {
    @Throws(IOException::class)
    fun open(config: NtripConfig): Socket

    companion object {
        val Default = NtripSocketFactory { config ->
            val plain = Socket()
            try {
                plain.connect(InetSocketAddress(config.host, config.port), config.connectTimeoutMillis)
                plain.tcpNoDelay = true
                plain.keepAlive = true
                if (!config.useTls) {
                    plain
                } else {
                    val tls = (SSLSocketFactory.getDefault() as SSLSocketFactory)
                        .createSocket(plain, config.host, config.port, true) as SSLSocket
                    tls.startHandshake()
                    tls
                }
            } catch (e: IOException) {
                runCatching { plain.close() }
                throw e
            }
        }
    }
}
