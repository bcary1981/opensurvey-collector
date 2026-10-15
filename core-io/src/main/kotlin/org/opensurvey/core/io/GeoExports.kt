// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.io

import org.opensurvey.core.codes.Json
import org.opensurvey.core.cogo.Coord
import org.opensurvey.core.survey.JobPoint
import java.util.Locale

/**
 * Geographic exports. Positions are latitude/longitude in the receiver's datum (NAD83 or ITRF
 * depending on the correction source), which is within a metre or two of WGS 84: fine for
 * Google Earth and web maps, never for survey work.
 */
public object KmlExport {
    public fun write(data: ExportData): String {
        val sb = StringBuilder()
        sb.append("""<?xml version="1.0" encoding="UTF-8"?>""").append('\n')
        sb.append("""<kml xmlns="http://www.opengis.net/kml/2.2"><Document>""").append('\n')
        sb.append("<name>").append(xml(data.jobName)).append("</name>\n")
        sb.append("""<Style id="pt"><IconStyle><scale>0.6</scale></IconStyle><LabelStyle><scale>0.7</scale></LabelStyle></Style>""").append('\n')
        sb.append("""<Style id="ln"><LineStyle><color>ff00a5ff</color><width>2</width></LineStyle><PolyStyle><fill>0</fill></PolyStyle></Style>""").append('\n')
        sb.append("<Folder><name>Points</name>\n")
        for (p in data.points) {
            val lat = p.latitude ?: continue
            val lon = p.longitude ?: continue
            sb.append("<Placemark><name>").append(xml(p.name)).append("</name><styleUrl>#pt</styleUrl>")
            sb.append("<description>").append(xml(details(p))).append("</description>")
            sb.append("<Point><coordinates>").append(lonLat(lon, lat)).append("</coordinates></Point></Placemark>\n")
        }
        sb.append("</Folder>\n<Folder><name>Linework</name>\n")
        for (line in data.linework) {
            val coords = geographic(data, line) ?: continue
            sb.append("<Placemark><name>").append(xml(line.code + if (line.string.isNotEmpty()) " " + line.string else "")).append("</name><styleUrl>#ln</styleUrl>")
            val text = coords.joinToString(" ") { lonLat(it.second, it.first) }
            if (LineGeometry.isClosed(line)) {
                sb.append("<Polygon><tessellate>1</tessellate><outerBoundaryIs><LinearRing><coordinates>").append(text)
                    .append("</coordinates></LinearRing></outerBoundaryIs></Polygon>")
            } else {
                sb.append("<LineString><tessellate>1</tessellate><coordinates>").append(text).append("</coordinates></LineString>")
            }
            sb.append("</Placemark>\n")
        }
        sb.append("</Folder>\n</Document></kml>\n")
        return sb.toString()
    }

    private fun lonLat(lon: Double, lat: Double) = "%.9f,%.9f,0".format(Locale.US, lon, lat)

    private fun details(p: JobPoint): String = buildList {
        description(p).takeIf { it.isNotEmpty() }?.let { add(it) }
        if (p.northing != null) add("N %.3f E %.3f".format(Locale.US, p.northing, p.easting))
        p.elevation?.let { add("Elev %.3f".format(Locale.US, it)) }
        add(p.source.name.lowercase())
    }.joinToString("\n")
}

public object GeoJsonExport {
    public fun write(data: ExportData): String {
        val features = ArrayList<Any?>()
        for (p in data.points) {
            val lat = p.latitude ?: continue
            val lon = p.longitude ?: continue
            val props = linkedMapOf<String, Any?>(
                "name" to p.name, "code" to p.code, "source" to p.source.name.lowercase(),
                "northing" to p.northing, "easting" to p.easting, "elevation" to p.elevation,
                "ellipsoidHeight" to p.ellipsoidHeight, "hPrecision" to p.horizontalSigma, "vPrecision" to p.verticalSigma,
            )
            p.attributes.toSortedMap().forEach { (k, v) -> props["attr_$k"] = v }
            features += linkedMapOf(
                "type" to "Feature",
                "geometry" to linkedMapOf("type" to "Point", "coordinates" to listOf(round(lon), round(lat))),
                "properties" to props,
            )
        }
        for (line in data.linework) {
            val coords = geographic(data, line) ?: continue
            val ring = coords.map { listOf(round(it.second), round(it.first)) }
            val closed = LineGeometry.isClosed(line)
            features += linkedMapOf(
                "type" to "Feature",
                "geometry" to if (closed) linkedMapOf("type" to "Polygon", "coordinates" to listOf(ring))
                else linkedMapOf("type" to "LineString", "coordinates" to ring),
                "properties" to linkedMapOf("code" to line.code, "string" to line.string, "type" to line.type.name.lowercase(), "points" to line.vertices.map { it.point.name }),
            )
        }
        return Json.write(linkedMapOf("type" to "FeatureCollection", "name" to data.jobName, "features" to features)) + "\n"
    }

    private fun round(v: Double) = Math.round(v * 1e9) / 1e9
}

/** A line in latitude/longitude, arcs densified. Null without a way to go from grid to the globe. */
internal fun geographic(data: ExportData, line: org.opensurvey.core.codes.Linework): List<Pair<Double, Double>>? {
    val toLatLon = data.toLatLon ?: return null
    val pts: List<Coord> = LineGeometry.densify(LineGeometry.path(line), LineGeometry.isClosed(line))
    val out = pts.map { toLatLon(it.n, it.e) ?: return null }
    return out
}
