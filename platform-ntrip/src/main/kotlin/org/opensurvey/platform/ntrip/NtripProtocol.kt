// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.platform.ntrip

import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.util.Base64

/** What the caster answered to a GET. */
sealed interface NtripResponse {
    /** Corrections follow on [stream] (already de-chunked for NTRIP v2). */
    data class Stream(val stream: InputStream, val version: NtripVersion) : NtripResponse
    /** The caster sent its source table: the mountpoint doesn't exist, or "/" was requested. */
    data class SourceTable(val body: InputStream) : NtripResponse
    data class Unauthorized(val statusLine: String) : NtripResponse
    data class Error(val statusLine: String) : NtripResponse
}

object NtripProtocol {

    fun buildRequest(config: NtripConfig, path: String = config.mountpoint): ByteArray {
        val mount = path.removePrefix("/")
        val sb = StringBuilder()
        when (config.version) {
            NtripVersion.V1 -> {
                sb.append("GET /").append(mount).append(" HTTP/1.0\r\n")
                sb.append("Host: ").append(config.host).append("\r\n")
            }
            NtripVersion.V2 -> {
                sb.append("GET /").append(mount).append(" HTTP/1.1\r\n")
                sb.append("Host: ").append(config.host).append(':').append(config.port).append("\r\n")
                sb.append("Ntrip-Version: Ntrip/2.0\r\n")
                sb.append("Connection: close\r\n")
            }
        }
        sb.append("User-Agent: ").append(config.userAgent).append("\r\n")
        if (config.username.isNotEmpty()) {
            val token = Base64.getEncoder()
                .encodeToString("${config.username}:${config.password}".toByteArray(Charsets.UTF_8))
            sb.append("Authorization: Basic ").append(token).append("\r\n")
        }
        sb.append("Accept: */*\r\n\r\n")
        return sb.toString().toByteArray(Charsets.ISO_8859_1)
    }

    /**
     * Reads the status line and headers, leaving [input] positioned at the first payload byte.
     * Handles v1 (`ICY 200 OK`, `SOURCETABLE 200 OK`) and v2 (HTTP/1.1, optionally chunked).
     */
    @Throws(IOException::class)
    fun readResponse(input: InputStream): NtripResponse {
        val buffered = if (input is BufferedInputStream) input else BufferedInputStream(input, 8192)
        val status = readLine(buffered) ?: throw IOException("Caster closed the connection without answering")

        return when {
            status.startsWith("ICY 200") -> {
                // A few casters send a blank line after ICY. It's stripped lazily: peeking here
                // would block on VRS casters that send nothing until they get the rover's GGA.
                NtripResponse.Stream(SkipLeadingCrlf(buffered), NtripVersion.V1)
            }
            status.startsWith("SOURCETABLE 200") -> {
                skipHeaders(buffered)
                NtripResponse.SourceTable(buffered)
            }
            status.startsWith("HTTP/") -> {
                val code = status.split(' ').getOrNull(1)?.toIntOrNull()
                val headers = skipHeaders(buffered)
                val contentType = headers["content-type"].orEmpty().lowercase()
                val chunked = headers["transfer-encoding"].orEmpty().lowercase().contains("chunked")
                val body: InputStream = if (chunked) ChunkedInputStream(buffered) else buffered
                when {
                    code == 401 || code == 403 -> NtripResponse.Unauthorized(status)
                    code == 200 && contentType.contains("sourcetable") -> NtripResponse.SourceTable(body)
                    code == 200 -> NtripResponse.Stream(body, NtripVersion.V2)
                    else -> NtripResponse.Error(status)
                }
            }
            status.contains("401") -> NtripResponse.Unauthorized(status)
            else -> NtripResponse.Error(status)
        }
    }

    /** Reads header lines up to the blank line; keys lower-cased. */
    private fun skipHeaders(input: InputStream): Map<String, String> {
        val headers = HashMap<String, String>()
        repeat(MAX_HEADERS) {
            val line = readLine(input) ?: return headers
            if (line.isEmpty()) return headers
            val colon = line.indexOf(':')
            if (colon > 0) headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
        }
        throw IOException("Too many response headers")
    }

    /** Reads one CRLF- or LF-terminated line as ISO-8859-1. Null at EOF before any byte. */
    internal fun readLine(input: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val b = input.read()
            if (b < 0) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(b.toChar())
            if (sb.length > MAX_LINE) throw IOException("Response line too long")
        }
    }

    private const val MAX_LINE = 4096
    private const val MAX_HEADERS = 100
}

/**
 * HTTP/1.1 chunked transfer decoding, used by NTRIP v2 casters.
 *
 * Written as a resumable state machine: the client reads with a short socket timeout to
 * run its watchdog, and a timeout in the middle of a chunk header must not lose bytes.
 */
class ChunkedInputStream(private val source: InputStream) : InputStream() {
    private enum class State { HEADER, DATA, DATA_END, EOF }

    private var state = State.HEADER
    private var remaining = 0L
    private val header = StringBuilder()

    override fun read(): Int {
        val one = ByteArray(1)
        return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        while (true) {
            when (state) {
                State.EOF -> return -1
                State.HEADER -> {
                    val c = source.read()
                    if (c < 0) throw IOException("Connection closed before chunk header")
                    if (c == '\n'.code) {
                        val line = header.toString().trim()
                        header.setLength(0)
                        if (line.isEmpty()) continue
                        val size = line.substringBefore(';').trim().toLongOrNull(16)
                            ?: throw IOException("Bad chunk header: $line")
                        if (size == 0L) {
                            state = State.EOF
                            return -1
                        }
                        remaining = size
                        state = State.DATA
                    } else {
                        header.append(c.toChar())
                        if (header.length > 256) throw IOException("Chunk header too long")
                    }
                }
                State.DATA -> {
                    val n = source.read(b, off, minOf(len.toLong(), remaining).toInt())
                    if (n < 0) throw IOException("Connection closed inside a chunk")
                    remaining -= n
                    if (remaining == 0L) state = State.DATA_END
                    return n
                }
                State.DATA_END -> {
                    val c = source.read()
                    if (c < 0) throw IOException("Connection closed after a chunk")
                    if (c == '\n'.code) state = State.HEADER
                }
            }
        }
    }

    override fun available(): Int =
        if (state == State.DATA) minOf(source.available().toLong(), remaining).toInt() else 0

    override fun close() = source.close()
}

/** Drops one CRLF if it is the very first thing in the stream. Safe across read timeouts. */
internal class SkipLeadingCrlf(private val source: InputStream) : InputStream() {
    private var decided = false
    private var heldCr = false
    private var pending = -1

    override fun read(): Int {
        val one = ByteArray(1)
        return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        if (pending >= 0) {
            b[off] = pending.toByte()
            pending = -1
            return 1
        }
        while (!decided) {
            val c = source.read()
            if (c < 0) return -1
            when {
                !heldCr && c == '\r'.code -> heldCr = true
                heldCr && c == '\n'.code -> decided = true // swallow the CRLF
                else -> {
                    decided = true
                    if (!heldCr) {
                        b[off] = c.toByte()
                        return 1
                    }
                    b[off] = '\r'.code.toByte()
                    if (len > 1) {
                        b[off + 1] = c.toByte()
                        return 2
                    }
                    pending = c
                    return 1
                }
            }
        }
        return source.read(b, off, len)
    }

    override fun available(): Int = if (decided && pending < 0) source.available() else 0
    override fun close() = source.close()
}
