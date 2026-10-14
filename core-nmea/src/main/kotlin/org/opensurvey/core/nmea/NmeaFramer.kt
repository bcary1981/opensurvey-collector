// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.nmea

/**
 * Turns an arbitrary byte stream into complete NMEA sentence strings.
 *
 * Bluetooth delivers bytes in whatever chunks it likes: one read can end
 * mid-sentence, hold several sentences, or contain binary data (RTCM echoes,
 * u-blox UBX, Trimble GSOF) interleaved with NMEA. The framer:
 * - starts a sentence at `$` or `!` (a new start discards any partial one),
 * - ends it at CR or LF,
 * - drops a partial sentence if a non-printable byte or an over-long line shows up,
 *   which is how interleaved binary is rejected without losing sync.
 *
 * Not thread-safe; feed it from the single transport read loop.
 */
public class NmeaFramer(
    private val maxLength: Int = DEFAULT_MAX_LENGTH,
) {
    private val buffer = StringBuilder(maxLength)
    private var inSentence = false

    /** Sentences discarded because they were cut by binary data or ran too long. */
    public var droppedFragments: Long = 0
        private set

    public fun feed(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset): List<String> {
        var out: MutableList<String>? = null
        for (i in offset until offset + length) {
            val b = bytes[i].toInt() and 0xFF
            when {
                b == '$'.code || b == '!'.code -> {
                    if (inSentence && buffer.length > 1) droppedFragments++
                    buffer.setLength(0)
                    buffer.append(b.toChar())
                    inSentence = true
                }
                b == '\r'.code || b == '\n'.code -> {
                    if (inSentence && buffer.length >= MIN_LENGTH) {
                        if (out == null) out = ArrayList(4)
                        out.add(buffer.toString())
                    } else if (inSentence && buffer.length > 1) {
                        droppedFragments++
                    }
                    buffer.setLength(0)
                    inSentence = false
                }
                !inSentence -> Unit // between sentences: ignore binary and noise
                b < 0x20 || b > 0x7E -> {
                    droppedFragments++
                    buffer.setLength(0)
                    inSentence = false
                }
                else -> {
                    buffer.append(b.toChar())
                    if (buffer.length > maxLength) {
                        droppedFragments++
                        buffer.setLength(0)
                        inSentence = false
                    }
                }
            }
        }
        return out ?: emptyList()
    }

    public fun reset() {
        buffer.setLength(0)
        inSentence = false
    }

    public companion object {
        /** NMEA 0183 caps sentences at 82 chars, but several receivers exceed it. */
        public const val DEFAULT_MAX_LENGTH: Int = 160
        private const val MIN_LENGTH = 7
    }
}
