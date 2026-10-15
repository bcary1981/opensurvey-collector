// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.pipeline

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.opensurvey.core.cogo.Coord
import java.time.Instant

private val T0: Instant = Instant.parse("2026-10-15T15:00:00Z")

/** A made-up mill manifest: semicolons, a BOM, a quoted comma, a blank ID column for unique IDs. */
private const val MANIFEST = "﻿Unique ID;Pipe No;Heat No;Length (ft);OD;Wall;Grade;Coating\r\n" +
    ";10341;H7731;40.12;16;0.375;X52;FBE\r\n" +
    ";10342;H7731;39.88;16;0.375;X52;FBE\r\n" +
    ";10347;H7740;40.05;16;0.375;X52;\"FBE, ARO\"\r\n"

private fun tally(): Tally {
    val csv = "Joint #,Pipe #,Heat #,Length,Size,Wall Thickness,Grade,Coating\n" +
        "J1,10341,H7731,40.12,16,0.375,X52,FBE\n" +
        "J2,10342,H7731,39.88,16,0.375,X52,FBE\n" +
        "J3,10347,H7740,40.05,16,0.375,X52,FBE\n" +
        "J4,10350,H7740,40.00,16,0.375,X52,FBE\n"
    return Tally.fromCsv(csv, minPupLength = 2.0).first
}

class TallyTest {
    @Test fun `columns are recognised and the CSV round-trips with status columns`() {
        val t = tally()
        assertEquals(TallyColumns("Joint #", "Pipe #", "Length", "Heat #"), t.spec)
        val checked = t.check("j2", Fix(T0, 39.7, -105.0, 1600.0, 1000.0, 2000.0, 1590.0, 123.4))
        val (back, w) = Tally.fromCsv(checked.toCsv(), minPupLength = 2.0)
        assertTrue(w.isEmpty())
        assertEquals(t.columns, back.columns)
        assertTrue(back["J2"]!!.checked)
        assertEquals(123.4, back["J2"]!!.fix!!.station!!, 1e-9)
        assertFalse(back["J1"]!!.checked)
    }

    @Test fun `search by full id, mill number, last digits`() {
        val t = tally()
        assertEquals(listOf("J3"), t.search("j3").map(t::id))
        assertEquals(listOf("J3"), t.search("347").map(t::id))
        assertEquals(listOf("J1", "J2", "J3", "J4"), t.search("103").map(t::id))
        assertEquals(listOf("J3", "J4"), t.find(mapOf("Heat #" to "7740")).map(t::id))
        assertEquals("J4", t.id(t.after("J3")!!))
        assertNull(t.after("J4"))
    }

    @Test fun `shortening a joint offers a PUP, and the PUP inherits the mother's details`() {
        val t = tally()
        val small = t.update("J3", mapOf("Length" to "39.00"), null)
        assertNull(small.pup) // 1.05 cut is under the 2.0 minimum
        assertTrue(small.tally["J3"]!!.modified)
        val cut = t.update("J3", mapOf("Length" to "30.05"), Fix(T0))
        val pup = cut.pup!!
        assertEquals("J3-A", pup.suggestedId)
        assertEquals(10.0, pup.length, 1e-9)
        val withPup = cut.tally.addPup(pup.motherId, pup.suggestedId, pup.length, Fix(T0))
        val p = withPup["J3-A"]!!
        assertEquals("J3", p.pupOf)
        assertEquals("H7740", withPup.heat(p))
        assertEquals("10.00", p["Length"])
        assertEquals("J3-B", withPup.nextPupId("J3"))
        assertEquals(40.05, withPup["J3"]!!.originalLength!!, 1e-9)
        assertEquals(1, withPup.stats().pups)
        assertThrows(IllegalArgumentException::class.java) { withPup.addPup("J3", "J1", 1.0, null) }
    }

    @Test fun `manifest with blank unique ids is read, compared and differences reported`() {
        val (m, w) = Tally.fromCsv(MANIFEST, TallyColumns("Unique ID", "Pipe No", "Length (ft)", "Heat No"), keepBlankIds = true)
        assertTrue(w.isEmpty())
        assertEquals("FBE, ARO", m.joints[2]["Coating"])
        val mine = Tally.fromCsv("Unique ID,Pipe No,Heat No,Length (ft),Coating\nA1,10347,H7740,40.050,FBE\n", TallyColumns("Unique ID", "Pipe No", "Length (ft)", "Heat No")).first
        val diffs = mine.compare(mine.joints[0], m)
        assertEquals(listOf(ManifestDiff("Coating", "FBE", "FBE, ARO")), diffs) // 40.050 = 40.05
    }

