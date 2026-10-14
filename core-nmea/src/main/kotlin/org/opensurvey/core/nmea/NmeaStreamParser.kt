// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.nmea

/**
 * Bytes in, decoded messages out: [NmeaFramer] + [NmeaSentence.parse] + [NmeaDecoder].
 *
 * @param requireChecksum when true (the default, and the right choice for survey work),
 *   sentences without a `*hh` checksum are rejected. Some cheap receivers omit it;
 *   allow it per equipment profile, never globally.
 */
public class NmeaStreamParser(
    private val requireChecksum: Boolean = true,
    maxSentenceLength: Int = NmeaFramer.DEFAULT_MAX_LENGTH,
) {
    private val framer = NmeaFramer(maxSentenceLength)

    private var accepted = 0L
    private var badChecksum = 0L
    private var missingChecksum = 0L
    private var malformed = 0L

    public fun feed(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset): List<NmeaMessage> {
        val lines = framer.feed(bytes, offset, length)
        if (lines.isEmpty()) return emptyList()
        val out = ArrayList<NmeaMessage>(lines.size)
        for (line in lines) {
            val sentence = NmeaSentence.parse(line)
            when {
                sentence == null -> malformed++
                sentence.checksumStatus == ChecksumStatus.INVALID -> badChecksum++
                sentence.checksumStatus == ChecksumStatus.MISSING && requireChecksum -> missingChecksum++
                else -> {
                    if (sentence.checksumStatus == ChecksumStatus.MISSING) missingChecksum++
                    accepted++
                    out.add(NmeaDecoder.decode(sentence))
                }
            }
        }
        return out
    }

    public fun reset() {
        framer.reset()
    }

    /** Link-health counters for the receiver status screen and support logs. */
    public val stats: Stats
        get() = Stats(accepted, badChecksum, missingChecksum, malformed, framer.droppedFragments)

    public data class Stats(
        public val accepted: Long,
        public val badChecksum: Long,
        public val missingChecksum: Long,
        public val malformed: Long,
        public val droppedFragments: Long,
    )
}
