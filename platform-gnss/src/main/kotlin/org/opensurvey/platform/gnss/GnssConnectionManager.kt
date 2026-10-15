// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: GPL-3.0-or-later

package org.opensurvey.platform.gnss

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.opensurvey.core.nmea.GgaMessage
import org.opensurvey.core.nmea.GnssState
import org.opensurvey.core.nmea.GnssStateAggregator
import org.opensurvey.core.nmea.NmeaStreamParser
import org.opensurvey.platform.gnss.transport.GnssTransport
import java.io.IOException
import kotlin.coroutines.coroutineContext

/** Link state shown on the status bar and gating every measurement. */
sealed interface ConnectionState {
    data object Idle : ConnectionState
    data class Connecting(val attempt: Int) : ConnectionState
    data class Connected(val description: String, val sinceMillis: Long) : ConnectionState
    data class Waiting(val failures: Int, val retryInMillis: Long, val reason: String) : ConnectionState
}

/**
 * Owns one receiver link: connect, read, parse, publish, and reconnect forever until [stop].
 *
 * Deliberately free of Android imports so it runs in plain JVM tests with a fake transport.
 *
 * Safety rules baked in:
 * - On any disconnect the published [gnss] state is cleared, so a stale position can never
 *   be measured as if it were live.
 * - A link that stays silent for [Config.staleLinkTimeoutMillis] is torn down and reopened
 *   (Bluetooth sockets sometimes hang without erroring).
 */
class GnssConnectionManager(
    private val scope: CoroutineScope,
    private val transportFactory: () -> GnssTransport,
    private val rawLog: RawLogSink? = null,
    private val config: Config = Config(),
    private val clockMillis: () -> Long = { System.nanoTime() / 1_000_000 },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    data class Config(
        val initialBackoffMillis: Long = 1_000,
        val maxBackoffMillis: Long = 30_000,
        val staleLinkTimeoutMillis: Long = 10_000,
        val requireChecksum: Boolean = true,
        val readBufferBytes: Int = 4096,
    )

    private val _connection = MutableStateFlow<ConnectionState>(ConnectionState.Idle)
    val connection: StateFlow<ConnectionState> = _connection.asStateFlow()

    private val _gnss = MutableStateFlow(GnssState())
    /** Latest merged receiver state; conflated, for UI. */
    val gnss: StateFlow<GnssState> = _gnss.asStateFlow()

    private val _epochs = MutableSharedFlow<GnssState>(
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    /** One emission per GGA epoch, for measurement averaging. */
    val epochs: SharedFlow<GnssState> = _epochs.asSharedFlow()

    private val _stats = MutableStateFlow(NmeaStreamParser.Stats(0, 0, 0, 0, 0))
    val stats: StateFlow<NmeaStreamParser.Stats> = _stats.asStateFlow()

    /**
     * Every chunk of bytes as read from the receiver, before NMEA parsing (e.g. to relay a
     * base receiver's RTCM to a caster). Called on the read thread; must not block.
     */
    @Volatile var rawTap: ((ByteArray, Int, Int) -> Unit)? = null

    @Volatile private var current: GnssTransport? = null
    @Volatile private var lastByteAt = 0L
    @Volatile private var staleTimeout = false
    @Volatile private var lastGga: String? = null
    @Volatile private var lastGgaAt = 0L
    private var job: Job? = null

    /**
     * The newest raw GGA sentence with a valid position, for the NTRIP uplink.
     * Null when there is no fix, no link, or the newest one is older than [maxAgeMillis]:
     * a VRS caster must never be fed a stale position.
     */
    fun latestGgaWithFix(maxAgeMillis: Long = 5_000): String? {
        val gga = lastGga ?: return null
        return if (clockMillis() - lastGgaAt <= maxAgeMillis) gga else null
    }

    val isRunning: Boolean get() = job?.isActive == true

    @Synchronized
    fun start() {
        if (job?.isActive == true) return
        job = scope.launch(ioDispatcher) { runLoop() }
    }

    @Synchronized
    fun stop() {
        job?.cancel()
        job = null
        current?.close() // unblocks a pending connect() or read()
        current = null
        lastGga = null
        _gnss.value = GnssState()
        _connection.value = ConnectionState.Idle
    }

    /** Sends bytes (RTCM corrections, receiver commands). Returns false if not connected. */
    suspend fun sendToReceiver(bytes: ByteArray): Boolean = withContext(ioDispatcher) {
        val t = current ?: return@withContext false
        if (_connection.value !is ConnectionState.Connected) return@withContext false
        try {
            t.write(bytes)
            true
        } catch (_: IOException) {
            false
        }
    }

    private suspend fun runLoop() {
        var failures = 0
        while (coroutineContext.isActive) {
            val transport = transportFactory()
            current = transport
            _connection.value = ConnectionState.Connecting(failures + 1)
            var reason: String
            try {
                transport.connect()
                coroutineContext.ensureActive()
                failures = 0
                _connection.value = ConnectionState.Connected(transport.description, clockMillis())
                readUntilClosed(transport)
                reason = "Receiver closed the link"
            } catch (e: CancellationException) {
                transport.close()
                throw e
            } catch (e: IOException) {
                reason = if (staleTimeout) {
                    "No data for ${config.staleLinkTimeoutMillis / 1000} s"
                } else {
                    e.message ?: e.javaClass.simpleName
                }
            } finally {
                transport.close()
                if (current === transport) current = null
            }

            coroutineContext.ensureActive() // stop() raced us: don't publish a Waiting state
            lastGga = null
            _gnss.value = GnssState()
            failures++
            val wait = backoff(failures)
            _connection.value = ConnectionState.Waiting(failures, wait, reason)
            delay(wait)
        }
    }

    private fun backoff(failures: Int): Long {
        val shift = (failures - 1).coerceIn(0, 16)
        return (config.initialBackoffMillis shl shift).coerceAtMost(config.maxBackoffMillis)
    }

    private suspend fun readUntilClosed(transport: GnssTransport) = coroutineScope {
        val parser = NmeaStreamParser(requireChecksum = config.requireChecksum)
        val aggregator = GnssStateAggregator()
        staleTimeout = false
        lastByteAt = clockMillis()

        val watchdog = launch {
            val tick = (config.staleLinkTimeoutMillis / 4).coerceIn(50, 1_000)
            while (isActive) {
                delay(tick)
                if (clockMillis() - lastByteAt > config.staleLinkTimeoutMillis) {
                    staleTimeout = true
                    transport.close()
                    break
                }
            }
        }

        try {
            val buf = ByteArray(config.readBufferBytes)
            while (true) {
                val n = transport.read(buf) // blocking; close() makes it throw
                if (n < 0) break
                if (n == 0) continue
                val now = clockMillis()
                lastByteAt = now
                rawLog?.write(buf, 0, n)
                rawTap?.let { tap -> runCatching { tap(buf, 0, n) } }
                val messages = parser.feed(buf, 0, n)
                if (messages.isEmpty()) continue
                ensureActive() // never publish after stop()
                for (m in messages) {
                    val update = aggregator.accept(m, now)
                    if (m is GgaMessage) {
                        lastGga = if (m.hasPosition) m.sentence.raw else null
                        lastGgaAt = now
                    }
                    if (update.newEpoch) _epochs.tryEmit(update.state)
                }
                _gnss.value = aggregator.state
                _stats.value = parser.stats
            }
        } finally {
            watchdog.cancel()
        }
    }
}
