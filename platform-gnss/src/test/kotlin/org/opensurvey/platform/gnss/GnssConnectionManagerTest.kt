// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: GPL-3.0-or-later

package org.opensurvey.platform.gnss

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.opensurvey.core.nmea.FixQuality
import org.opensurvey.core.nmea.NmeaChecksum
import org.opensurvey.core.nmea.receivers.CommandSet
import org.opensurvey.platform.gnss.transport.GnssTransport
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class GnssConnectionManagerTest {

    private fun nmea(body: String) = "$" + body + "*" + NmeaChecksum.hex(body) + "\r\n"

    private val gga = nmea("GNGGA,172814.00,3731.12345,N,10501.54321,W,4,18,0.6,1609.344,M,-17.234,M,1.0,0001")
    private val gst = nmea("GNGST,172814.00,0.006,0.010,0.008,45.0,0.009,0.012,0.015")

    /** Delivers queued chunks, then blocks (a silent receiver) until closed. */
    private class FakeTransport(
        chunks: List<ByteArray>,
        private val failConnect: Boolean = false,
    ) : GnssTransport {
        private val queue = LinkedBlockingQueue(chunks)
        @Volatile var closed = false
        val written = CopyOnWriteArrayList<ByteArray>()
        override val description = "fake"
        override fun connect() { if (failConnect) throw IOException("no route") }
        override fun read(buffer: ByteArray): Int {
            while (true) {
                if (closed) throw IOException("closed")
                val c = queue.poll(20, TimeUnit.MILLISECONDS) ?: continue
                c.copyInto(buffer)
                return c.size
            }
        }
        override fun write(bytes: ByteArray) { if (closed) throw IOException("closed"); written += bytes }
        override fun close() { closed = true }
    }

    private val fastConfig = GnssConnectionManager.Config(
        initialBackoffMillis = 50, maxBackoffMillis = 200, staleLinkTimeoutMillis = 300,
    )

    private suspend fun until(timeoutMs: Long = 3_000, cond: () -> Boolean) = withTimeout(timeoutMs) {
        while (!cond()) delay(10)
    }

    @Test
    fun `connects, parses split chunks, emits epochs and forwards RTCM`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val bytes = (gga + gst).toByteArray()
        val fake = FakeTransport(listOf(bytes.copyOfRange(0, 30), bytes.copyOfRange(30, bytes.size)))
        val m = GnssConnectionManager(scope, { fake }, config = fastConfig.copy(staleLinkTimeoutMillis = 5_000))
        val epoch = async(Dispatchers.IO) { withTimeout(3_000) { m.epochs.first() } }
        delay(50) // let the collector subscribe before data flows
        m.start()

        until { m.gnss.value.precisionMatchesEpoch }
        assertTrue(m.connection.value is ConnectionState.Connected)
        assertEquals(FixQuality.RTK_FIXED, m.gnss.value.fixQuality)
        assertEquals(FixQuality.RTK_FIXED, epoch.await().fixQuality)
        assertEquals(2L, m.stats.value.accepted)
        assertTrue(m.latestGgaWithFix()!!.startsWith("\$GNGGA,172814.00"))
        assertEquals(null, m.latestGgaWithFix(maxAgeMillis = -1)) // too old

        val rtcm = byteArrayOf(0xD3.toByte(), 0x00, 0x00)
        assertTrue(m.sendToReceiver(rtcm))
        assertEquals(1, fake.written.size)

        m.stop()
        assertEquals(ConnectionState.Idle, m.connection.value)
        assertTrue(fake.closed)
        assertFalse(m.gnss.value.hasPosition)
        assertEquals(null, m.latestGgaWithFix())
        scope.cancel()
    }

    @Test
    fun `failed connects back off and retry until one succeeds`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val attempts = AtomicInteger()
        val waits = CopyOnWriteArrayList<ConnectionState.Waiting>()
        val m = GnssConnectionManager(scope, {
            val n = attempts.incrementAndGet()
            FakeTransport(listOf(gga.toByteArray()), failConnect = n < 3)
        }, config = fastConfig.copy(staleLinkTimeoutMillis = 5_000))
        val watcher = scope.async { m.connection.collect { if (it is ConnectionState.Waiting) waits += it } }
        m.start()
        until { m.gnss.value.hasPosition }
        assertEquals(3, attempts.get())
        assertEquals(listOf(50L, 100L), waits.map { it.retryInMillis })
        assertEquals("no route", waits.first().reason)
        m.stop()
        watcher.cancel()
        scope.cancel()
    }

    @Test
    fun `silent link is torn down, state cleared, and reopened`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val transports = CopyOnWriteArrayList<FakeTransport>()
        val m = GnssConnectionManager(scope, {
            FakeTransport(listOf(gga.toByteArray())).also { transports += it }
        }, config = fastConfig)
        m.start()
        until { m.gnss.value.hasPosition }
        // No more data arrives: the watchdog must close the first link and a second one opens.
        until { transports.size >= 2 }
        assertTrue(transports[0].closed)
        val reason = (m.connection.value as? ConnectionState.Waiting)?.reason
        if (reason != null) assertTrue(reason.startsWith("No data"))
        m.stop()
        scope.cancel()
    }

    @Test
    fun `stop unblocks a hung read promptly`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val fake = FakeTransport(emptyList())
        val m = GnssConnectionManager(scope, { fake }, config = fastConfig.copy(staleLinkTimeoutMillis = 60_000))
        m.start()
        until { m.connection.value is ConnectionState.Connected }
        m.stop()
        until(500) { fake.closed && !m.isRunning }
        delay(200) // nothing may republish after stop
        assertEquals(ConnectionState.Idle, m.connection.value)
        scope.cancel()
    }

    @Test
    fun `detects the receiver, configures Septentrio on the port its prompt names, and shows replies`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val queue = LinkedBlockingQueue<ByteArray>()
        val written = CopyOnWriteArrayList<String>()
        val fake = object : GnssTransport {
            @Volatile var closed = false
            override val description = "fake septentrio"
            override fun connect() = Unit
            override fun read(buffer: ByteArray): Int {
                while (true) {
                    if (closed) throw IOException("closed")
                    val c = queue.poll(20, TimeUnit.MILLISECONDS) ?: continue
                    c.copyInto(buffer)
                    return c.size
                }
            }
            override fun write(bytes: ByteArray) {
                val t = bytes.toString(Charsets.US_ASCII)
                written += t
                // The receiver answers the escape sequence with its prompt, without a newline.
                if (t.contains("SSSSSSSSSS")) queue.put("\r\nBT01>".toByteArray())
                else if (t.startsWith("sno")) queue.put("\$R: ${t.trim()}\r\n  NMEAOutput, Stream9\r\nBT01>".toByteArray())
            }
            override fun close() { closed = true }
        }
        queue.put(gga.toByteArray())
        val m = GnssConnectionManager(scope, { fake }, config = fastConfig.copy(staleLinkTimeoutMillis = 5_000))
        m.start()
        until { m.receiver.value.hasPosition }
        assertTrue(m.receiver.value.problems().any { it.startsWith("No GST") })

        val result = m.configure(CommandSet.SEPTENTRIO, 5, save = true)
        assertTrue(result.startsWith("Sent 4 "), result)
        assertTrue(written.any { it == "sdio, BT01, auto, +NMEA\r" })
        assertTrue(written.any { it == "sno, Stream9, BT01, GGA+GST+RMC, msec200\r" })
        assertEquals(CommandSet.SEPTENTRIO, m.receiver.value.commands)
        until { m.replies.value.any { it.startsWith("\$R: sno") } }
        assertTrue("BT01>" in m.replies.value)
        assertFalse(m.replies.value.any { it.startsWith("\$GNGGA") })

        assertTrue(m.sendCommand("lif, Identification"))
        assertEquals("lif, Identification\r\n", written.last())
        assertEquals("This receiver has no public command set: use the maker's app (see the setup notes).", m.configure(CommandSet.NONE, 1, false))
        m.stop()
        assertEquals("Not connected.", m.configure(CommandSet.UBX, 1, false))
        scope.cancel()
    }
}
