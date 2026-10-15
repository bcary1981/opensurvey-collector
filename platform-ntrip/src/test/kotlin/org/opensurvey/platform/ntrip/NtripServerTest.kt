// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.platform.ntrip

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream

class NtripServerTest {
    private suspend fun until(timeoutMs: Long = 5_000, cond: () -> Boolean) = withTimeout(timeoutMs) {
        while (!cond()) delay(10)
    }

    private val frames = listOf(rtcm1005(7, -1288398.1234, -4718466.5678, 3954870.0001), rtcmFiller(1077), rtcmFiller(1087))

    @Test fun `framer pulls RTCM frames out of mixed NMEA and binary`() {
        val nmea = "\$GNGGA,1,2,3*00\r\n".toByteArray()
        val junk = byteArrayOf(0xD3.toByte(), 0x00, 0x05, 1, 2) // a fake start without a valid CRC
        val stream = nmea + frames[0] + junk + nmea + frames[1] + frames[2]
        val f = Rtcm3Framer()
        // Fed in awkward pieces, as Bluetooth delivers it.
        val got = stream.toList().chunked(7).flatMap { f.feed(it.toByteArray()) }
        assertEquals(frames.map { it.toList() }, got.map { it.toList() })
    }

    @Test fun `v1 SOURCE login then frames reach the caster byte for byte`() = runBlocking {
        val received = ByteArrayOutputStream()
        val caster = FakeCaster { s, _ ->
            val req = readRequest(s)
            if (req.startsWith("SOURCE secret /BASE1")) {
                s.getOutputStream().write("ICY 200 OK\r\n".toByteArray())
                val input = s.getInputStream()
                val b = ByteArray(1024)
                while (true) {
                    val n = runCatching { input.read(b) }.getOrDefault(-1)
                    if (n < 0) break
                    synchronized(received) { received.write(b, 0, n) }
                }
            } else s.getOutputStream().write("ERROR - Bad Password\r\n".toByteArray())
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val server = NtripServer(scope, NtripServerConfig("127.0.0.1", caster.port, "BASE1", "secret"))
        server.start()
        until { server.state.value is NtripState.Streaming }
        frames.forEach(server::send)
        val expected = frames.fold(ByteArray(0)) { a, b -> a + b }
        until { synchronized(received) { received.size() } >= expected.size }
        assertTrue(synchronized(received) { received.toByteArray() }.contentEquals(expected))
        assertEquals(3L, server.stats.value.framesSent)
        server.stop(); scope.cancel(); caster.close()
    }

    @Test fun `bad password stops without retrying`() = runBlocking {
        val caster = FakeCaster { s, _ ->
            readRequest(s)
            s.getOutputStream().write("ERROR - Bad Password\r\n".toByteArray())
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val server = NtripServer(scope, NtripServerConfig("127.0.0.1", caster.port, "BASE1", "wrong"))
        server.start()
        until { server.state.value is NtripState.Stopped }
        delay(200)
        assertEquals(1, caster.connections.get())
        server.stop(); scope.cancel(); caster.close()
    }

    @Test fun `v2 POST with basic auth and chunked frames`() = runBlocking {
        val body = ByteArrayOutputStream()
        val caster = FakeCaster { s, _ ->
            val req = readRequest(s)
            assertTrue(req.startsWith("POST /BASE2 HTTP/1.1"))
            assertTrue(req.contains("Authorization: Basic " + java.util.Base64.getEncoder().encodeToString("crew:pw".toByteArray())))
            s.getOutputStream().write("HTTP/1.1 200 OK\r\nNtrip-Version: Ntrip/2.0\r\n\r\n".toByteArray())
            val de = ChunkedInputStream(s.getInputStream())
            val b = ByteArray(512)
            while (true) {
                val n = runCatching { de.read(b, 0, b.size) }.getOrDefault(-1)
                if (n < 0) break
                synchronized(body) { body.write(b, 0, n) }
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val server = NtripServer(scope, NtripServerConfig("127.0.0.1", caster.port, "BASE2", "pw", "crew", NtripVersion.V2))
        server.start()
        until { server.state.value is NtripState.Streaming }
        frames.forEach(server::send)
        val expected = frames.fold(ByteArray(0)) { a, b -> a + b }
        until { synchronized(body) { body.size() } >= expected.size }
        assertTrue(synchronized(body) { body.toByteArray() }.contentEquals(expected))
        server.stop(); scope.cancel(); caster.close()
    }
}
