// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.nmea

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NmeaFramerTest {

    private val gga = nmea("GNGGA,172814.00,3731.12345,N,10501.54321,W,4,18,0.6,1609.344,M,-17.234,M,1.0,0001")
    private val gst = nmea("GNGST,172814.00,0.006,0.010,0.008,45.0,0.009,0.007,0.015")

    @Test
    fun `sentence split across chunks is reassembled`() {
        val bytes = gga.crlf()
        val framer = NmeaFramer()
        val first = framer.feed(bytes, 0, 20)
        val second = framer.feed(bytes, 20, bytes.size - 20)
        assertTrue(first.isEmpty())
        assertEquals(listOf(gga), second)
    }

    @Test
    fun `byte-at-a-time delivery works`() {
        val framer = NmeaFramer()
        val out = mutableListOf<String>()
        for (b in (gga.crlf() + gst.crlf())) out += framer.feed(byteArrayOf(b))
        assertEquals(listOf(gga, gst), out)
    }

    @Test
    fun `binary data between sentences is skipped`() {
        // RTCM 3 frames start with 0xD3; UBX with 0xB5 0x62.
        val binary = byteArrayOf(0xD3.toByte(), 0x00, 0x13, 0x3E, 0xD0.toByte(), 0x00, 0xB5.toByte(), 0x62, 0x01, 0x07)
        val stream = gga.crlf() + binary + gst.crlf()
        val out = NmeaFramer().feed(stream)
        assertEquals(listOf(gga, gst), out)
    }

    @Test
    fun `binary bytes inside a sentence drop only that sentence`() {
        val broken = "\$GNGGA,1728".toByteArray() + byteArrayOf(0xD3.toByte(), 0x00) + "14.00,3731".toByteArray()
        val framer = NmeaFramer()
        val out = framer.feed(broken + "\r\n".toByteArray() + gst.crlf())
        assertEquals(listOf(gst), out)
        assertTrue(framer.droppedFragments >= 1)
    }

    @Test
    fun `new start character abandons a partial sentence`() {
        val framer = NmeaFramer()
        val out = framer.feed("\$GNGGA,1728".toByteArray() + gst.crlf())
        assertEquals(listOf(gst), out)
        assertEquals(1, framer.droppedFragments)
    }

    @Test
    fun `over-long lines are dropped`() {
        val framer = NmeaFramer(maxLength = 40)
        val out = framer.feed(gga.crlf() + gst.crlf())
        assertTrue(out.isEmpty())
        assertEquals(2, framer.droppedFragments)
    }

    @Test
    fun `LF-only and CR-only line endings both work`() {
        val out = NmeaFramer().feed((gga + "\n" + gst + "\r").toByteArray())
        assertEquals(listOf(gga, gst), out)
    }
}