    @Test fun `cut pipe at a tie-in makes a dash-letter PUP and keeps the manifest length`() {
        val t = Tally.fromCsv("Joint #,Heat #,Length,Size,Grade\n220,H901,40,16,X52\n221,H901,40,16,X52\n", minPupLength = 2.0).first
        val r = t.cut("220", 10.0, fix = Fix(T0))
        assertEquals(30.0, r.newLength, 1e-9)
        assertEquals("220-A", r.pupId)
        val j = r.tally["220"]!!
        assertEquals("30.00", j["Length"])
        assertEquals(40.0, j.originalLength!!, 1e-9)
        assertTrue(j.modified)
        val pup = r.tally["220-A"]!!
        assertEquals("10.00", pup["Length"]); assertEquals("H901", pup["Heat #"]); assertEquals("X52", pup["Grade"]); assertEquals("220", pup.pupOf)
        // Cut again: the mother gives 220-B; a PUP cut again also takes the original joint's next letter.
        val r2 = r.tally.cut("220", 5.0)
        assertEquals("220-B", r2.pupId)
        assertEquals(40.0, r2.tally["220"]!!.originalLength!!, 1e-9) // still the manifest length
        val r3 = r2.tally.cut("220-A", 2.0)
        assertEquals("220-C", r3.pupId)
        assertEquals("220", r3.tally.rootOf("220-C"))
        assertEquals("8.00", r3.tally["220-A"]!!["Length"])
        // Scrap: shortened, no PUP; and a chosen ID.
        val scrap = t.cut("221", 1.5, keepPup = false)
        assertNull(scrap.pupId)
        assertEquals(2, scrap.tally.joints.size)
        assertEquals("221-X", t.cut("221", 3.0, pupId = "221-X").pupId)
        assertThrows(IllegalArgumentException::class.java) { t.cut("220", 40.0) }
        // The status columns round-trip.
        val back = Tally.fromCsv(r3.tally.toCsv()).first
        assertEquals(40.0, back["220"]!!.originalLength!!, 1e-9)
        assertEquals("220-A", back["220-C"]!!.pupOf)
        assertEquals("AA", Tally.letters(27)); assertEquals("Z", Tally.letters(26))
    }

    @Test fun `rename, duplicates and new joints`() {
        val t = tally()
        assertThrows(IllegalArgumentException::class.java) { t.rename("J1", "J2") }
        val r = t.rename("J1", "J1-R")
        assertTrue("J1-R" in r && "J1" !in r)
        val a = t.add(mapOf("Joint #" to "J9", "Heat #" to "H1", "Length" to "20"), Fix(T0))
        assertEquals(5, a.joints.size)
        assertThrows(IllegalArgumentException::class.java) { a.add(mapOf("Joint #" to "j9"), null) }
        val (d, w) = Tally.fromCsv("Joint #,Length\nX,1\nX,2\n,3\n")
        assertEquals(1, d.joints.size)
        assertEquals(2, w.size)
    }
}

class WeldMapTest {
    private val t = tally()

    private fun weld(id: String, b: String?, a: String?, vararg f: Pair<String, String>) = MapRecord(MapKind.WELD, id, b, a, mapOf(*f), fix = Fix(T0))

    @Test fun `next defaults follow the direction and the tally`() {
        val m = WeldMap(emptyList()).put(weld("W0099", "J1", "J2"), t)
        val down = m.nextDefaults(m["W0099"], Direction.DOWNSTREAM, WeldIdDefault.INCREASING, t, fromTally = true)
        assertEquals(MapRecord(MapKind.WELD, "W0100", "J2", "J3"), down)
        val up = WeldMap(emptyList()).put(weld("12-005", "J3", "J4"), t)
        val u = up.nextDefaults(up["12-005"], Direction.UPSTREAM, WeldIdDefault.DECREASING, t, fromTally = true)
        // By default nothing is assumed about laying order: only the carried joint is filled.
        assertEquals(MapRecord(MapKind.WELD, "W0100", "J2", null), m.nextDefaults(m["W0099"], Direction.DOWNSTREAM, WeldIdDefault.INCREASING, t))
        assertEquals(MapRecord(MapKind.WELD, "12-004", "J2", "J3"), u) // J3 carried ahead; the joint before it in the tally behind
        assertEquals("", WeldMap.step("WELD", 1))
        assertEquals("W10", WeldMap.step("W9", 1))
    }

