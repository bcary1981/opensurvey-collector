// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.platform.ntrip

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.util.Base64

class NtripProtocolTest {

    private val cfg = NtripConfig(host = "rtn.example.org", port = 2101, mountpoint = "VRS_RTCM3", username = "brandon", password = "p@ss:w0rd")

    @Test
    fun `v2 request has version header, host with port and basic auth`() {
        val req = String(NtripProtocol.buildRequest(cfg), Charsets.ISO_8859_1)
        assertTrue(req.startsWith("GET /VRS_RTCM3 HTTP/1.1\r\n"))
        assertTrue(req.contains("Host: rtn.example.org:2101\r\n"))
        assertTrue(req.contains("Ntrip-Version: Ntrip/2.0\r\n"))
        val token = Base64.getEncoder().encodeToString("brandon:p@ss:w0rd".toByteArray())
        assertTrue(req.contains("Authorization: Basic $token\r\n"))
        assertTrue(req.endsWith("\r\n\r\n"))
    }

    @Test
    fun `v1 request is HTTP 1_0 without version header`() {
        val req = String(NtripProtocol.buildRequest(cfg.copy(version = NtripVersion.V1)), Charsets.ISO_8859_1)
        assertTrue(req.startsWith("GET /VRS_RTCM3 HTTP/1.0\r\n"))
        assertFalse(req.contains("Ntrip-Version"))
    }

    @Test
    fun `no auth header without a username`() {
        val req = String(NtripProtocol.buildRequest(cfg.copy(username = "", password = "")))
        assertFalse(req.contains("Authorization"))
    }

    @Test
    fun `password never appears in toString`() {
        assertFalse(cfg.toString().contains("p@ss"))
    }

    @Test
    fun `ICY response leaves the stream at the first RTCM byte, with or without a blank line`() {
        val frame = rtcmFiller(1077)
        for (prefix in listOf("ICY 200 OK\r\n", "ICY 200 OK\r\n\r\n")) {
            val r = NtripProtocol.readResponse(ByteArrayInputStream(prefix.toByteArray() + frame))
            r as NtripResponse.Stream
            assertEquals(NtripVersion.V1, r.version)
            assertTrue(frame.contentEquals(r.stream.readBytes()))
        }
    }

    @Test
    fun `a lone CR after ICY is passed through, not swallowed`() {
        val r = NtripProtocol.readResponse(ByteArrayInputStream("ICY 200 OK\r\n\rX".toByteArray())) as NtripResponse.Stream
        val s = r.stream
        assertEquals('\r'.code, s.read())
        assertEquals('X'.code, s.read())
        assertEquals(-1, s.read())
    }

    @Test
    fun `v2 chunked stream is de-chunked to the original bytes`() {
        val payload = rtcmFiller(1074) + rtcmFiller(1084) + rtcmFiller(1094)
        val head = "HTTP/1.1 200 OK\r\nNtrip-Version: Ntrip/2.0\r\nContent-Type: gnss/data\r\nTransfer-Encoding: chunked\r\n\r\n"
        val body = java.io.ByteArrayOutputStream()
        var i = 0
        for (size in listOf(17, 1, 60, 500)) {
            val n = minOf(size, payload.size - i)
            if (n <= 0) break
            body.write("${Integer.toHexString(n)}\r\n".toByteArray())
            body.write(payload, i, n)
            body.write("\r\n".toByteArray())
            i += n
        }
        body.write("0\r\n\r\n".toByteArray())
        val r = NtripProtocol.readResponse(ByteArrayInputStream(head.toByteArray() + body.toByteArray()))
        r as NtripResponse.Stream
        assertTrue(payload.contentEquals(r.stream.readBytes()))
    }

    @Test
    fun `status codes classify correctly`() {
        fun read(s: String) = NtripProtocol.readResponse(ByteArrayInputStream(s.toByteArray()))
        assertTrue(read("HTTP/1.1 401 Unauthorized\r\nWWW-Authenticate: Basic\r\n\r\n") is NtripResponse.Unauthorized)
        assertTrue(read("ERROR - Bad Password\r\n\r\n") is NtripResponse.Error)
        assertTrue(read("HTTP/1.0 401 Unauthorized\r\n\r\n") is NtripResponse.Unauthorized)
        assertTrue(read("SOURCETABLE 200 OK\r\nContent-Type: text/plain\r\n\r\nENDSOURCETABLE\r\n") is NtripResponse.SourceTable)
        assertTrue(read("HTTP/1.1 200 OK\r\nContent-Type: gnss/sourcetable\r\n\r\nENDSOURCETABLE\r\n") is NtripResponse.SourceTable)
        assertTrue(read("HTTP/1.1 503 Service Unavailable\r\n\r\n") is NtripResponse.Error)
    }

    @Test
    fun `GGA uplink rewrites GN talker with a valid checksum`() {
        val out = GgaUplink.asGpTalker(validGga())
        assertTrue(out.startsWith("\$GPGGA,172814.00,"))
        val s = org.opensurvey.core.nmea.NmeaSentence.parse(out)!!
        assertEquals(org.opensurvey.core.nmea.ChecksumStatus.VALID, s.checksumStatus)
    }
}
