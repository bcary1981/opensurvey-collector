// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.survey

/** Auto-increment for point names, the way crews expect: 100→101, CP7→CP8, TOPO-009→TOPO-010. */
public object PointNames {
    private val trailingDigits = Regex("^(.*?)(\\d+)$")

    public fun next(name: String): String {
        val m = trailingDigits.matchEntire(name.trim()) ?: return name.trim() + "1"
        val (prefix, digits) = m.destructured
        val incremented = (digits.toBigInteger() + java.math.BigInteger.ONE).toString()
        return prefix + incremented.padStart(digits.length, '0')
    }

    /** Next name not already used, skipping over existing ones (at most [maxTries] steps). */
    public fun nextFree(after: String, taken: Set<String>, maxTries: Int = 10_000): String {
        var candidate = next(after)
        repeat(maxTries) {
            if (candidate !in taken) return candidate
            candidate = next(candidate)
        }
        return candidate
    }
}
