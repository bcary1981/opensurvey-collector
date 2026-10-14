// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.platform.ntrip

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicReference

class NtripClientTest {

    private suspend fun until(timeoutMs: Long = 5_000, cond: () -> Boolean) = withTimeout(timeoutMs) {
        while (!cond()) delay(10)
    }

    private class Receiver {
        private val buf = ByteArrayOutputStream()
        val sink: suspend (ByteArray) -> Unit = { synchronized(buf) { buf.write(it) } }
        fun bytes(): ByteArray = synchronized(buf) { buf.toByteArray() }
    }

    private val corrections = rtcm1005(2003, -1288398.1234, -4718466.5678, 3954870.0001) +
        rtcmFiller(1077) + rtcmFiller(1087) + rtcmFiller(1097)

    @Test
    fun `v1 ICY stream reaches the receiver byte for byte, with GGA uplink`() = runBlocking {
        val caster = FakeCaster { s, _ ->
            readRequest(s)
            collectGga(s)
            val out = s.getOutputStream()
            out.write("ICY 200 OK\r\n".toByteArray())
            // Send in two bursts to exercise partial frames.
            out.write(corrections, 0, 25); out.flush()
            Thread.sleep(50)
            out.write(corrections, 25, corrections.size - 25); out.flush()
            Thread.sleep(3_000)
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val rx = Receiver()
        val client = NtripClient(scope, caster.config(), rx.sink, { validGga() })
        client.start()

        until { rx.bytes().size == corrections.size }
        assertTrue(corrections.contentEquals(rx.bytes()))
        val st = client.state.value as NtripState.Streaming
        assertEquals(false, st.waitingForGga)
        assertEquals(2003, client.stats.value.rtcm.base?.stationId)
        assertEquals(4L, client.stats.value.rtcm.frames)

        val req = caster.requests.first()
        assertTrue(req.startsWith("GET /RTCM3 HTTP/1.0"))
        until { caster.ggaReceived.size >= 2 } // first right after the request, then every 1 s
        assertTrue(caster.ggaReceived.all { it.startsWith("\$GPGGA,172814.00") })

        client.stop()
        assertEquals(NtripState.Idle, client.state.value)
        caster.close(); scope.cancel()
    }

    @Test
    fun `v2 chunked stream is de-chunked before reaching the receiver`() = runBlocking {
        val caster = FakeCaster { s, _ ->
            readRequest(s)
            collectGga(s)
            val out = s.getOutputStream()
            out.write("HTTP/1.1 200 OK\r\nNtrip-Version: Ntrip/2.0\r\nContent-Type: gnss/data\r\nTransfer-Encoding: chunked\r\n\r\n".toByteArray())
            var i = 0
            while (i < corrections.size) {
                val n = minOf(33, corrections.size - i)
                out.write("${Integer.toHexString(n)}\r\n".toByteArray())
                out.write(corrections, i, n)
                out.write("\r\n".toByteArray())
                out.flush()
                i += n
                Thread.sleep(5)
            }
            Thread.sleep(3_000)
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val rx = Receiver()
        val client = NtripClient(scope, caster.config(version = NtripVersion.V2), rx.sink, { validGga() })
        client.start()
        until { rx.bytes().size == corrections.size }
        assertTrue(corrections.contentEquals(rx.bytes()))
        assertTrue(caster.requests.first().contains("Ntrip-Version: Ntrip/2.0"))
        until { caster.ggaReceived.isNotEmpty() }
        client.stop(); caster.close(); scope.cancel()
    }

    @Test
    fun `bad password stops without retrying`() = runBlocking {
        val caster = FakeCaster { s, _ ->
            readRequest(s)
            s.getOutputStream().write("HTTP/1.1 401 Unauthorized\r\nWWW-Authenticate: Basic realm=\"x\"\r\n\r\n".toByteArray())
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val client = NtripClient(scope, caster.config(version = NtripVersion.V2), Receiver().sink, { null })
        client.start()
        until { client.state.value is NtripState.Stopped }
        assertTrue((client.state.value as NtripState.Stopped).reason.contains("username or password"))
        delay(300)
        assertEquals(1, caster.connections.get())
        caster.close(); scope.cancel()
    }

    @Test
    fun `unknown mountpoint stops with a clear message`() = runBlocking {
        val caster = FakeCaster { s, _ ->
            readRequest(s)
            s.getOutputStream().write("SOURCETABLE 200 OK\r\nContent-Type: text/plain\r\n\r\nENDSOURCETABLE\r\n".toByteArray())
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val client = NtripClient(scope, caster.config(mount = "TYPO"), Receiver().sink, { null })
        client.start()
        until { client.state.value is NtripState.Stopped }
        assertTrue((client.state.value as NtripState.Stopped).reason.contains("TYPO"))
        caster.close(); scope.cancel()
    }

    @Test
    fun `dropped connection backs off and reconnects`() = runBlocking {
        val caster = FakeCaster { s, n ->
            readRequest(s)
            s.getOutputStream().write("ICY 200 OK\r\n".toByteArray())
            s.getOutputStream().write(rtcmFiller(1077))
            s.getOutputStream().flush()
            if (n >= 2) Thread.sleep(3_000) // first connection drops at once, second stays
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val waits = AtomicReference<NtripState.Waiting?>()
        val client = NtripClient(
            scope, caster.config(), Receiver().sink, { null },
            initialBackoffMillis = 100, maxBackoffMillis = 400,
        )
        val watcher = scope.launchWatch(client, waits)
        client.start()
        until { caster.connections.get() >= 2 && client.state.value is NtripState.Streaming }
        assertEquals("Caster closed the connection", waits.get()?.reason)
        assertEquals(100L, waits.get()?.retryInMillis) // a session that delivered data resets backoff
        client.stop(); watcher.cancel(); caster.close(); scope.cancel()
    }

    @Test
    fun `silent caster is detected and reconnected`() = runBlocking {
        val caster = FakeCaster { s, _ ->
            readRequest(s)
            s.getOutputStream().write("ICY 200 OK\r\n".toByteArray())
            s.getOutputStream().write(rtcmFiller(1077))
            s.getOutputStream().flush()
            Thread.sleep(10_000) // then nothing: a hung caster
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val waits = AtomicReference<NtripState.Waiting?>()
        val client = NtripClient(
            scope, caster.config(), Receiver().sink, { null },
            initialBackoffMillis = 100,
        )
        val watcher = scope.launchWatch(client, waits)
        client.start()
        until(8_000) { caster.connections.get() >= 2 }
        assertTrue(waits.get()!!.reason.startsWith("No corrections"))
        client.stop(); watcher.cancel(); caster.close(); scope.cancel()
    }

    @Test
    fun `VRS without a position yet reports waiting for GGA`() = runBlocking {
        val caster = FakeCaster { s, _ ->
            readRequest(s)
            s.getOutputStream().write("ICY 200 OK\r\n".toByteArray())
            s.getOutputStream().flush()
            Thread.sleep(3_000)
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val client = NtripClient(scope, caster.config(), Receiver().sink, { null })
        client.start()
        until { client.state.value is NtripState.Streaming }
        assertEquals(true, (client.state.value as NtripState.Streaming).waitingForGga)
        client.stop(); caster.close(); scope.cancel()
    }

    @Test
    fun `source table fetch`() {
        val caster = FakeCaster { s, _ ->
            readRequest(s)
            s.getOutputStream().write(
                ("SOURCETABLE 200 OK\r\nContent-Type: text/plain\r\n\r\n" +
                    "STR;VRS_RTCM3;Denver VRS;RTCM 3.2;1077(1);2;GPS+GLO;EXNET;USA;39.74;-104.99;1;1;x;none;B;N;9600;\r\n" +
                    "ENDSOURCETABLE\r\n").toByteArray(),
            )
            Thread.sleep(500) // keep the socket open: the client must stop at ENDSOURCETABLE
        }
        val entries = SourceTable.fetch(caster.config(mount = ""))
        assertEquals(listOf("VRS_RTCM3"), entries.map { it.mountpoint })
        assertTrue(caster.requests.first().startsWith("GET / HTTP/1.0"))
        caster.close()
    }

    private fun CoroutineScope.launchWatch(client: NtripClient, into: AtomicReference<NtripState.Waiting?>) =
        launch { client.state.collect { if (it is NtripState.Waiting) into.set(it) } }
}
