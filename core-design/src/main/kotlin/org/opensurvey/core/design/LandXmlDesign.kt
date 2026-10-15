// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.design

import org.opensurvey.core.cogo.Angles
import org.opensurvey.core.cogo.ArcSegment
import org.opensurvey.core.cogo.Coord
import org.opensurvey.core.cogo.LineSegment
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.InputStream
import javax.xml.parsers.DocumentBuilderFactory

/** What a LandXML file held, plus anything that couldn't be used. */
public data class DesignImport(
    public val alignments: List<Alignment>,
    public val surfaces: List<Surface>,
    public val warnings: List<String>,
)

/**
 * Reads alignments (lines, arcs, clothoid spirals; profiles with parabolic curves) and TIN
 * surfaces from LandXML 1.0–1.2. Coordinates are "northing easting [elevation]" in the
 * file's units, which must match the job's.
 */
public object LandXmlDesign {
    public fun read(input: InputStream): DesignImport {
        val f = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            isExpandEntityReferences = false
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
        }
        val root = f.newDocumentBuilder().parse(input).documentElement
        val warnings = ArrayList<String>()
        // Geometry may reference CgPoints by name (pntRef) instead of giving coordinates.
        val cg = root.all("CgPoint").mapNotNull { c ->
            val v = c.textContent.trim().split(Regex("\\s+")).mapNotNull { it.toDoubleOrNull() }
            if (v.size >= 2 && c.getAttribute("name").isNotBlank()) c.getAttribute("name") to Coord(v[0], v[1], v.getOrNull(2)) else null
        }.toMap()
        val alignments = root.all("Alignment").mapNotNull { a ->
            runCatching { alignment(a, warnings, cg) }.getOrElse { warnings += "Alignment ${a.getAttribute("name")}: ${it.message}"; null }
        }
        val surfaces = root.all("Surface").mapNotNull { s ->
            runCatching { surface(s, warnings) }.getOrElse { warnings += "Surface ${s.getAttribute("name")}: ${it.message}"; null }
        }
        if (alignments.isEmpty() && surfaces.isEmpty()) warnings += "No alignments or surfaces found"
        return DesignImport(alignments, surfaces, warnings)
    }

    private fun alignment(a: Element, warnings: MutableList<String>, cg: Map<String, Coord>): Alignment {
        fun Element.pointChild(name: String): Coord = point(this, name, cg)
        val name = a.getAttribute("name").ifBlank { "Alignment" }
        val geom = a.children("CoordGeom").firstOrNull() ?: error("no CoordGeom")
        val elements = ArrayList<HElement>()
        for (e in geom.children()) {
            when (e.local()) {
                "Line" -> {
                    val s = e.pointChild("Start"); val t = e.pointChild("End")
                    if (s.horizontalDistanceTo(t) > 1e-9) elements += HElement.Line(LineSegment(s, t))
                }
                "Curve" -> {
                    val s = e.pointChild("Start"); val c = e.pointChild("Center"); val t = e.pointChild("End")
                    elements += HElement.Arc(ArcSegment(s, t, c, clockwise = e.getAttribute("rot").equals("cw", true)))
                }
                "Spiral" -> {
                    val s = e.pointChild("Start"); val pi = e.pointChild("PI"); val t = e.pointChild("End")
                    val type = e.getAttribute("spiType")
                    if (type.isNotBlank() && !type.equals("clothoid", true)) warnings += "$name: $type spiral treated as a clothoid"
                    val sp = HElement.Spiral(
                        start = s,
                        startAzimuth = Angles.azimuth(s, pi),
                        length = e.getAttribute("length").toDouble(),
                        startRadius = radius(e.getAttribute("radiusStart")),
                        endRadius = radius(e.getAttribute("radiusEnd")),
                        clockwise = e.getAttribute("rot").equals("cw", true),
                    )
                    val miss = sp.end.horizontalDistanceTo(t)
                    if (miss > 0.005) warnings += "$name: spiral at ${fmt(s)} ends %.3f from the file's end point".format(java.util.Locale.US, miss)
                    elements += sp
                }
                "IrregularLine", "Chain" -> warnings += "$name: ${e.local()} elements aren't supported and were skipped"
            }
        }
        require(elements.isNotEmpty()) { "no usable elements" }
        // Gaps between elements usually mean a unit or ordering problem: say so.
        elements.zipWithNext().forEach { (x, y) ->
            val gap = x.end.horizontalDistanceTo(y.start)
            if (gap > 0.01) warnings += "$name: %.3f gap between elements near ${fmt(y.start)}".format(java.util.Locale.US, gap)
        }
        val h = HorizontalAlignment(elements, a.getAttribute("staStart").toDoubleOrNull() ?: 0.0)
        val profile = a.children("Profile").firstOrNull()?.children("ProfAlign")?.firstOrNull()?.let { prof ->
            val pvis = prof.children().mapNotNull { e ->
                val v = e.textContent.trim().split(Regex("\\s+")).mapNotNull { it.toDoubleOrNull() }
                if (v.size < 2) return@mapNotNull null
                when (e.local()) {
                    "PVI", "PVIPoint" -> Pvi(v[0], v[1])
                    "ParaCurve" -> Pvi(v[0], v[1], e.getAttribute("length").toDoubleOrNull() ?: 0.0)
                    "CircCurve" -> {
                        warnings += "$name: circular vertical curve at ${v[0]} treated as parabolic"
                        Pvi(v[0], v[1], e.getAttribute("length").toDoubleOrNull() ?: 0.0)
                    }
                    else -> null
                }
            }
            if (pvis.size >= 2) VerticalProfile(pvis) else null
        }
        return Alignment(name, h, profile)
    }

    private fun surface(s: Element, warnings: MutableList<String>): Surface {
        val name = s.getAttribute("name").ifBlank { "Surface" }
        val def = s.children("Definition").firstOrNull() ?: error("no Definition")
        val ids = HashMap<String, Int>()
        val pts = ArrayList<Coord>()
        def.children("Pnts").firstOrNull()?.children("P")?.forEach { p ->
            val v = p.textContent.trim().split(Regex("\\s+")).mapNotNull { it.toDoubleOrNull() }
            if (v.size >= 3) {
                ids[p.getAttribute("id")] = pts.size
                pts += Coord(v[0], v[1], v[2])
            }
        }
        val faces = def.children("Faces").firstOrNull()?.children("F").orEmpty().mapNotNull { fe ->
            if (fe.getAttribute("i") == "1") return@mapNotNull null // invisible face
            val t = fe.textContent.trim().split(Regex("\\s+")).map { ids[it] ?: return@mapNotNull null }
            if (t.size == 3) t.toIntArray() else null
        }
        require(pts.size >= 3) { "fewer than three points" }
        if (faces.isEmpty()) {
            warnings += "$name: no faces in the file; triangulated from its points"
            return Surface.fromPoints(name, pts)
        }
        return Surface(name, pts, faces)
    }

    private fun radius(s: String): Double? = if (s.isBlank() || s.equals("INF", true) || s.equals("infinity", true)) null
    else s.toDoubleOrNull()?.takeIf { it > 0 && it < 1e12 }

    private fun fmt(c: Coord) = "N %.3f E %.3f".format(java.util.Locale.US, c.n, c.e)

    private fun Node.local(): String = (localName ?: nodeName).substringAfter(':')

    private fun Element.children(name: String? = null): List<Element> {
        val out = ArrayList<Element>()
        var c = firstChild
        while (c != null) {
            if (c is Element && (name == null || c.local() == name)) out += c
            c = c.nextSibling
        }
        return out
    }

    private fun Element.all(name: String): List<Element> {
        val nl = getElementsByTagNameNS("*", name)
        return (0 until nl.length).map { nl.item(it) as Element }
    }

    private fun point(parent: Element, name: String, cg: Map<String, Coord>): Coord {
        val e = parent.children(name).firstOrNull() ?: error("${parent.local()} has no $name")
        e.getAttribute("pntRef").takeIf { it.isNotBlank() }?.let { ref -> return cg[ref] ?: error("unknown point $ref") }
        val v = e.textContent.trim().split(Regex("\\s+")).map { it.toDouble() }
        require(v.size >= 2) { "${parent.local()} $name needs northing and easting" }
        return Coord(v[0], v[1], v.getOrNull(2))
    }
}
