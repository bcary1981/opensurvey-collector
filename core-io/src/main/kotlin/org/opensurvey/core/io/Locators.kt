// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.io

import java.util.Locale

/** One reading from a cable and pipe locator. Depth in the unit the locator sends. */
public data class LocatorReading(
    public val depth: Double?,
    public val current: Double?,
    public val frequency: Double?,
    public val signal: Double?,
    /** "m", "ft", "in", "cm" if the line said so. */
    public val depthUnit: String?,
    public val raw: String,
) {
    /** As point attributes: Depth, Depth_unit, Current_mA, Frequency_Hz, Signal. */
    public fun attributes(): Map<String, String> = buildMap {
        depth?.let { put("Depth", fmt(it)) }
        depthUnit?.let { put("Depth_unit", it) }
        current?.let { put("Current_mA", fmt(it)) }
        frequency?.let { put("Frequency_Hz", fmt(it)) }
        signal?.let { put("Signal", fmt(it)) }
    }

    private fun fmt(v: Double) = if (v == Math.rint(v) && kotlin.math.abs(v) < 1e9) v.toLong().toString() else "%.3f".format(Locale.US, v)
}

/**
 * How a locator's Bluetooth output is read. Locators differ and most don't publish their
 * format, so it is configurable: labelled values ("DEPTH=1.23m CUR=45mA") are found by name,
 * or values are taken from fixed columns of a comma-separated line (NMEA-style "$..*hh"
 * sentences are unwrapped first). Model presets get added from real sample output.
 */
public sealed interface LocatorFormat {
    public fun parse(line: String): LocatorReading?

    /** Values found by their labels, in any order. */
    public data object Labelled : LocatorFormat {
        private val number = """[-+]?\d+(?:[.,]\d+)?"""
        private val pair = Regex("""([A-Za-z_]+)\s*[=:]?\s*($number)\s*([A-Za-z%]*)""")
        private val depthKeys = setOf("depth", "dep", "dp", "d", "cover", "dpth")
        private val currentKeys = setOf("current", "cur", "i", "ma", "curr")
        private val freqKeys = setOf("frequency", "freq", "f", "hz", "khz")
        private val signalKeys = setOf("signal", "sig", "gain", "strength", "ss")

        override fun parse(line: String): LocatorReading? {
            val text = unwrap(line)
            var depth: Double? = null; var unit: String? = null
            var current: Double? = null; var freq: Double? = null; var signal: Double? = null
            for (m in pair.findAll(text)) {
                val key = m.groupValues[1].lowercase()
                val v = m.groupValues[2].replace(',', '.').toDoubleOrNull() ?: continue
                val suffix = m.groupValues[3].lowercase()
                when (key) {
                    in depthKeys -> if (depth == null) { depth = v; unit = depthUnit(suffix) }
                    in currentKeys -> if (current == null) current = if (suffix == "a") v * 1000 else v
                    in freqKeys -> if (freq == null) freq = if (key == "khz" || suffix == "khz") v * 1000 else v
                    in signalKeys -> if (signal == null) signal = v
                }
            }
            if (depth == null && current == null && freq == null && signal == null) return null
            return LocatorReading(depth, current, freq, signal, unit, line.trim())
        }
    }

    /** Values in fixed, 0-based columns (null = not sent). */
    public data class Columns(
        public val depth: Int?,
        public val current: Int? = null,
        public val frequency: Int? = null,
        public val signal: Int? = null,
        public val separator: Char = ',',
        public val depthUnit: String? = null,
    ) : LocatorFormat {
        override fun parse(line: String): LocatorReading? {
            val f = unwrap(line).split(separator).map { it.trim() }
            fun num(i: Int?) = i?.let { f.getOrNull(it) }?.let { s -> Regex("""[-+]?\d+(?:\.\d+)?""").find(s)?.value?.toDoubleOrNull() }
            val d = num(depth)
            val c = num(current)
            val fr = num(frequency)
            val s = num(signal)
            if (d == null && c == null && fr == null && s == null) return null
            val unitFromText = depth?.let { f.getOrNull(it) }?.let { depthUnit(it.filter(Char::isLetter).lowercase()) }
            return LocatorReading(d, c, fr, s, depthUnit ?: unitFromText, line.trim())
        }
    }

    public companion object {
        /** "$TAG,a,b*7F" to "TAG,a,b"; other lines unchanged. */
        internal fun unwrap(line: String): String {
            val t = line.trim()
            if (!t.startsWith("$") && !t.startsWith("!")) return t
            return t.drop(1).substringBefore('*')
        }

        internal fun depthUnit(s: String): String? = when (s) {
            "m" -> "m"; "cm" -> "cm"; "mm" -> "mm"; "ft", "'" -> "ft"; "in", "\"" -> "in"
            else -> null
        }
    }
}
