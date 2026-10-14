// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.platform.ntrip

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SourceTableTest {

    private val table = """
        CAS;caster.example.org;2101;Example;EX;0;USA;39.74;-104.99;0.0.0.0;0;http://example.org
        NET;EXNET;Example;B;N;http://example.org;none;help@example.org;none
        STR;VRS_RTCM3;Denver VRS;RTCM 3.2;1004(1),1005(10),1077(1);2;GPS+GLO+GAL+BDS;EXNET;USA;39.74;-104.99;1;1;ExampleCaster 2.0;none;B;N;9600;
        STR;CODN;Denver base;RTCM 3.2;1005(10),1077(1);2;GPS+GLO;EXNET;USA;39.70;-105.00;0;0;ExampleRx;none;B;N;4800;
        STR;BOULDER;Boulder base;RTCM 3.2;1077(1);2;GPS;EXNET;USA;40.01;254.73;0;0;ExampleRx;none;B;N;;
        ENDSOURCETABLE
        STR;IGNORED;after end;RTCM 3;;2;GPS;X;USA;0;0;0;0;x;none;N;N;0;
    """.trimIndent().replace("\n", "\r\n")

    @Test
    fun `parses STR records only, up to ENDSOURCETABLE`() {
        val entries = SourceTable.parse(table)
        assertEquals(listOf("VRS_RTCM3", "CODN", "BOULDER"), entries.map { it.mountpoint })
        val vrs = entries[0]
        assertTrue(vrs.requiresGga)
        assertTrue(vrs.isNetworkSolution)
        assertEquals("GPS+GLO+GAL+BDS", vrs.navSystems)
        assertEquals("B", vrs.authentication)
        assertFalse(vrs.fee)
        assertEquals(9600, vrs.bitrate)
        assertFalse(entries[1].requiresGga)
    }

    @Test
    fun `longitudes given as 0-360 are normalised`() {
        val boulder = SourceTable.parse(table).first { it.mountpoint == "BOULDER" }
        assertEquals(-105.27, boulder.longitude!!, 1e-9)
    }

    @Test
    fun `distance sorts the nearest base first`() {
        val rover = 39.80 to -105.05
        val nearest = SourceTable.parse(table).minByOrNull { it.distanceKmTo(rover.first, rover.second)!! }!!
        assertEquals("VRS_RTCM3", nearest.mountpoint)
        val km = SourceTable.parse(table)[1].distanceKmTo(rover.first, rover.second)!!
        assertEquals(11.9, km, 0.2)
    }
}
