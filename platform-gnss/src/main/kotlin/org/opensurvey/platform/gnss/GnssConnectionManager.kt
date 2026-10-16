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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.opensurvey.core.nmea.GgaMessage
import org.opensurvey.core.nmea.GnssState
import org.opensurvey.core.nmea.GnssStateAggregator
import org.opensurvey.core.nmea.NmeaStreamParser
import org.opensurvey.core.nmea.receivers.CommandSet
import org.opensurvey.core.nmea.receivers.ReceiverDetector
import org.opensurvey.core.nmea.receivers.ReceiverReport
import org.opensurvey.core.nmea.receivers.ReceiverSetup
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

    private val _receiver = MutableStateFlow(ReceiverReport())
    /** Who made the receiver and whether its NMEA has what survey work needs; reset per connection. */
    val receiver: StateFlow<ReceiverReport> = _receiver.asStateFlow()

    private val _replies = MutableStateFlow<List<String>>(emptyList())
    /** Recent lines from the receiver that aren't standard NMEA: command replies, prompts, banners. */
    val replies: StateFlow<List<String>> = _replies.asStateFlow()
    private val replyLine = StringBuilder()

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

    /** Sends one typed command line (a terminal), with the line ending most receivers accept. */
    suspend fun sendCommand(text: String, ending: String = "\r\n"): Boolean {
        if (text.isEmpty()) return false
        addReply("> $text")
        return sendToReceiver((text + ending).toByteArray(Charsets.US_ASCII))
    }

    /**
     * Switches on the NMEA the app needs (GGA, GST, RMC at [rateHz]; GSA, GSV, ZDA at 1 Hz) with
     * [set]'s documented commands, on the port the app is connected to. Returns what happened,
     * in words. Septentrio first needs its command prompt, which names the port.
     */
    suspend fun configure(set: CommandSet, rateHz: Int, save: Boolean): String {
        if (_connection.value !is ConnectionState.Connected) return "Not connected."
        if (set == CommandSet.NONE) return "This receiver has no public command set: use the maker's app (see the setup notes)."
        var port: String? = null
        if (set == CommandSet.SEPTENTRIO) {
            port = _receiver.value.septentrioPort
            if (port == null) {
                sendToReceiver(ReceiverSetup.SEPTENTRIO_WAKE.bytes)
                port = withTimeoutOrNull(3_000) { receiver.first { it.septentrioPort != null } }?.septentrioPort
            }
            if (port == null) return "No Septentrio command prompt came back. Check that the port accepts commands (input: CMD) and try again."
        }
        val commands = ReceiverSetup.commands(set, rateHz, save, port)
        for ((i, c) in commands.withIndex()) {
            addReply("> ${c.label}")
            if (!sendToReceiver(c.bytes)) return "The link dropped after ${i} of ${commands.size} commands."
            delay(c.pauseMillis)
        }
        val where = port?.let { " on $it" } ?: ""
        val saved = if (save) ", saved to the receiver" else " (until the receiver restarts)"
        return "Sent ${commands.size} ${set.label} commands$where for $rateHz Hz$saved. Watch the sentence list below fill in."
    }

    private fun addReply(line: String) {
        _replies.value = (_replies.value + line).takeLast(MAX_REPLIES)
    }

    /** Collects printable lines that aren't routine NMEA, for the terminal. */
    private fun scanReplies(buf: ByteArray, n: Int) {
        for (i in 0 until n) {
            val c = (buf[i].toInt() and 0xFF)
            // A Septentrio prompt ("COM1>") ends without a newline.
            val prompt = c == '>'.code && PROMPT.matches(replyLine.trim())
            if (c == 0x0D || c == 0x0A || prompt) {
                if (prompt) replyLine.append('>')
                val t = replyLine.toString().trim()
                replyLine.setLength(0)
                val readable = t.length >= 3 && t.all { it.code in 0x20..0x7E } && t.any { it.isLetter() }
                if (readable && !ROUTINE.containsMatchIn(t)) addReply(t.take(200))
            } else if (replyLine.length < 400) {
                replyLine.append(if (c in 0x20..0x7E) c.toChar() else '\u0000')
            } else {
                replyLine.setLength(0)
            }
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
        val detector = ReceiverDetector(clockMillis)
        _receiver.value = ReceiverReport()
        replyLine.setLength(0)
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
                _receiver.value = detector.feed(buf, 0, n)
                scanReplies(buf, n)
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

    private companion object {
        const val MAX_REPLIES = 40
        /** Standard talker NMEA (\$GPGGA, \$GNRMC…): not interesting in a terminal. */
        val ROUTINE = Regex("^\\$(GP|GN|GL|GA|GB|GQ|GI|BD)[A-Z]{3},")
        val PROMPT = Regex("[A-Z]{2,4}\\d{1,2}")
    }
}
