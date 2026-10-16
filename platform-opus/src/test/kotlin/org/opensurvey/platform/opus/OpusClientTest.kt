// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.platform.opus

import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList

class OpusClientTest {
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    private val requests = CopyOnWriteArrayList<Pair<String, ByteArray>>()
    private var now = 1_000_000L

    private fun start(reply: String, redirectFirst: Boolean = false) {
        server.createContext("/") { ex ->
            requests += ex.requestURI.path to ex.requestBody.readBytes()
            if (redirectFirst && ex.requestURI.path.endsWith("Opusup.prl")) {
                ex.responseHeaders.add("Location", "/new/Opusup2.prl")
                ex.sendResponseHeaders(307, -1)
            } else {
                val b = reply.toByteArray()
                ex.sendResponseHeaders(200, b.size.toLong())
                ex.responseBody.use { it.write(b) }
            }
            ex.close()
        }
        server.start()
    }

    @AfterEach fun stop() = server.stop(0)

    private fun client() = OpusClient("http://127.0.0.1:${server.address.port}", clock = { now })
    private val upload = OpusUpload("76552870.26o", "RINEX DATA".toByteArray(), " crew@example.com ", "trm115000.00   none", 1.72951, OpusService.STATIC)

    /** Splits a multipart body into name → value (files as their bytes in text). */
    private fun parts(body: ByteArray): Map<String, String> {
        val text = String(body, Charsets.ISO_8859_1)
        val boundary = text.substringBefore("\r\n")
        return text.split(boundary).drop(1).dropLast(1).associate { p ->
            val name = Regex("name=\"([^\"]+)\"").find(p)!!.groupValues[1]
            name to p.substringAfter("\r\n\r\n").removeSuffix("\r\n")
        }
    }

    @Test fun `sends the OPUS form fields and the file, and reads an accepted reply`() {
        start("<html><body><h2>Upload Successful!</h2><p>Your solution will be emailed to crew@example.com</p></body></html>")
        val reply = client().submit(upload)
        assertTrue(reply is OpusReply.Accepted, reply.toString())
        assertTrue(reply.message.contains("Upload Successful!"))
        val (path, body) = requests.single()
        assertEquals("/OPUS-cgi/OPUS/Upload/Opusup.prl", path)
        val f = parts(body)
        assertEquals("crew@example.com", f["email_address"])
        assertEquals("TRM115000.00 NONE", f["ant_type"])
        assertEquals("1.7295", f["height"])
        assertEquals("RINEX DATA", f["uploadfile"])
        assertTrue(String(body).contains("filename=\"76552870.26o\""))
        assertTrue(f.getValue("seqnum").matches(Regex("OS\\d{13}")))
    }

    @Test fun `rapid static goes to its own address, rejections and redirects are handled`() {
        start("<p>ERROR: The antenna type you selected is not supported.</p>", redirectFirst = true)
        val c = client()
        val rs = c.submit(upload.copy(service = OpusService.RAPID_STATIC))
        assertTrue(rs is OpusReply.Rejected, rs.toString())
        assertEquals("ERROR: The antenna type you selected is not supported.", rs.message)
        assertEquals("/OPUS-cgi/OPUS/Upload/Opus-rsup.prl", requests.last().first)

        val early = c.submit(upload)
        assertTrue(early is OpusReply.Failed && early.message.startsWith("Wait 31 s"), early.toString())
        now += 31_000
        c.submit(upload)
        assertEquals(listOf("/OPUS-cgi/OPUS/Upload/Opusup.prl", "/new/Opusup2.prl"), requests.drop(1).map { it.first })
        assertEquals("RINEX DATA", parts(requests.last().second)["uploadfile"])
    }

    @Test fun `reply pages are read as plain text`() {
        assertTrue(OpusClient.interpret("<html><script>var x=1;</script><b>Hmm</b></html>") is OpusReply.Unclear)
        assertEquals("Line one\nA & B", OpusClient.plain("<div>Line   one</div><p>A &amp; B</p>"))
        val failed = OpusClient("http://127.0.0.1:1", clock = { 0 }).submit(upload)
        assertTrue(failed is OpusReply.Failed && failed.message.startsWith("Couldn't reach OPUS"), failed.toString())
    }
}
