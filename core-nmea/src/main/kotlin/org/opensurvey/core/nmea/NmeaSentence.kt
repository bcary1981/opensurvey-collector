// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.nmea

/**
 * One framed NMEA 0183 sentence, split into fields but not yet interpreted.
 *
 * Example: `$GNGGA,172814.00,3731.12345,N,...*5B`
 * - [talker] = "GN", [type] = "GGA"
 * - [fields] = everything between the address and the `*`, split on commas
 *   (empty fields are kept as "" so positions never shift).
 *
 * Proprietary sentences (`$PUBX,...`, `$PTNL,...`) have [talker] = "P" and the
 * remainder of the address in [type].
 */
public class NmeaSentence(
    public val raw: String,
    public val talker: String,
    public val type: String,
    public val fields: List<String>,
    public val checksumStatus: ChecksumStatus,
) {
    /** Field at [index], or "" if the sentence is shorter (common with older receivers). */
    public fun field(index: Int): String = fields.getOrElse(index) { "" }

    override fun toString(): String = raw

    public companion object {
        /**
         * Parses a complete sentence (with or without trailing CR/LF).
         * Returns null when the text isn't structurally an NMEA sentence.
         * A bad checksum still parses, with [ChecksumStatus.INVALID], so callers can count it.
         */
        public fun parse(text: String): NmeaSentence? {
            val line = text.trimEnd('\r', '\n')
            if (line.length < 7) return null
            val start = line[0]
            if (start != '$' && start != '!') return null

            val star = line.lastIndexOf('*')
            val body: String
            val status: ChecksumStatus
            if (star >= 0) {
                body = line.substring(1, star)
                val given = line.substring(star + 1)
                status = if (given.length == 2 && NmeaChecksum.matches(body, given)) {
                    ChecksumStatus.VALID
                } else {
                    ChecksumStatus.INVALID
                }
            } else {
                body = line.substring(1)
                status = ChecksumStatus.MISSING
            }

            val firstComma = body.indexOf(',')
            val address = if (firstComma < 0) body else body.substring(0, firstComma)
            if (address.length < 3 || !address.all { it.isLetterOrDigit() }) return null

            val talker: String
            val type: String
            if (address[0] == 'P') {
                talker = "P"
                type = address.substring(1)
            } else {
                if (address.length < 5) return null
                talker = address.substring(0, 2)
                type = address.substring(2)
            }

            val fields = if (firstComma < 0) emptyList() else body.substring(firstComma + 1).split(',')
            return NmeaSentence(line, talker, type, fields, status)
        }
    }
}

public enum class ChecksumStatus { VALID, INVALID, MISSING }

/** NMEA checksum: XOR of every character between `$` and `*`, as two hex digits. */
public object NmeaChecksum {
    public fun compute(body: String): Int {
        var sum = 0
        for (c in body) sum = sum xor c.code
        return sum and 0xFF
    }

    public fun hex(body: String): String = "%02X".format(compute(body))

    public fun matches(body: String, givenHex: String): Boolean {
        val given = givenHex.toIntOrNull(16) ?: return false
        return given == compute(body)
    }
}
