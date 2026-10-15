// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.platform.ntrip

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Base64
import kotlin.coroutines.coroutineContext

/** Where a base station's corrections are pushed. */
data class NtripServerConfig(
    val host: String,
    val port: Int = 2101,
    val mountpoint: String,
    val password: String,
    /** Only for NTRIP 2 casters, which log in with user and password. */
    val username: String = "",
    val version: NtripVersion = NtripVersion.V1,
) {
    init {
        require(host.isNotBlank()) { "Caster host is required" }
        require(port in 1..65535) { "Port must be 1–65535" }
        require(mountpoint.isNotBlank() && !mountpoint.contains(' ')) { "Mountpoint is required, without spaces" }
    }

    override fun toString(): String = "NtripServerConfig($host:$port/$mountpoint, $version, password=***)"
}

data class NtripServerStats(val framesSent: Long = 0, val bytesSent: Long = 0, val framesDropped: Long = 0, val lastSentAtMillis: Long? = null)

/**
 * NTRIP server: pushes a base receiver's RTCM 3 frames to a caster, so rovers anywhere can use
 * the crew's own base through any caster (rtk2go, a company caster, a self-hosted one) instead
 * of a paid radio or relay. Reconnects with backoff; frames queued while disconnected are kept
 * only briefly (stale corrections are worse than none).
 */
