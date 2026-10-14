// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.platform.ntrip

import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Earth-centred, earth-fixed coordinates in metres. */
data class Ecef(val x: Double, val y: Double, val z: Double) {
    fun distanceTo(o: Ecef): Double {
        val dx = x - o.x
        val dy = y - o.y
        val dz = z - o.z
        return sqrt(dx * dx + dy * dy + dz * dz)
    }

    companion object {
        // GRS80. The WGS84 difference is 0.1 mm in b and irrelevant for a baseline length.
        private const val A = 6378137.0
        private const val F = 1 / 298.257222101
        private const val E2 = F * (2 - F)

        fun fromGeodetic(latDeg: Double, lonDeg: Double, ellipsoidHeight: Double): Ecef {
            val lat = Math.toRadians(latDeg)
            val lon = Math.toRadians(lonDeg)
            val n = A / sqrt(1 - E2 * sin(lat) * sin(lat))
            return Ecef(
                (n + ellipsoidHeight) * cos(lat) * cos(lon),
                (n + ellipsoidHeight) * cos(lat) * sin(lon),
                (n * (1 - E2) + ellipsoidHeight) * sin(lat),
            )
        }
    }
}

/** Reference station details from RTCM 1005/1006. */
data class RtcmBaseStation(
    val stationId: Int,
    val antennaReferencePoint: Ecef,
    /** Only in 1006; metres above the marker. */
    val antennaHeight: Double?,
)

data class RtcmStats(
    val frames: Long = 0,
    val badCrc: Long = 0,
    val messageCounts: Map<Int, Long> = emptyMap(),
    val base: RtcmBaseStation? = null,
)

/**
 * Watches the correction stream without changing it: frames RTCM 3 messages, checks
 * CRC-24Q, counts message types and decodes the base station position.
 *
 * The bytes forwarded to the receiver are always the raw stream; this is diagnostics only,
 * so a parsing bug here can never corrupt corrections.
 */
class Rtcm3Monitor {
    private val buf = ByteArray(MAX_FRAME * 2)
    private var size = 0

    private var frames = 0L
    private var badCrc = 0L
    private val counts = HashMap<Int, Long>()
    private var base: RtcmBaseStation? = null

    val stats: RtcmStats
        get() = RtcmStats(frames, badCrc, HashMap(counts), base)

    fun feed(data: ByteArray, offset: Int = 0, length: Int = data.size - offset) {
        var i = offset
        val end = offset + length
        while (i < end) {
            val n = minOf(buf.size - size, end - i)
            System.arraycopy(data, i, buf, size, n)
            size += n
            i += n
            drain()
        }
    }

    private fun drain() {
        var pos = 0
        while (true) {
            while (pos < size && buf[pos] != PREAMBLE) pos++
            if (size - pos < 3) break
            val reserved = (buf[pos + 1].toInt() and 0xFC)
            val len = ((buf[pos + 1].toInt() and 0x03) shl 8) or (buf[pos + 2].toInt() and 0xFF)
            if (reserved != 0) {
                pos++ // not a real frame start
                continue
            }
            val frameLen = 3 + len + 3
            if (size - pos < frameLen) break
            val crc = crc24q(buf, pos, 3 + len)
            val given = ((buf[pos + 3 + len].toInt() and 0xFF) shl 16) or
                ((buf[pos + 4 + len].toInt() and 0xFF) shl 8) or
                (buf[pos + 5 + len].toInt() and 0xFF)
            if (crc != given) {
                badCrc++
                pos++ // resync on the next preamble
                continue
            }
            frames++
            if (len >= 2) onMessage(pos + 3, len)
            pos += frameLen
        }
        if (pos > 0) {
            System.arraycopy(buf, pos, buf, 0, size - pos)
            size -= pos
        }
    }

    private fun onMessage(start: Int, len: Int) {
        val bits = BitReader(buf, start, len)
        val type = bits.unsigned(12).toInt()
        counts[type] = (counts[type] ?: 0) + 1
        if ((type == 1005 && len >= 19) || (type == 1006 && len >= 21)) {
            val id = bits.unsigned(12).toInt()
            bits.skip(6 + 4) // ITRF year, GPS/GLO/GAL/ref-station indicators
            val x = bits.signed(38) * 0.0001
            bits.skip(2) // oscillator indicator, reserved
            val y = bits.signed(38) * 0.0001
            bits.skip(2) // quarter-cycle indicator
            val z = bits.signed(38) * 0.0001
            val height = if (type == 1006) bits.unsigned(16) * 0.0001 else null
            base = RtcmBaseStation(id, Ecef(x, y, z), height)
        }
    }

    companion object {
        private const val PREAMBLE = 0xD3.toByte()
        const val MAX_FRAME = 3 + 1023 + 3

        /** CRC-24Q (Qualcomm), polynomial 0x1864CFB, as used by RTCM 3. */
        fun crc24q(data: ByteArray, offset: Int, length: Int): Int {
            var crc = 0
            for (i in offset until offset + length) {
                crc = crc xor ((data[i].toInt() and 0xFF) shl 16)
                repeat(8) {
                    crc = crc shl 1
                    if (crc and 0x1000000 != 0) crc = crc xor 0x1864CFB
                }
            }
            return crc and 0xFFFFFF
        }

        /** Plain-language label for the status screen. */
        fun describe(type: Int): String = when (type) {
            1005, 1006 -> "Base position"
            1007, 1008, 1033 -> "Antenna / receiver info"
            1004 -> "GPS L1/L2 (legacy)"
            1012 -> "GLONASS L1/L2 (legacy)"
            1019 -> "GPS ephemeris"
            1020 -> "GLONASS ephemeris"
            1230 -> "GLONASS biases"
            in 1071..1077 -> "GPS MSM${type - 1070}"
            in 1081..1087 -> "GLONASS MSM${type - 1080}"
            in 1091..1097 -> "Galileo MSM${type - 1090}"
            in 1111..1117 -> "QZSS MSM${type - 1110}"
            in 1121..1127 -> "BeiDou MSM${type - 1120}"
            else -> "Type $type"
        }
    }
}

/** MSB-first bit reader over an RTCM payload. */
internal class BitReader(private val data: ByteArray, private val start: Int, private val length: Int) {
    private var bit = 0

    fun skip(n: Int) {
        bit += n
    }

    fun unsigned(n: Int): Long {
        require(n in 1..63)
        require(bit + n <= length * 8) { "Read past end of message" }
        var v = 0L
        repeat(n) {
            val byte = data[start + (bit ushr 3)].toInt()
            val b = (byte ushr (7 - (bit and 7))) and 1
            v = (v shl 1) or b.toLong()
            bit++
        }
        return v
    }

    fun signed(n: Int): Long {
        val v = unsigned(n)
        return if (v and (1L shl (n - 1)) != 0L) v - (1L shl n) else v
    }
}
