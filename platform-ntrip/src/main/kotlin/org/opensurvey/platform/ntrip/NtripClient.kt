// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.platform.ntrip

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.opensurvey.core.nmea.NmeaChecksum
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket
import java.net.SocketTimeoutException
import kotlin.coroutines.coroutineContext

sealed interface NtripState {
    data object Idle : NtripState
    data class Connecting(val attempt: Int) : NtripState
    /** Connected; [waitingForGga] means a VRS mountpoint is waiting for the rover's first position. */
    data class Streaming(val mountpoint: String, val sinceMillis: Long, val waitingForGga: Boolean) : NtripState
    data class Waiting(val failures: Int, val retryInMillis: Long, val reason: String) : NtripState
    /** Retrying won't help (bad login, unknown mountpoint). The user must change settings. */
    data class Stopped(val reason: String) : NtripState
}

data class NtripStats(
    val bytesReceived: Long = 0,
    val lastDataAtMillis: Long? = null,
    val ggaSent: Long = 0,
    val rtcm: RtcmStats = RtcmStats(),
) {
    /** Seconds since the last correction bytes arrived (the caster side of correction age). */
    fun dataAgeSeconds(nowMillis: Long): Double? = lastDataAtMillis?.let { (nowMillis - it) / 1000.0 }
}

/**
 * NTRIP client session: connects to a caster, forwards every correction byte unchanged to
 * [sendToReceiver], uplinks the rover's GGA, and reconnects with backoff until [stop].
 *
 * @param latestGga returns the newest raw GGA sentence from the receiver when it has a
 *   position, else null. Read on each uplink so the caster always gets the current position.
 */