    @Test fun `validation blocks bad welds and warns about reused or unknown joints`() {
        val m = WeldMap(emptyList()).put(weld("W1", "J1", "J2"), t)
        assertTrue(m.validate(weld("W2", "J2", "J2"), t).any { it.blocking })
        assertTrue(m.validate(weld("W1", "J2", "J3"), t).any { it.blocking }) // duplicate ID
        assertThrows(IllegalArgumentException::class.java) { m.put(weld("W2", null, "J3"), t) }
        val warn = m.validate(weld("W2", "J9", "J2"), t)
        assertEquals(listOf(false, false), warn.map { it.blocking })
        assertTrue(warn[0].message.contains("J9"))
        assertTrue(warn[1].message.contains("already has a weld behind"))
        val bend = MapRecord(MapKind.BEND, "B1", null, "J2", mapOf("Degrees" to "12.5"))
        assertTrue(m.validate(bend, t).isEmpty())
    }

    @Test fun `sequence links welds joint to joint, places bends and loose ends, and cut-outs go last`() {
        var m = WeldMap(emptyList())
        m = m.put(weld("W3", "J3", "J4"), t)
        m = m.put(weld("W1", "J1", "J2"), t)
        m = m.put(MapRecord(MapKind.LOOSE_END, "LE1", null, "J4"), t)
        m = m.put(weld("W2", "J2", "J3"), t)
        m = m.put(MapRecord(MapKind.BEND, "B1", null, "J2"), t)
        assertEquals(listOf("W1", "B1", "W2", "W3", "LE1"), m.sequence().map { it.id })
        assertEquals("W3", m.neighbour("W2", forward = true)!!.id)
        val cut = m.cutOut("W2", "failed X-ray")
        assertNull(cut["W2"])
        val replaced = cut.put(weld("W2R", "J2", "J3", "Welder Initials" to "BC"), t)
        assertTrue(replaced.validate(weld("W2S", "J2", "J3"), t).isNotEmpty())
        val seq = replaced.sequence()
        assertEquals("W2R", seq[2].id)
        assertTrue(seq.last().cutOut && seq.last().note == "failed X-ray")
        val csv = WeldMap.fromCsv(replaced.toCsv())
        assertEquals(replaced.records.map { it.copy(fix = null) }, csv.records.map { it.copy(fix = null) })
        assertEquals(T0, csv.records.first().fix!!.at)
        assertEquals("J2", replaced.swap("W1")["W1"]!!.jointBack)
    }
}

class LedgerTest {
    private val names = listOf("Joint# Ahead", "Joint# Back", "Heat# Ahead", "Heat# Back", "Welder Initials", "Date", "X-Ray #", "Station", "Cover")

    private fun ledger(): Ledger {
        var m = WeldMap(emptyList())
        m = m.put(MapRecord(MapKind.WELD, "X101", "J1", "J2", mapOf("Welder Initials" to "BC", "Date" to "2026-10-14")), null)
        m = m.put(MapRecord(MapKind.WELD, "X102", "J2", "J3", mapOf("Welder Initials" to "RD")), null)
        return Ledger("Line 7", tally(), m, LedgerSettings(minimumCover = 3.0, maxGroundDistance = 5.0, groundCode = "NG", jointLengthTolerance = 0.2))
    }

    @Test fun `links are found by name, including other spellings`() {
        val l = Links.detect(names)
        assertEquals(setOf("X-Ray #"), l.weldId)
        assertEquals(setOf("Joint# Back"), l.jointBack)
        assertEquals(setOf("Joint# Ahead"), l.jointAhead)
        assertEquals(setOf("Heat# Back"), l.heatBack)
        assertEquals(setOf("Heat# Ahead"), l.heatAhead)
        assertEquals(setOf("Station"), l.station)
        assertEquals(setOf("Cover"), l.cover)
        val other = Links.detect(listOf("XRAY_NO", "JOINT_AH", "JOINT_BK", "HEAT_AH", "HEAT_BK", "JOINT ID", "HEAT_NUMBER", "DEPTH_OF_COVER"))
        assertEquals(setOf("XRAY_NO"), other.weldId)
        assertEquals(setOf("JOINT_AH"), other.jointAhead)
        assertEquals(setOf("JOINT_BK"), other.jointBack)
        assertEquals(setOf("JOINT ID"), other.joint)
        assertEquals(setOf("HEAT_NUMBER"), other.heat)
        assertEquals(setOf("DEPTH_OF_COVER"), other.cover)
        assertFalse(other.isPipeFeature(listOf("COMMENTS")))
    }