class NtripServer(
    private val scope: CoroutineScope,
    private val config: NtripServerConfig,
    private val clockMillis: () -> Long = { System.nanoTime() / 1_000_000 },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val initialBackoffMillis: Long = 2_000,
    private val maxBackoffMillis: Long = 60_000,
) {
    private val _state = MutableStateFlow<NtripState>(NtripState.Idle)
    val state: StateFlow<NtripState> = _state.asStateFlow()

    private val _stats = MutableStateFlow(NtripServerStats())
    val stats: StateFlow<NtripServerStats> = _stats.asStateFlow()

    // About ten seconds of a typical 1 Hz MSM stream; older frames are dropped first.
    private val queue = Channel<ByteArray>(64, BufferOverflow.DROP_OLDEST) { _stats.update { it.copy(framesDropped = it.framesDropped + 1) } }
    @Volatile private var socket: Socket? = null
    private var job: Job? = null

    /** Queues one complete RTCM 3 frame for the caster. Never blocks. */
    fun send(frame: ByteArray) {
        queue.trySend(frame)
    }

    @Synchronized
    fun start() {
        if (job?.isActive == true) return
        job = scope.launch(ioDispatcher) { runLoop() }
    }

    @Synchronized
    fun stop() {
        job?.cancel()
        job = null
        runCatching { socket?.close() }
        socket = null
        _state.value = NtripState.Idle
    }

    private suspend fun runLoop() {
        var failures = 0
        while (coroutineContext.isActive) {
            _state.value = NtripState.Connecting(failures + 1)
            var sent = false
            val reason: String = try {
                Socket().use { s ->
                    socket = s
                    s.connect(InetSocketAddress(config.host, config.port), 10_000)
                    s.soTimeout = 10_000
                    login(s)
                    _state.value = NtripState.Streaming(config.mountpoint, clockMillis(), waitingForGga = false)
                    val out = s.getOutputStream()
                    while (coroutineContext.isActive) {
                        // A caster expects data; if the base goes quiet, say so rather than hang.
                        val frame = withTimeoutOrNull(30_000) { queue.receive() }
                            ?: throw IOException("No corrections from the base receiver for 30 s")
                        write(out, frame)
                        sent = true
                        _stats.update { it.copy(framesSent = it.framesSent + 1, bytesSent = it.bytesSent + frame.size, lastSentAtMillis = clockMillis()) }
                    }
                    "Stopped"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: FatalServerError) {
                _state.value = NtripState.Stopped(e.message ?: "Refused by the caster")
                return
            } catch (e: IOException) {
                e.message ?: e.javaClass.simpleName
            } finally {
                socket = null
            }
            coroutineContext.ensureActive()
            if (sent) failures = 0
            failures++
            val wait = (initialBackoffMillis shl (failures - 1).coerceIn(0, 16)).coerceAtMost(maxBackoffMillis)
            _state.value = NtripState.Waiting(failures, wait, reason)
            delay(wait)
        }
    }

    private fun login(s: Socket) {
        val out = s.getOutputStream()
        val request = when (config.version) {
            NtripVersion.V1 -> "SOURCE ${config.password} /${config.mountpoint}\r\nSource-Agent: NTRIP OpenSurveyCollector/1.0\r\n\r\n"
            NtripVersion.V2 -> {
                val auth = Base64.getEncoder().encodeToString("${config.username}:${config.password}".toByteArray(Charsets.UTF_8))
                "POST /${config.mountpoint} HTTP/1.1\r\nHost: ${config.host}:${config.port}\r\nNtrip-Version: Ntrip/2.0\r\n" +
                    "User-Agent: NTRIP OpenSurveyCollector/1.0\r\nAuthorization: Basic $auth\r\nConnection: close\r\n" +
                    "Transfer-Encoding: chunked\r\n\r\n"
            }
        }
        out.write(request.toByteArray(Charsets.ISO_8859_1))
        out.flush()
        val status = NtripProtocol.readLine(s.getInputStream())?.trim() ?: throw IOException("Caster closed the connection")
        val ok = status.startsWith("ICY 200") || status.startsWith("OK") || Regex("^HTTP/1\\.[01] 200").containsMatchIn(status)
        if (!ok) {
            // Wrong password or a mountpoint in use won't fix itself by retrying.
            if (status.contains("password", true) || status.contains("401") || status.contains("409") || status.contains("in use", true)) {
                throw FatalServerError("Caster refused: $status")
            }
            throw IOException("Caster answered: $status")
        }
        // HTTP casters send headers after the status line; ICY ones send nothing more. Don't wait for them.
    }

    private fun write(out: OutputStream, frame: ByteArray) {
        if (config.version == NtripVersion.V2) {
            out.write("${Integer.toHexString(frame.size)}\r\n".toByteArray(Charsets.ISO_8859_1))
            out.write(frame)
            out.write("\r\n".toByteArray(Charsets.ISO_8859_1))
        } else out.write(frame)
        out.flush()
    }

    private class FatalServerError(message: String) : IOException(message)
}

/**
 * Pulls complete, CRC-checked RTCM 3 frames out of a receiver's byte stream, which may also
 * carry NMEA and other binary data.
 */
class Rtcm3Framer {
    private var buf = ByteArray(4096)
    private var len = 0

    fun feed(data: ByteArray, offset: Int = 0, length: Int = data.size - offset): List<ByteArray> {
        if (len + length > buf.size) buf = buf.copyOf(maxOf(buf.size * 2, len + length))
        System.arraycopy(data, offset, buf, len, length)
        len += length
        val out = ArrayList<ByteArray>()
        var i = 0
        while (i < len) {
            if ((buf[i].toInt() and 0xFF) != 0xD3) { i++; continue }
            if (len - i < 3) break
            val payload = ((buf[i + 1].toInt() and 0x03) shl 8) or (buf[i + 2].toInt() and 0xFF)
            val total = 3 + payload + 3
            if (len - i < total) break
            val crc = Rtcm3Monitor.crc24q(buf, i, 3 + payload)
            val got = ((buf[i + 3 + payload].toInt() and 0xFF) shl 16) or ((buf[i + 4 + payload].toInt() and 0xFF) shl 8) or (buf[i + 5 + payload].toInt() and 0xFF)
            if (crc == got && (buf[i + 1].toInt() and 0xFC) == 0) {
                out += buf.copyOfRange(i, i + total)
                i += total
            } else i++
        }
        System.arraycopy(buf, i, buf, 0, len - i)
        len -= i
        if (len > 2048) len = 0 // garbage with no frame start: don't grow forever
        return out
    }
}
