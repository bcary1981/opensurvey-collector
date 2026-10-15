// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.io

import org.opensurvey.core.survey.LengthUnit
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * LandXML 1.2: points as CgPoints ("northing easting elevation" in the job unit) and linework
 * as PlanFeatures made of Lines and Curves that reference the points by name. Civil 3D,
 * Carlson, TBC and most design software read it.
 */
public object LandXmlExport {
    public fun write(data: ExportData, now: Instant = Instant.now(), application: String = "OpenSurvey Collector"): String {
        val unit = requireNotNull(data.unit) { "LandXML needs the job's coordinate system" }
        val t = now.atOffset(ZoneOffset.UTC)
        val sb = StringBuilder()
        sb.append("""<?xml version="1.0" encoding="UTF-8"?>""").append('\n')
        sb.append("""<LandXML xmlns="http://www.landxml.org/schema/LandXML-1.2" version="1.2" """)
            .append("date=\"").append(t.format(DateTimeFormatter.ISO_LOCAL_DATE)).append("\" ")
            .append("time=\"").append(t.format(DateTimeFormatter.ofPattern("HH:mm:ss"))).append("\">\n")
        sb.append("  <Units>").append(units(unit)).append("</Units>\n")
        if (data.epsg != null) sb.append("  <CoordinateSystem epsgCode=\"").append(data.epsg).append("\"/>\n")
        sb.append("  <Application name=\"").append(xml(application)).append("\"/>\n")
        sb.append("  <Project name=\"").append(xml(data.jobName)).append("\"/>\n")
        sb.append("  <CgPoints>\n")
        for (p in data.gridPoints) {
            sb.append("    <CgPoint name=\"").append(xml(p.name)).append('"')
            if (p.code.isNotBlank()) sb.append(" code=\"").append(xml(p.code.trim())).append('"')
            val d = description(p)
            if (d.isNotBlank()) sb.append(" desc=\"").append(xml(d)).append('"')
            sb.append('>').append(f(p.northing!!)).append(' ').append(f(p.easting!!))
            p.elevation?.let { sb.append(' ').append(f(it)) }
            sb.append("</CgPoint>\n")
        }
        sb.append("  </CgPoints>\n")
        if (data.linework.isNotEmpty()) {
            sb.append("  <PlanFeatures name=\"Linework\">\n")
            for (line in data.linework) {
                val name = line.code + if (line.string.isNotEmpty()) "_" + line.string else ""
                sb.append("    <PlanFeature name=\"").append(xml(name)).append("\" desc=\"").append(xml(line.type.name.lowercase())).append("\">\n")
                sb.append("      <CoordGeom>\n")
                val v = LineGeometry.drawn(line)
                val arcs = LineGeometry.arcs(line).associateBy { it.startIndex }
                var i = 0
                val n = v.size
                val segments = if (LineGeometry.isClosed(line)) n else n - 1
                while (i < segments) {
                    val run = arcs[i]
                    if (run != null) {
                        for (k in run.startIndex until run.endIndex) {
                            sb.append("        <Curve rot=\"").append(if (run.arc.clockwise) "cw" else "ccw").append("\">")
                                .append("<Start pntRef=\"").append(xml(v[k].point.name)).append("\"/>")
                                .append("<Center>").append(f(run.arc.center.n)).append(' ').append(f(run.arc.center.e)).append("</Center>")
                                .append("<End pntRef=\"").append(xml(v[k + 1].point.name)).append("\"/></Curve>\n")
                        }
                        i = run.endIndex
                        continue
                    }
                    val a = v[i].point
                    val b = v[(i + 1) % n].point
                    sb.append("        <Line><Start pntRef=\"").append(xml(a.name)).append("\"/><End pntRef=\"").append(xml(b.name)).append("\"/></Line>\n")
                    i++
                }
                sb.append("      </CoordGeom>\n    </PlanFeature>\n")
            }
            sb.append("  </PlanFeatures>\n")
        }
        sb.append("</LandXML>\n")
        return sb.toString()
    }

    private fun units(u: LengthUnit): String = when (u) {
        LengthUnit.METER -> """<Metric areaUnit="squareMeter" linearUnit="meter" volumeUnit="cubicMeter" temperatureUnit="celsius" pressureUnit="milliBars" angularUnit="decimal degrees" directionUnit="decimal degrees"/>"""
        LengthUnit.US_SURVEY_FOOT -> """<Imperial areaUnit="squareFoot" linearUnit="USSurveyFoot" volumeUnit="cubicFeet" temperatureUnit="fahrenheit" pressureUnit="inHG" angularUnit="decimal degrees" directionUnit="decimal degrees"/>"""
        LengthUnit.INTERNATIONAL_FOOT -> """<Imperial areaUnit="squareFoot" linearUnit="foot" volumeUnit="cubicFeet" temperatureUnit="fahrenheit" pressureUnit="inHG" angularUnit="decimal degrees" directionUnit="decimal degrees"/>"""
    }

    private fun f(v: Double) = "%.4f".format(Locale.US, v)
}
