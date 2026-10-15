// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.codes

import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.InputStream
import javax.xml.parsers.DocumentBuilderFactory

/** A library read from a file, plus anything that couldn't be carried over. */
public data class LibraryImport(public val library: FeatureLibrary, public val warnings: List<String>)

/**
 * Feature library files.
 *
 * - Our own format is plain JSON ([toJson] / [fromJson]), easy to read, diff and edit by hand.
 * - [fromCsv] takes a simple code list (code, description, type, layer).
 * - [fromFxl] reads FXL feature libraries from other field software: point, line and polygon
 *   codes with their attributes and groups, and the control codes that match ours. What it can't carry
 *   over is listed in the warnings, never silently dropped.
 */
public object LibraryFiles {
    public const val FORMAT: String = "opensurvey-feature-library"

    // --- Our JSON format -------------------------------------------------------------------

    public fun toJson(lib: FeatureLibrary): String = Json.write(
        linkedMapOf(
            "format" to FORMAT,
            "version" to 1,
            "name" to lib.name,
            "control" to linkedMapOf(
                "start" to lib.control.start, "end" to lib.control.end, "close" to lib.control.close,
                "arcStart" to lib.control.arcStart, "arcEnd" to lib.control.arcEnd,
                "pointOnLine" to lib.control.pointOnLine, "midCurve" to lib.control.midCurve, "pi" to lib.control.pi,
            ),
            "codes" to lib.codes.map { c ->
                linkedMapOf<String, Any?>(
                    "code" to c.code,
                    "description" to c.description,
                    "group" to c.group,
                    "type" to c.type.name,
                    "layer" to c.layer,
                    "color" to "#%06X".format(c.color and 0xFFFFFF),
                    "attributes" to c.attributes.map(::attributeToMap),
                )
            },
        ),
    ) + "\n"

    private fun attributeToMap(a: AttributeDef): Map<String, Any?> {
        val m = linkedMapOf<String, Any?>("name" to a.name)
        when (a) {
            is AttributeDef.Text -> { m["kind"] = "text"; m["maxLength"] = a.maxLength }
            is AttributeDef.Number -> {
                m["kind"] = "number"; m["min"] = a.min; m["max"] = a.max; m["decimals"] = a.decimals; m["integer"] = a.integer
            }
            is AttributeDef.Choice -> { m["kind"] = "choice"; m["options"] = a.options; m["allowOther"] = a.allowOther }
            is AttributeDef.Date -> m["kind"] = "date"
            is AttributeDef.Photo -> m["kind"] = "photo"
        }
        m["required"] = a.required
        if (a.default != null) m["default"] = a.default
        return m
    }

    public fun fromJson(text: String): FeatureLibrary {
        val root = Json.parse(text) as? Map<*, *> ?: throw IllegalArgumentException("Not a feature library: expected a JSON object")
        require(root["format"] == FORMAT) { "Not a feature library file (format is ${root["format"]})" }
        val version = (root["version"] as? Double)?.toInt() ?: 0
        require(version == 1) { "Library format version $version is newer than this app understands" }
        val ctl = root["control"] as? Map<*, *> ?: emptyMap<String, Any?>()
        val d = ControlCodes()
        val control = ControlCodes(
            start = ctl.str("start") ?: d.start, end = ctl.str("end") ?: d.end, close = ctl.str("close") ?: d.close,
            arcStart = ctl.str("arcStart") ?: d.arcStart, arcEnd = ctl.str("arcEnd") ?: d.arcEnd,
            pointOnLine = ctl.str("pointOnLine") ?: d.pointOnLine, midCurve = ctl.str("midCurve") ?: d.midCurve, pi = ctl.str("pi") ?: d.pi,
        )
        val codes = (root["codes"] as? List<*>).orEmpty().mapIndexed { i, raw ->
            val c = raw as? Map<*, *> ?: throw IllegalArgumentException("Code ${i + 1} is not an object")
            val code = c.str("code")?.trim()?.takeIf { it.isNotEmpty() } ?: throw IllegalArgumentException("Code ${i + 1} has no code")
            FeatureCode(
                code = code,
                description = c.str("description").orEmpty(),
                type = c.str("type")?.let { t -> FeatureType.entries.firstOrNull { it.name.equals(t, true) } } ?: FeatureType.POINT,
                attributes = (c["attributes"] as? List<*>).orEmpty().map { attributeFromMap(code, it as? Map<*, *> ?: emptyMap<String, Any?>()) },
                layer = c.str("layer")?.ifBlank { null } ?: code,
                color = parseColor(c.str("color")) ?: 0,
                group = c.str("group").orEmpty(),
            )
        }
        return FeatureLibrary(root.str("name") ?: "Library", codes, control)
    }

