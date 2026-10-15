// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.io

/** One point read from a CSV file. */
public data class ImportedPoint(
    public val name: String,
    public val northing: Double,
    public val easting: Double,
    public val elevation: Double?,
    public val code: String,
    /** Source line number, for messages. */
    public val line: Int,
)

public data class CsvImportResult(public val points: List<ImportedPoint>, public val problems: List<String>)

/**
 * Point files from the office: comma, tab, semicolon or space separated, in one of the common
 * column orders. A header row is detected and skipped. Nothing is guessed silently: every line
 * that can't be read is reported.
 */
public object CsvImport {
    public enum class Order(public val label: String, internal val columns: String) {
        PNEZD("P,N,E,Z,D", "PNEZD"),
        PENZD("P,E,N,Z,D", "PENZD"),
        PNEZ("P,N,E,Z", "PNEZ"),
        PNE("P,N,E (no elevation)", "PNE"),
        NEZP("N,E,Z,P", "NEZP"),
    }

    public fun parse(text: String, order: Order = Order.PNEZD): CsvImportResult {
        val points = ArrayList<ImportedPoint>()
        val problems = ArrayList<String>()
        val names = HashSet<String>()
        val lines = text.removePrefix("\uFEFF").lines()
        val delimiter = detectDelimiter(lines.firstOrNull { it.isNotBlank() } ?: "")
        lines.forEachIndexed { idx, raw ->
            val lineNo = idx + 1
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("//")) return@forEachIndexed
            val f = split(line, delimiter).map { it.trim() }
            val get = { c: Char -> order.columns.indexOf(c).takeIf { it >= 0 }?.let { f.getOrNull(it) } }
            val n = get('N')?.toDoubleOrNull()
            val e = get('E')?.toDoubleOrNull()
            if (n == null || e == null) {
                // A first line with words in the coordinate columns is a header.
                if (points.isEmpty() && problems.isEmpty() && f.any { it.any(Char::isLetter) }) return@forEachIndexed
                problems += "Line $lineNo: can't read northing/easting"
                return@forEachIndexed
            }
            val name = get('P').orEmpty()
            if (name.isEmpty()) { problems += "Line $lineNo: no point name"; return@forEachIndexed }
            if (name.length > 32) { problems += "Line $lineNo: name $name is longer than 32 characters"; return@forEachIndexed }
            if (!names.add(name)) { problems += "Line $lineNo: $name appears twice; first kept"; return@forEachIndexed }
            val zText = get('Z')
            val z = zText?.takeIf { it.isNotEmpty() }?.toDoubleOrNull()
            if (zText != null && zText.isNotEmpty() && z == null) { problems += "Line $lineNo: can't read elevation \"$zText\""; return@forEachIndexed }
            // The description is everything after its column (descriptions may contain the delimiter).
            val dIdx = order.columns.indexOf('D')
            val desc = if (dIdx < 0) "" else f.drop(dIdx).joinToString(if (delimiter == ' ') " " else "$delimiter").trim()
            points += ImportedPoint(name, n, e, z, desc, lineNo)
        }
        return CsvImportResult(points, problems)
    }

    private fun detectDelimiter(sample: String): Char = when {
        ',' in sample -> ','
        '\t' in sample -> '\t'
        ';' in sample -> ';'
        else -> ' '
    }

    private fun split(line: String, d: Char): List<String> {
        if (d == ' ') return line.split(Regex("\\s+"))
        val out = ArrayList<String>()
        val sb = StringBuilder()
        var quoted = false
        var i = 0
        while (i < line.length) {
            val c = line[i]
            when {
                quoted && c == '"' && i + 1 < line.length && line[i + 1] == '"' -> { sb.append('"'); i++ }
                c == '"' -> quoted = !quoted
                c == d && !quoted -> { out += sb.toString(); sb.clear() }
                else -> sb.append(c)
            }
            i++
        }
        out += sb.toString()
        return out
    }
}