    @Test fun `typing the X-ray number fills joints, heats and the welder from the map and tally`() {
        val l = ledger()
        val got = l.fillFromWeld("x101", names)
        assertEquals(
            mapOf("Joint# Back" to "J1", "Joint# Ahead" to "J2", "Heat# Back" to "H7731", "Heat# Ahead" to "H7731", "Welder Initials" to "BC", "Date" to "2026-10-14"),
            got,
        )
        assertTrue(l.fillFromWeld("nope", names).isEmpty())
        val next = l.nextWeldAfter(mapOf("Joint# Ahead" to "J2", "X-Ray #" to "X101"), Links.detect(names))
        assertEquals("X102", next!!.id)
    }

    @Test fun `store checks joint length, cover, station and corridor`() {
        val l = ledger().let { it.copy(settings = it.settings.copy(corridorLeft = 10.0, corridorRight = 10.0)) }
        val links = Links.detect(names)
        val w1 = PipePoint("1001", "WELD", 0.0, 0.0, 95.0, mapOf("X-Ray #" to "X101", "Joint# Back" to "J1", "Joint# Ahead" to "J2"))
        val ng = PipePoint("1002", "NG", 39.0, 1.0, 98.5, emptyMap())
        // J2 is 39.88 long; the next weld is shot 40.30 away (slope), 0.42 too long.
        val w2 = PipePoint("1003", "WELD", 40.3, 0.0, 95.0, mapOf("X-Ray #" to "X102", "Joint# Back" to "J2", "Joint# Ahead" to "J3"))
        val so = { n: Double, e: Double -> n + 1000.0 to e - 12.0 }
        val c = l.check(w2, listOf(w1, ng), links, stationOffset = so)
        assertEquals("J2", c.jointLength!!.joint)
        assertEquals(40.3 - 39.88, c.jointLength!!.difference, 1e-9)
        assertEquals(3.5, c.cover!!.cover, 1e-9)
        assertFalse(c.cover!!.belowMinimum)
        assertEquals(mapOf("Station" to "1040.30", "Cover" to "3.50"), c.computed)
        assertEquals(2, c.warnings.size, c.warnings.toString())
        assertTrue(c.warnings.any { it.contains("corridor") })
        assertTrue(c.warnings.any { it.startsWith("Joint J2") })
        // Ground too far and too shallow.
        val shallow = l.check(w2, listOf(w1, ng.copy(n = 30.0, z = 97.0)), links)
        assertTrue(shallow.cover!!.belowMinimum)
        assertEquals(3, shallow.warnings.size, shallow.warnings.toString())
        // Cover from a surface, minimum by station.
        val bySta = l.copy(settings = l.settings.copy(coverMethod = CoverMethod.SURFACE, minimumCoverByStation = listOf(0.0 to 3.0, 1040.0 to 5.0)))
        val s = bySta.check(w2, emptyList(), links, stationOffset = so, surfaceElevation = { _, _ -> 99.0 })
        assertEquals(4.0, s.cover!!.cover, 1e-9)
        assertTrue(s.cover!!.belowMinimum)
        // Points not on the pipe get no cover or joint checks.
        assertNull(l.check(ng, listOf(w1), links).cover)
    }

