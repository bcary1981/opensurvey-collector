// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.codes

import java.time.LocalDate
import java.time.format.DateTimeParseException

public enum class FeatureType { POINT, LINE, POLYGON }

/** One attribute a feature code asks for. [validate] returns a crew-readable problem, or null. */
public sealed interface AttributeDef {
    public val name: String
    public val required: Boolean
    public val default: String?

    public fun validate(value: String?): String? {
        val v = value?.trim().orEmpty()
        if (v.isEmpty()) return if (required) "$name is required" else null
        return check(v)
    }

    public fun check(value: String): String?

    public data class Text(
        override val name: String,
        override val required: Boolean = false,
        override val default: String? = null,
        public val maxLength: Int = 100,
    ) : AttributeDef {
        override fun check(value: String): String? = if (value.length > maxLength) "$name: at most $maxLength characters" else null
    }

    public data class Number(
        override val name: String,
        override val required: Boolean = false,
        override val default: String? = null,
        public val min: Double? = null,
        public val max: Double? = null,
        public val decimals: Int? = null,
        public val integer: Boolean = false,
    ) : AttributeDef {
        override fun check(value: String): String? {
            val d = value.toDoubleOrNull() ?: return "$name must be a number"
            if (integer && d != Math.rint(d)) return "$name must be a whole number"
            if (min != null && d < min) return "$name must be at least ${fmt(min)}"
            if (max != null && d > max) return "$name must be at most ${fmt(max)}"
            if (decimals != null && value.substringAfter('.', "").length > decimals) return "$name: at most $decimals decimals"
            return null
        }
        private fun fmt(v: Double) = if (v == Math.rint(v)) v.toLong().toString() else v.toString()
    }

    /** A pick list. [allowOther] lets the crew type a value that isn't listed. */
    public data class Choice(
        override val name: String,
        public val options: List<String>,
        override val required: Boolean = false,
        override val default: String? = null,
        public val allowOther: Boolean = false,
    ) : AttributeDef {
        override fun check(value: String): String? =
            if (allowOther || options.any { it.equals(value, ignoreCase = true) }) null
            else "$name must be one of: ${options.joinToString(", ")}"
    }

    /** ISO date (yyyy-MM-dd). */
    public data class Date(
        override val name: String,
        override val required: Boolean = false,
        override val default: String? = null,
    ) : AttributeDef {
        override fun check(value: String): String? = try {
            LocalDate.parse(value); null
        } catch (_: DateTimeParseException) {
            "$name must be a date like 2026-10-14"
        }
    }

    /** A photo; the value is the media file name. */
    public data class Photo(
        override val name: String,
        override val required: Boolean = false,
    ) : AttributeDef {
        override val default: String? get() = null
        override fun check(value: String): String? = null
    }
}

public data class FeatureCode(
    public val code: String,
    public val description: String = "",
    public val type: FeatureType = FeatureType.POINT,
    public val attributes: List<AttributeDef> = emptyList(),
    /** CAD layer for exports; defaults to the code. */
    public val layer: String = code,
    /** Display colour as 0xRRGGBB. */
    public val color: Int = 0x000000,
    /** Group for code lists and button grids, e.g. "Transportation". */
    public val group: String = "",
)

/**
 * Words that change how linework is built when they follow a line code in the code field,
 * e.g. "EOP1 POC", "TOS2 PI", "FENCE CLO". They work with every line and polygon code, and
 * every word is configurable per library. See docs/linework-codes.md.
 */
public data class ControlCodes(
    /** Start a new string of this code (ends any open one with the same code and number). */
    public val start: String = "ST",
    /** Add this point, then stop the string. */
    public val end: String = "END",
    /** Add this point, join back to the string's first point, and stop it. */
    public val close: String = "CLO",
    /** Point of curvature: this point begins a curve. */
    public val arcStart: String = "POC",
    /** Point of tangency: this point ends the curve; the line carries on straight. */
    public val arcEnd: String = "PT",
    /** Point on line: a shot on a straight run, drawn through and checked for straightness. */
    public val pointOnLine: String = "POL",
    /** Midpoint of curve: the shot that defines the curve between POC and PT. */
    public val midCurve: String = "MP",
    /**
     * Point of intersection of the tangents. Inside a curve (between POC and PT) it is not drawn:
     * it makes the curve tangent to both tangents. Outside a curve it is an angle point.
     */
    public val pi: String = "PI",
) {
    public val all: Set<String>
        get() = setOf(start, end, close, arcStart, arcEnd, pointOnLine, midCurve, pi).map { it.uppercase() }.toSet()

    /** Control words in the order a crew reads them, with what they do. */
    public fun described(): List<Pair<String, String>> = listOf(
        start to "Start a new line", end to "Stop the line", close to "Close back to the start",
        arcStart to "Point of curvature (curve begins)", midCurve to "Midpoint of curve", pi to "Point of intersection",
        arcEnd to "Point of tangency (curve ends)", pointOnLine to "Point on line (straight, checked)",
    )
}

public data class FeatureLibrary(
    public val name: String,
    public val codes: List<FeatureCode>,
    public val control: ControlCodes = ControlCodes(),
) {
    private val byCode: Map<String, FeatureCode> = codes.associateBy { it.code.uppercase() }

    init {
        require(byCode.size == codes.size) { "Duplicate codes in library $name" }
        val clash = byCode.keys.intersect(control.all)
        require(clash.isEmpty()) { "Codes clash with control codes: $clash" }
    }

    public fun find(code: String): FeatureCode? = byCode[code.uppercase()]

    /** Codes starting with [prefix] (auto-complete), then codes whose description contains it. */
    public fun search(prefix: String, limit: Int = 20): List<FeatureCode> {
        val p = prefix.trim()
        if (p.isEmpty()) return codes.take(limit)
        val starts = codes.filter { it.code.startsWith(p, ignoreCase = true) }
        val described = codes.filter { it !in starts && it.description.contains(p, ignoreCase = true) }
        return (starts + described).take(limit)
    }

    /**
     * Checks [values] against the attributes of every code in [codeField]. Returns problems by
     * attribute name (empty = OK to store). Unknown codes are allowed: crews can store free codes.
     */
    public fun validate(codeField: String, values: Map<String, String>): Map<String, String> {
        val problems = LinkedHashMap<String, String>()
        for (token in CodeParser.parse(codeField, this).features) {
            val fc = token.feature ?: continue
            for (a in fc.attributes) a.validate(values[a.name] ?: a.default)?.let { problems.putIfAbsent(a.name, it) }
        }
        return problems
    }

    /** Defaults for a new point with [codeField], merged with the last values used for those codes. */
    public fun defaults(codeField: String, lastUsed: Map<String, String> = emptyMap()): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (token in CodeParser.parse(codeField, this).features) {
            for (a in token.feature?.attributes.orEmpty()) {
                val v = lastUsed[a.name] ?: a.default
                if (v != null && a !is AttributeDef.Photo) out.putIfAbsent(a.name, v)
            }
        }
        return out
    }
}
