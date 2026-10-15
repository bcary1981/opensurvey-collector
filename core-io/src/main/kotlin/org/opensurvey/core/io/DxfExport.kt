// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.io

import java.util.Locale

/**
 * AutoCAD R12 ASCII DXF, the version every CAD and GIS program reads.
 *
 * - Each feature code gets its own layer (the library's layer name and colour when there is one).
 * - Points are POINT entities on their code's layer, with name and elevation text on
 *   PNT-NAME and PNT-ELEV so they can be switched off.
 * - Linework is a 3D polyline, or a 2D polyline with true arcs (bulges) when it has curves;
 *   R12 3D polylines can't hold arcs. 2D polylines sit at the first vertex's elevation.
 * - Grid units: x = easting, y = northing, z = elevation, in the job unit.
 */
public object DxfExport {
    public const val NAME_LAYER: String = "PNT-NAME"
    public const val ELEV_LAYER: String = "PNT-ELEV"
    public const val NO_CODE_LAYER: String = "PNT-NOCODE"

    public fun write(data: ExportData, textHeight: Double = defaultTextHeight(data)): String {
        val layers = LinkedHashMap<String, Int>() // name to ACI colour
        layers[NAME_LAYER] = 7
        layers[ELEV_LAYER] = 8
        val entities = Dxf()
        val pts = data.gridPoints

        for (p in pts) {
            val layer = layerFor(data, p.code.trim().split(Regex("\\s+")).firstOrNull().orEmpty(), layers)
            val x = p.easting!!; val y = p.northing!!; val z = p.elevation ?: 0.0
            entities.entity("POINT", layer).xyz(x, y, z)
            entities.entity("TEXT", NAME_LAYER).xyz(x + textHeight * 0.5, y + textHeight * 0.3, z).num(40, textHeight).str(1, p.name)
            if (p.elevation != null) {
                entities.entity("TEXT", ELEV_LAYER).xyz(x + textHeight * 0.5, y - textHeight * 1.3, z)
                    .num(40, textHeight * 0.8).str(1, "%.2f".format(Locale.US, p.elevation))
            }
        }

        for (line in data.linework) {
            val layer = layerFor(data, line.code, layers)
            val path = LineGeometry.path(line)
            val closed = LineGeometry.isClosed(line)
            val hasArcs = path.any { it.bulge != 0.0 }
            val all3d = path.all { it.z != null }
            if (hasArcs || !all3d) {
                val elev = path.first().z ?: 0.0
                entities.entity("POLYLINE", layer).int(66, 1).xyz(0.0, 0.0, elev).int(70, if (closed) 1 else 0)
                for (v in path) {
                    entities.entity("VERTEX", layer).xyz(v.e, v.n, elev)
                    if (v.bulge != 0.0) entities.num(42, v.bulge)
                    entities.int(70, 0)
                }
            } else {
                entities.entity("POLYLINE", layer).int(66, 1).xyz(0.0, 0.0, 0.0).int(70, 8 or if (closed) 1 else 0)
                for (v in path) entities.entity("VERTEX", layer).xyz(v.e, v.n, v.z!!).int(70, 32)
            }
            entities.entity("SEQEND", layer)
        }

        val out = Dxf()
        out.str(0, "SECTION").str(2, "HEADER")
            .str(9, "\$ACADVER").str(1, "AC1009")
        if (pts.isNotEmpty()) {
            out.str(9, "\$EXTMIN").xyz(pts.minOf { it.easting!! }, pts.minOf { it.northing!! }, 0.0)
            out.str(9, "\$EXTMAX").xyz(pts.maxOf { it.easting!! }, pts.maxOf { it.northing!! }, 0.0)
        }
        out.str(0, "ENDSEC")
        out.str(0, "SECTION").str(2, "TABLES")
        out.str(0, "TABLE").str(2, "LTYPE").int(70, 1)
        out.str(0, "LTYPE").str(2, "CONTINUOUS").int(70, 0).str(3, "Solid line").int(72, 65).int(73, 0).num(40, 0.0)
        out.str(0, "ENDTAB")
        out.str(0, "TABLE").str(2, "LAYER").int(70, layers.size + 1)
        out.str(0, "LAYER").str(2, "0").int(70, 0).int(62, 7).str(6, "CONTINUOUS")
        for ((name, color) in layers) out.str(0, "LAYER").str(2, name).int(70, 0).int(62, color).str(6, "CONTINUOUS")
        out.str(0, "ENDTAB").str(0, "ENDSEC")
        out.str(0, "SECTION").str(2, "ENTITIES")
        out.sb.append(entities.sb)
        out.str(0, "ENDSEC").str(0, "EOF")
        return out.sb.toString()
    }

    private fun defaultTextHeight(data: ExportData): Double = when (data.unit?.name) {
        "METER", null -> 0.15
        else -> 0.5
    }

    private fun layerFor(data: ExportData, code: String, layers: MutableMap<String, Int>): String {
        if (code.isBlank()) return NO_CODE_LAYER.also { layers.putIfAbsent(it, 7) }
        val base = code.trimEnd { it.isDigit() }.ifEmpty { code }
        val fc = data.library?.find(code) ?: data.library?.find(base)
        val name = layerName(fc?.layer ?: code)
        layers.putIfAbsent(name, aci(fc?.color ?: 0))
        return name
    }

    /** R12 layer names: up to 31 of A–Z, 0–9, $, -, _. */
    public fun layerName(s: String): String =
        s.uppercase().map { if (it.isLetterOrDigit() && it.code < 128 || it in "$-_") it else '_' }.joinToString("").take(31).ifEmpty { "0" }

    /** Nearest standard AutoCAD colour index for an RGB colour; black maps to 7 (white/black). */
    public fun aci(rgb: Int): Int {
        val palette = listOf(
            1 to 0xFF0000, 2 to 0xFFFF00, 3 to 0x00FF00, 4 to 0x00FFFF, 5 to 0x0000FF,
            6 to 0xFF00FF, 7 to 0xFFFFFF, 8 to 0x808080, 9 to 0xC0C0C0, 30 to 0xFF7F00,
        )
        if (rgb and 0xFFFFFF == 0) return 7
        fun d(a: Int, b: Int): Int {
            val dr = (a shr 16 and 255) - (b shr 16 and 255)
            val dg = (a shr 8 and 255) - (b shr 8 and 255)
            val db = (a and 255) - (b and 255)
            return dr * dr + dg * dg + db * db
        }
        return palette.minBy { d(it.second, rgb) }.first
    }

    private class Dxf {
        val sb = StringBuilder()
        fun str(code: Int, v: String) = apply { sb.append(code.toString().padStart(3)).append("\r\n").append(v.replace('\n', ' ').replace('\r', ' ')).append("\r\n") }
        fun int(code: Int, v: Int) = str(code, v.toString().padStart(6))
        fun num(code: Int, v: Double) = str(code, "%.6f".format(Locale.US, v))
        fun xyz(x: Double, y: Double, z: Double) = num(10, x).num(20, y).num(30, z)
        fun entity(type: String, layer: String) = str(0, type).str(8, layer)
    }
}