    @Test fun `joints laid out of tally order still chain, check and report`() {
        val t = Tally.fromCsv("Joint #,Pipe #,Heat #,Length\nJ-10341,10341,H1,40.0\nJ-10342,10342,H2,39.0\nJ-20347,20347,H3,38.0\nJ-10347,10347,H4,41.0\n").first
        var l = Ledger("Out of order", t)
        // Welded J-20347 → J-10341 → J-10342: nothing like tally order.
        fun weld(id: String, b: String, a: String) { l = l.copy(weldMap = l.weldMap.put(MapRecord(MapKind.WELD, id, b, a), t)) }
        weld("W1", "J-20347", "J-10341")
        weld("W2", "J-10341", "J-10342")
        assertEquals(listOf("W1", "W2"), l.weldMap.sequence().map { it.id })
        val next = l.weldMap.nextDefaults(l.weldMap["W2"], Direction.DOWNSTREAM, WeldIdDefault.INCREASING, t, l.settings.nextJointFromTally)
        assertEquals(MapRecord(MapKind.WELD, "W3", "J-10342", null), next)
        // "347" matches two joints. As the joint behind a new weld, J-20347 is taken (W1 is ahead of it): J-10347.
        assertEquals(Ledger.JointMatch.Found("J-10347"), l.resolveJoint("347", ahead = false))
        // As a joint ahead both are still open (J-20347 is the upstream end of the string): ask.
        assertEquals(Ledger.JointMatch.Several(listOf("J-20347", "J-10347")), l.resolveJoint("347", ahead = true))
        assertEquals(Ledger.JointMatch.Found("J-10342"), l.resolveJoint("42"))
        assertEquals(Ledger.JointMatch.None, l.resolveJoint("999"))
        assertTrue(l.resolveJoint("103") is Ledger.JointMatch.Several)
        // Joint length is checked between the welds actually on J-10341 (40.0), wherever it sits in the tally.
        val links = Links.detect(names)
        val p1 = PipePoint("1", "WELD", 0.0, 0.0, 100.0, mapOf("X-Ray #" to "W1", "Joint# Back" to "J-20347", "Joint# Ahead" to "J-10341"))
        val p2 = PipePoint("2", "WELD", 40.05, 0.0, 100.0, mapOf("X-Ray #" to "W2", "Joint# Back" to "J-10341", "Joint# Ahead" to "J-10342"))
        val jl = l.jointLength(p2, listOf(p1), links)!!
        assertEquals("J-10341", jl.joint); assertEquals(0.05, jl.difference, 1e-9)
        // A tie-in cut on J-10342 keeps its weld and makes J-10342-A for elsewhere on the line.
        val (cut, r) = l.cut("J-10342", 10.0, fix = Fix(T0))
        assertEquals("J-10342-A", r.pupId)
        assertEquals("W2", cut.weldMap.weldsOn("J-10342").first!!.id)
        assertEquals(Ledger.JointMatch.Found("J-10342-A"), cut.resolveJoint("J-10342-A"))
    }

    @Test fun `weld not mapped or already surveyed is flagged`() {
        val l = ledger()
        val links = Links.detect(names)
        val p = PipePoint("2000", "WELD", 0.0, 0.0, null, mapOf("X-Ray #" to "X999", "Joint# Back" to "J7"))
        val c = l.check(p, emptyList(), links)
        assertTrue(c.warnings.any { it.contains("J7") } && c.warnings.any { it.contains("X999") })
        val surveyed = l.copy(weldMap = l.weldMap.markSurveyed("X101", "1001"))
        assertTrue(surveyed.check(p.copy(attributes = mapOf("X-Ray #" to "X101")), emptyList(), links).warnings.any { it.contains("already surveyed") })
    }

    @Test fun `crews merge without losing checks, surveys or cut-outs`() {
        val base = ledger()
        val crewA = base.copy(tally = base.tally!!.check("J1", Fix(T0.plusSeconds(60))), weldMap = base.weldMap.markSurveyed("X101", "1001"))
        val crewB = base.copy(
            tally = base.tally!!.add(mapOf("Joint #" to "J5", "Length" to "12"), Fix(T0)).update("J1", mapOf("Grade" to "X60"), Fix(T0.plusSeconds(120))).tally,
            weldMap = base.weldMap.cutOut("X102").put(MapRecord(MapKind.WELD, "X102R", "J2", "J3", fix = Fix(T0.plusSeconds(300))), null),
        )
        val (ab, r1) = Merge.ledgers(crewA, crewB)
        assertEquals(1, r1.jointsAdded)
        assertEquals("X60", ab.tally!!["J1"]!!["Grade"])
        assertTrue(ab.tally!!["J1"]!!.checked)
        assertEquals("1001", ab.weldMap["X101"]!!.surveyedPoint)
        assertNull(ab.weldMap["X102"])
        assertEquals("X102R", ab.weldMap["X102R"]!!.id)
        assertTrue(ab.weldMap.records.any { it.cutOut && it.id == "X102" })
        assertTrue(r1.conflicts.isEmpty())
        val p = ab.progress()
        assertEquals(5, p.joints); assertEquals(1, p.cutOuts); assertEquals(1, p.surveyed)
    }

