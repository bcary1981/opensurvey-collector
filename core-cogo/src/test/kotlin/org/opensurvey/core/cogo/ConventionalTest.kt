// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.cogo

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.atan2
import kotlin.math.hypot

class ConventionalTest {
    private val station = Coord(5000.0, 2000.0, 100.0)
    private val hi = 1.55
    private val orientation = 37.25 // azimuth = Hz + 37.25

    /** A perfect reading from [station] to [p] with a 1.8 rod. */
    private fun read(p: Coord, ht: Double = 1.8): TsReading {
        val hd = station.horizontalDistanceTo(p)
        val dz = p.z!! + ht - (station.z!! + hi)
        val zen = Math.toDegrees(atan2(hd, dz))
        return TsReading(Angles.normalize(Angles.azimuth(station, p) - orientation), zen, hypot(hd, dz), ht)
    }

    @Test fun `backsight orientation and reduced shots`() {
        val bs = Coord(5100.0, 2100.0, 101.0)
        val chk = Conventional.backsight(station, hi, bs, read(bs))
        assertEquals(orientation, chk.orientation, 1e-9)
        assertEquals(0.0, chk.distanceError!!, 1e-9)
        assertEquals(0.0, chk.elevationError!!, 1e-9)
        val setup = StationSetup(station, hi, chk.orientation)
        val target = Coord(4930.0, 2055.5, 97.3)
        val got = setup.reduce(read(target))!!
        assertEquals(target.n, got.n, 1e-9); assertEquals(target.e, got.e, 1e-9); assertEquals(target.z!!, got.z!!, 1e-9)
        assertEquals(read(target).hz, setup.hzTo(target), 1e-9)
        assertEquals(read(target, 0.0).zenith, setup.zenithTo(target)!!, 1e-9)
    }

    @Test fun `resection recovers the station from three known points`() {
        val known = listOf("A" to Coord(5150.0, 2020.0, 102.0), "B" to Coord(4980.0, 2210.0, 99.0), "C" to Coord(4850.0, 1900.0, 98.0))
        val r = Conventional.resection(known, known.map { read(it.second) }, hi)
        assertEquals(station.n, r.setup.station.n, 1e-6)
        assertEquals(station.e, r.setup.station.e, 1e-6)
        assertEquals(station.z!!, r.setup.station.z!!, 1e-6)
        assertEquals(orientation, r.setup.orientation, 1e-7)
        assertTrue(r.sigma0 < 1e-3)
        // Angles only (no distances) still solves with three points.
        val angles = Conventional.resection(known, known.map { read(it.second).copy(slopeDistance = null) }, hi)
        assertEquals(station.n, angles.setup.station.n, 1e-4)
        assertEquals(station.e, angles.setup.station.e, 1e-4)
    }

    @Test fun `taped structure closes`() {
        val r = Taping.rectangular(Coord(0.0, 0.0), Coord(0.0, 30.0), listOf(20.0, 30.0, 20.0))
        assertEquals(0.0, r.misclosure, 1e-9)
        assertEquals(4, r.corners.size)
        assertEquals(Coord(-20.0, 30.0).n, r.corners[2].n, 1e-9)
        val bad = Taping.rectangular(Coord(0.0, 0.0), Coord(0.0, 30.0), listOf(20.0, 30.0, 20.1))
        assertEquals(0.1, bad.misclosure, 1e-9)
    }
}