    private fun attributeFromMap(code: String, m: Map<*, *>): AttributeDef {
        val name = m.str("name")?.takeIf { it.isNotBlank() } ?: throw IllegalArgumentException("An attribute of $code has no name")
        val required = m["required"] == true
        val default = m.str("default")
        return when (m.str("kind")?.lowercase()) {
            "number" -> AttributeDef.Number(
                name, required, default, m.dbl("min"), m.dbl("max"), m.dbl("decimals")?.toInt(), m["integer"] == true,
            )
            "choice" -> AttributeDef.Choice(
                name, (m["options"] as? List<*>).orEmpty().map { it.toString() }, required, default, m["allowOther"] == true,
            )
            "date" -> AttributeDef.Date(name, required, default)
            "photo" -> AttributeDef.Photo(name, required)
            else -> AttributeDef.Text(name, required, default, m.dbl("maxLength")?.toInt() ?: 100)
        }
    }

    // --- CSV code list ---------------------------------------------------------------------

    /** Columns: code, description, type (point/line/polygon), layer. A header row is skipped. */
    public fun fromCsv(text: String, name: String): LibraryImport {
        val warnings = ArrayList<String>()
        val seen = LinkedHashMap<String, FeatureCode>()
        val reserved = ControlCodes().all
        text.lineSequence().forEachIndexed { idx, raw ->
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) return@forEachIndexed
            val f = splitCsv(line)
            val code = f.getOrNull(0)?.trim().orEmpty()
            if (idx == 0 && code.equals("code", true)) return@forEachIndexed
            if (code.isEmpty() || code.any { it.isWhitespace() }) { warnings += "Line ${idx + 1}: \"$code\" isn't a usable code"; return@forEachIndexed }
            if (code.uppercase() in reserved) { warnings += "Line ${idx + 1}: $code is a control word, skipped"; return@forEachIndexed }
            if (code.uppercase() in seen) { warnings += "Line ${idx + 1}: $code repeats, first one kept"; return@forEachIndexed }
            val type = when (f.getOrNull(2)?.trim()?.lowercase()) {
                "line", "l" -> FeatureType.LINE
                "polygon", "area", "a" -> FeatureType.POLYGON
                else -> FeatureType.POINT
            }
            seen[code.uppercase()] = FeatureCode(code, f.getOrNull(1)?.trim().orEmpty(), type, layer = f.getOrNull(3)?.trim()?.ifEmpty { null } ?: code)
        }
        return LibraryImport(FeatureLibrary(name, seen.values.toList()), warnings)
    }

    private fun splitCsv(line: String): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        var quoted = false
        var i = 0
        while (i < line.length) {
            val c = line[i]
            when {
                quoted && c == '"' && i + 1 < line.length && line[i + 1] == '"' -> { sb.append('"'); i++ }
                c == '"' -> quoted = !quoted
                c == ',' && !quoted -> { out += sb.toString(); sb.clear() }
                else -> sb.append(c)
            }
            i++
        }
        out += sb.toString()
        return out
    }

    // --- FXL -------------------------------------------------------------------------------

    /**
     * Reads an FXL (XML) feature library: `PointFeatureDefinition`, `LineFeatureDefinition`,
     * `PolygonFeatureDefinition` and `BlockFeatureDefinition` (read as a point) with the
     * attributes in their own `<Attributes>` list, code groups, and the control codes that map
     * onto ours. Names are matched without regard to case or namespace.
     */
    public fun fromFxl(input: InputStream, fallbackName: String): LibraryImport {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            isExpandEntityReferences = false
            // No DTDs or external entities: a library file must never make the app fetch anything.
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        }
        val doc = factory.newDocumentBuilder().parse(input)
        val warnings = ArrayList<String>()
        val all = doc.documentElement.descendants()

        // Control codes first: they decide which words can't be feature codes.
        val d = ControlCodes()
        val mapped = HashMap<String, String>()
        val unsupported = ArrayList<String>()
        for (e in all.filter { it.name() == "controlcodedefinition" }) {
            val code = e.attr("code")?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            val type = e.attr("type")?.trim().orEmpty()
            val slot = when (type.lowercase()) {
                "start", "startjoin", "startline" -> "start"
                "end", "endjoin", "endline" -> "end"
                "close", "closejoin" -> "close"
                "startarc", "starttangentialarc", "startcurve" -> "arcStart"
                "endarc", "endtangentialarc", "endcurve" -> "arcEnd"
                else -> null
            }
            if (slot == null || slot in mapped) unsupported += "$code ($type)" else mapped[slot] = code
        }
        if (unsupported.isNotEmpty()) {
            warnings += "Control codes with no match here were left out: ${unsupported.joinToString(", ")}. " +
                "Point on line, midpoint of curve and point of intersection use ${d.pointOnLine}, ${d.midCurve} and ${d.pi}."
        }
        val control = ControlCodes(
            start = mapped["start"] ?: d.start, end = mapped["end"] ?: d.end, close = mapped["close"] ?: d.close,
            arcStart = mapped["arcStart"] ?: d.arcStart, arcEnd = mapped["arcEnd"] ?: d.arcEnd,
        )
        if (control.all.size < 8) warnings += "Some control codes share a word; check the library's control codes"

        // Groups list member codes; a feature's own Category is the fallback.
        val groupOf = HashMap<String, String>()
        for (g in all.filter { it.name() == "featurecodegroupdefinition" }) {
            val gName = g.attr("name")?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            g.descendants().filter { it.name() == "code" }.forEach { c -> c.textContent?.trim()?.uppercase()?.takeIf { it.isNotEmpty() }?.let { groupOf.putIfAbsent(it, gName) } }
        }

        val codes = LinkedHashMap<String, FeatureCode>()
        var blocks = 0
        for (e in all) {
            val n = e.name()
            val type = when (n) {
                "pointfeaturedefinition" -> FeatureType.POINT
                "blockfeaturedefinition" -> { blocks++; FeatureType.POINT }
                "linefeaturedefinition" -> FeatureType.LINE
                "polygonfeaturedefinition" -> FeatureType.POLYGON
                else -> continue
            }
            val code = (e.attr("code") ?: e.childText("code"))?.trim()
            if (code.isNullOrEmpty()) continue
            if (code.uppercase() in control.all) { warnings += "$code is also a control code; the feature was left out"; continue }
            if (code.any { it.isWhitespace() }) { warnings += "\"$code\" contains a space and can't be typed as one code; left out"; continue }
            if (code.uppercase() in codes) { warnings += "$code is defined twice; the first was kept"; continue }
            val attrs = ArrayList<AttributeDef>()
            // Only the feature's own attribute list: symbol definitions reuse attribute elements for other things.
            for (a in e.children("attributes").flatMap { it.children() }) {
                val aName = a.attr("name")?.trim()
                if (aName.isNullOrEmpty()) continue
                val parsed = parseFxlAttribute(a)
                if (parsed == null) warnings += "$code: attribute $aName (${a.localName ?: a.nodeName}) isn't supported; left out"
                else if (attrs.any { it.name.equals(parsed.name, true) }) warnings += "$code: attribute ${parsed.name} repeats; first kept"
                else attrs += parsed
            }
            codes[code.uppercase()] = FeatureCode(
                code = code,
                description = (e.attr("name") ?: e.attr("description") ?: e.childText("description")).orEmpty().trim(),
                type = type,
                attributes = attrs,
                layer = (e.attr("layer") ?: e.childText("layer"))?.trim()?.ifEmpty { null } ?: code,
                color = parseColor(e.attr("color") ?: e.attr("colour") ?: e.attr("bordercolor")) ?: 0,
                group = groupOf[code.uppercase()] ?: e.attr("category")?.trim().orEmpty(),
            )
        }
        if (blocks > 0) warnings += "$blocks block feature(s) were read as point codes"
        if (codes.isEmpty()) warnings += "No feature codes were found in this file"
        val name = doc.documentElement.attr("name")?.takeIf { it.isNotBlank() } ?: fallbackName
        return LibraryImport(FeatureLibrary(name, codes.values.toList(), control), warnings)
    }

    private fun parseFxlAttribute(a: Element): AttributeDef? {
        val kind = a.name().removeSuffix("attribute")
        val name = a.attr("name")!!.trim()
        val entry = a.attr("entrymethod")?.lowercase() ?: a.attr("entry")?.lowercase()
        val required = a.attr("required")?.equals("true", true) == true || entry == "required" || entry == "mandatory"
        val default = (a.attr("defaultvalue") ?: a.attr("default"))?.takeIf { it.isNotEmpty() }
        // Files write "no limit" as ±Double.MAX_VALUE.
        fun num(vararg keys: String) = keys.firstNotNullOfOrNull { a.attr(it)?.trim()?.toDoubleOrNull() }?.takeIf { kotlin.math.abs(it) < 1e300 }
        return when (kind) {
            "text", "string", "" -> AttributeDef.Text(name, required, default, num("maximumlength", "maxlength", "length")?.toInt()?.coerceIn(1, 10_000) ?: 100)
            "integer", "int" -> AttributeDef.Number(name, required, default, num("minimumvalue", "minimum", "min"), num("maximumvalue", "maximum", "max"), 0, integer = true)
            "double", "float", "real", "number", "numeric" -> AttributeDef.Number(
                name, required, default, num("minimumvalue", "minimum", "min"), num("maximumvalue", "maximum", "max"),
                num("numberofdecimals", "decimalplaces", "decimals")?.toInt(),
            )
            "list", "enum", "enumeration", "menu", "choice" -> {
                val holder = a.children("listitems").firstOrNull() ?: a
                val items = holder.children().filter { it.name() in setOf("item", "listitem", "value", "option") }
                    .mapNotNull { (it.attr("value") ?: it.textContent)?.trim()?.ifEmpty { null } }
                    .distinct()
                if (items.isEmpty()) return null
                val byIndex = a.attr("defaultitemindex")?.trim()?.toIntOrNull()?.let { items.getOrNull(it) }
                AttributeDef.Choice(name, items, required, byIndex ?: default, a.attr("allowother")?.equals("true", true) == true)
            }
            "date" -> AttributeDef.Date(name, required, null)
            "photo", "file", "image" -> AttributeDef.Photo(name, required)
            else -> null
        }
    }

    // --- helpers ---------------------------------------------------------------------------

    private fun Map<*, *>.str(k: String): String? = this[k]?.let { if (it is Double && it == Math.rint(it)) it.toLong().toString() else it.toString() }
    private fun Map<*, *>.dbl(k: String): Double? = (this[k] as? Double) ?: (this[k] as? String)?.toDoubleOrNull()

    /** "#RRGGBB", "RRGGBB", "0xRRGGBB", "AARRGGBB" or a decimal integer. */
    public fun parseColor(s: String?): Int? {
        val t = s?.trim()?.removePrefix("#")?.removePrefix("0x")?.removePrefix("0X") ?: return null
        if (t.length == 6) t.toIntOrNull(16)?.let { return it }
        if (t.length == 8) t.toLongOrNull(16)?.let { return (it and 0xFFFFFF).toInt() }
        return s.trim().toIntOrNull()?.and(0xFFFFFF)
    }

    private fun Node.name(): String = (localName ?: nodeName).substringAfter(':').lowercase()

    private fun Element.attr(name: String): String? {
        val attrs = attributes
        for (i in 0 until attrs.length) {
            val n = attrs.item(i)
            if ((n.localName ?: n.nodeName).substringAfter(':').equals(name, ignoreCase = true)) return n.nodeValue
        }
        return null
    }

    private fun Element.childText(name: String): String? {
        var c = firstChild
        while (c != null) {
            if (c is Element && c.name() == name) return c.textContent
            c = c.nextSibling
        }
        return null
    }

    private fun Element.children(name: String? = null): List<Element> {
        val out = ArrayList<Element>()
        var c = firstChild
        while (c != null) {
            if (c is Element && (name == null || c.name() == name)) out += c
            c = c.nextSibling
        }
        return out
    }

    private fun Element.descendants(): List<Element> {
        val out = ArrayList<Element>()
        fun walk(n: Node) {
            var c = n.firstChild
            while (c != null) {
                if (c is Element) { out += c; walk(c) }
                c = c.nextSibling
            }
        }
        out += this
        walk(this)
        return out
    }
}