    @Test fun `reports render every section`() {
        val l = ledger()
        val links = Links.detect(names)
        val tallyHtml = LedgerReports.tally(l, T0)
        assertTrue(tallyHtml.contains("Tally report") && tallyHtml.contains("H7740") && tallyHtml.contains("X101"))
        val map = LedgerReports.weldMap(l, T0)
        assertTrue(map.indexOf("X101") < map.indexOf("X102"))
        val ab = LedgerReports.asBuilt(l, listOf(AsBuiltRow("1001", "WELD", 1.0, 2.0, 3.0, mapOf("X-Ray #" to "X101", "Joint# Back" to "J1", "Joint# Ahead" to "J2"))), links, T0)
        assertTrue(ab.contains("Behind: Heat #") && ab.contains("40.12") && ab.contains("39.88"))
    }
}

class PipeCogoTest {
    @Test fun `deflection right, sag, and true angle`() {
        val d = PipeCogo.deflection(Coord(0.0, 0.0, 100.0), Coord(100.0, 0.0, 100.0), Coord(200.0, 100.0, 100.0 - 100.0 * Math.sqrt(2.0)))
        assertEquals(45.0, d.horizontal, 1e-9)
        assertEquals(45.0, d.vertical!!, 1e-9) // falls at 45° below the level line: positive = sag
        assertEquals(60.0, d.trueDeflection!!, 1e-9) // (0,1,0)·(1,1,-√2)/2 = 1/2
        assertEquals(-90.0, PipeCogo.deflection(Coord(0.0, 0.0), Coord(10.0, 0.0), Coord(10.0, -10.0)).horizontal, 1e-9)
        assertNull(PipeCogo.deflection(Coord(0.0, 0.0), Coord(10.0, 0.0), Coord(10.0, -10.0)).vertical)
    }

    @Test fun `crossing angle clockwise from the flow, and vertical clearance`() {
        // Pipe flowing north; a road crossing from south-west to north-east.
        val x = PipeCogo.crossing(Coord(0.0, 0.0, 95.0), Coord(100.0, 0.0, 96.0), Coord(40.0, -10.0, 100.0), Coord(60.0, 10.0, 100.0), upperDiameter = 0.0)!!
        assertEquals(45.0, x.angle, 1e-9)
        assertEquals(50.0, x.point.n, 1e-9)
        assertEquals(95.5, x.pipeElevation!!, 1e-9)
        assertEquals(4.5, x.clearance!!, 1e-9)
        assertFalse(x.pipeIsAbove!!)
        // A foreign line under the pipe, crossing the other way, 0.5 diameter pipe above.
        val y = PipeCogo.crossing(Coord(0.0, 0.0, 95.0), Coord(100.0, 0.0, 95.0), Coord(60.0, -10.0, 92.0), Coord(40.0, 10.0, 92.0), upperDiameter = 0.5)!!
        assertEquals(135.0, y.angle, 1e-9)
        assertEquals(2.5, y.clearance!!, 1e-9)
        assertTrue(y.pipeIsAbove!!)
        assertNull(PipeCogo.crossing(Coord(0.0, 0.0), Coord(1.0, 0.0), Coord(0.0, 1.0), Coord(1.0, 1.0)))
    }

    @Test fun `averaged laser shots and corridor points`() {
        val a = PipeCogo.averaged(listOf(Coord(10.0, 0.0, 1.0), Coord(10.2, 0.0, 1.1), Coord(10.1, 0.3, 0.9)))
        assertEquals(10.1, a.point.n, 1e-9)
        assertEquals(0.1, a.point.e, 1e-9)
        assertTrue(a.horizontalRms in 0.1..0.2)
        val c = PipeCogo.corridorPoints(listOf(Coord(0.0, 0.0, 5.0), Coord(100.0, 0.0, 6.0)), 15.0, 10.0)
        assertEquals(listOf(Coord(0.0, -15.0, 5.0), Coord(0.0, 10.0, 5.0), Coord(100.0, -15.0, 6.0), Coord(100.0, 10.0, 6.0)), c)
    }

    @Test fun `csv parser handles quotes, embedded newlines and semicolons`() {
        assertEquals(listOf(listOf("a", "b,c", "d\"e"), listOf("1", "line\nbreak", "")), Csv.parse("a,\"b,c\",\"d\"\"e\"\r\n1,\"line\nbreak\",\r\n\r\n"))
        val rows = listOf(listOf("x", " lead", "q\"t"))
        assertEquals(rows, Csv.parse(Csv.write(rows)))
        assertEquals(39.6, parseLength("39.6 ft")!!, 1e-12)
        assertEquals(12.5, parseLength("12,5")!!, 1e-12)
    }
}
