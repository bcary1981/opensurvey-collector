// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.nmea

/** Builds a valid sentence from its body, so test data never carries hand-typed checksums. */
internal fun nmea(body: String): String = "$" + body + "*" + NmeaChecksum.hex(body)

internal fun String.crlf(): ByteArray = (this + "\r\n").toByteArray(Charsets.US_ASCII)

internal const val EPS = 1e-9
