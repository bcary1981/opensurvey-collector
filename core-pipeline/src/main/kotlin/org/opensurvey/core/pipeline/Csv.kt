// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.pipeline

/**
 * CSV as spreadsheets write it: comma or semicolon separated, quotes around fields that need
 * them, doubled quotes inside, CRLF or LF line ends, an optional byte-order mark.
 */
public object Csv {
    /** Rows of fields. Blank lines are skipped. */
    public fun parse(text: String): List<List<String>> {
        val t = text.removePrefix("﻿")
        val firstLine = t.lineSequence().firstOrNull().orEmpty()
        val sep = if (firstLine.count { it == ';' } > firstLine.count { it == ',' }) ';' else ','
        val rows = ArrayList<List<String>>()
        var row = ArrayList<String>()
        val field = StringBuilder()
        var quoted = false
        var i = 0
        fun endField() { row.add(field.toString()); field.clear() }
        fun endRow() {
            endField()
            if (row.size > 1 || row[0].isNotBlank()) rows.add(row)
            row = ArrayList()
        }
        while (i < t.length) {
            val c = t[i]
            when {
                quoted && c == '"' && i + 1 < t.length && t[i + 1] == '"' -> { field.append('"'); i++ }
                c == '"' && (quoted || field.isEmpty()) -> quoted = !quoted
                !quoted && c == sep -> endField()
                !quoted && (c == '\n' || c == '\r') -> {
                    if (c == '\r' && i + 1 < t.length && t[i + 1] == '\n') i++
                    endRow()
                }
                else -> field.append(c)
            }
            i++
        }
        if (field.isNotEmpty() || row.isNotEmpty()) endRow()
        return rows
    }

    /** Writes rows with CRLF line ends, quoting only where needed. */
    public fun write(rows: List<List<String>>): String = buildString {
        for (r in rows) {
            r.forEachIndexed { i, f ->
                if (i > 0) append(',')
                if (f.any { it == ',' || it == '"' || it == '\n' || it == '\r' || it == ';' } || f != f.trim()) {
                    append('"').append(f.replace("\"", "\"\"")).append('"')
                } else append(f)
            }
            append("\r\n")
        }
    }
}

/** Normalises a field or attribute name for matching: "Joint# Ahead", "JOINT_AHEAD" and "joint ahead" match. */
internal fun norm(name: String): String = name.lowercase().filter { it.isLetterOrDigit() }

/** A number in a field such as "39.6", "39.6 ft", "12,5"; null when there is none. */
public fun parseLength(value: String?): Double? {
    val t = value?.trim()?.replace(',', '.') ?: return null
    return Regex("^[-+]?\\d*\\.?\\d+").find(t)?.value?.toDoubleOrNull()
}

internal fun fmt(v: Double, decimals: Int = 2): String = "%.${decimals}f".format(java.util.Locale.US, v)

/** Joint and weld IDs compare without regard to case or surrounding spaces. */
internal fun jkey(id: String): String = id.trim().uppercase()