class NtripClient(
    private val scope: CoroutineScope,
    private val config: NtripConfig,
    private val sendToReceiver: suspend (ByteArray) -> Unit,
    private val latestGga: () -> String?,
    private val sockets: NtripSocketFactory = NtripSocketFactory.Default,
    private val clockMillis: () -> Long = { System.nanoTime() / 1_000_000 },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val initialBackoffMillis: Long = 2_000,
    private val maxBackoffMillis: Long = 60_000,
) {
    private val _state = MutableStateFlow<NtripState>(NtripState.Idle)
    val state: StateFlow<NtripState> = _state.asStateFlow()

    private val _stats = MutableStateFlow(NtripStats())
    val stats: StateFlow<NtripStats> = _stats.asStateFlow()

    @Volatile private var socket: Socket? = null
    @Volatile private var staleTimeout = false
    @Volatile private var sessionHadData = false
    private var job: Job? = null

    val isRunning: Boolean get() = job?.isActive == true

    @Synchronized
    fun start() {
        if (job?.isActive == true) return
        _stats.value = NtripStats()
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
            sessionHadData = false
            var reason: String
            try {
                val s = sockets.open(config)
                socket = s
                coroutineContext.ensureActive()
                s.use { stream(it) }
                reason = "Caster closed the connection"
            } catch (e: CancellationException) {
                throw e
            } catch (e: FatalNtripError) {
                coroutineContext.ensureActive()
                _state.value = NtripState.Stopped(e.message ?: "Stopped")
                return
            } catch (e: IOException) {
                reason = when {
                    staleTimeout -> "No corrections for ${config.staleTimeoutMillis / 1000} s"
                    else -> e.message ?: e.javaClass.simpleName
                }
            } finally {
                runCatching { socket?.close() }
                socket = null
            }
            coroutineContext.ensureActive()
            if (sessionHadData) failures = 0 // a working session resets the backoff
            failures++
            val wait = (initialBackoffMillis shl (failures - 1).coerceIn(0, 16)).coerceAtMost(maxBackoffMillis)
            _state.value = NtripState.Waiting(failures, wait, reason)
            delay(wait)
        }
    }

    private suspend fun stream(s: Socket) = coroutineScope {
        staleTimeout = false
        s.soTimeout = config.connectTimeoutMillis
        val out = s.getOutputStream()
        val firstGga = if (config.sendGga) latestGga()?.let(::uplinkGga) else null

        out.write(NtripProtocol.buildRequest(config))
        // NTRIP v1 VRS casters often need the GGA right after the request, before answering.
        if (firstGga != null && config.version == NtripVersion.V1) writeGga(out, firstGga)
        out.flush()

        val input: InputStream = when (val r = NtripProtocol.readResponse(s.getInputStream())) {
            is NtripResponse.Stream -> r.stream
            is NtripResponse.Unauthorized ->
                throw FatalNtripError("Caster rejected the username or password (${r.statusLine.trim()})")
            is NtripResponse.SourceTable ->
                throw FatalNtripError("Mountpoint \"${config.mountpoint}\" not found on this caster")
            is NtripResponse.Error -> throw IOException("Caster error: ${r.statusLine.trim()}")
        }

        val monitor = Rtcm3Monitor()
        var lastData = clockMillis()
        var gotData = false
        _state.value = NtripState.Streaming(config.mountpoint, clockMillis(), waitingForGga = config.sendGga && firstGga == null)

        // GGA uplink. Sends at once if a position exists, then every interval.
        val uplink = if (!config.sendGga) null else launch {
            var sentOnce = firstGga != null && config.version == NtripVersion.V1
            if (firstGga != null && !sentOnce) {
                writeGga(out, firstGga)
                sentOnce = true
            }
            while (isActive) {
                delay(if (sentOnce) config.ggaIntervalSeconds * 1000L else 1000L)
                val gga = latestGga()?.let(::uplinkGga) ?: continue
                try {
                    writeGga(out, gga)
                    sentOnce = true
                } catch (_: IOException) {
                    break // the read loop will notice the dead socket
                }
            }
        }

        // Read with a short timeout so silence is noticed without a separate watchdog thread.
        s.soTimeout = READ_POLL_MILLIS
        val buf = ByteArray(4096)
        try {
            while (true) {
                ensureActive()
                val n = try {
                    input.read(buf)
                } catch (_: SocketTimeoutException) {
                    if (clockMillis() - lastData > config.staleTimeoutMillis) {
                        staleTimeout = true
                        throw IOException("No corrections")
                    }
                    continue
                }
                if (n < 0) break
                if (n == 0) continue
                val now = clockMillis()
                lastData = now
                val chunk = buf.copyOf(n)
                sendToReceiver(chunk)
                monitor.feed(chunk)
                if (!gotData) {
                    gotData = true
                    sessionHadData = true
                    _state.value = NtripState.Streaming(config.mountpoint, now, waitingForGga = false)
                }
                _stats.update {
                    it.copy(bytesReceived = it.bytesReceived + n, lastDataAtMillis = now, rtcm = monitor.stats)
                }
            }
        } finally {
            uplink?.cancel()
        }
    }

    private val writeLock = Any()

    private fun writeGga(out: OutputStream, gga: String) {
        synchronized(writeLock) {
            out.write((gga + "\r\n").toByteArray(Charsets.US_ASCII))
            out.flush()
        }
        _stats.update { it.copy(ggaSent = it.ggaSent + 1) }
    }

    private fun uplinkGga(raw: String): String = if (config.forceGpTalker) GgaUplink.asGpTalker(raw) else raw.trim()

    private class FatalNtripError(message: String) : IOException(message)

    private companion object {
        const val READ_POLL_MILLIS = 1_000
    }
}

object GgaUplink {
    /** Rewrites any `$xxGGA` to `$GPGGA` with a fresh checksum; other text is returned trimmed. */
    fun asGpTalker(raw: String): String {
        val line = raw.trim()
        if (line.length < 7 || line[0] != '$' || line.substring(3, 6) != "GGA") return line
        val body = "GP" + line.substring(3).substringBefore('*')
        return "$" + body + "*" + NmeaChecksum.hex(body)
    }
}
