// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.survey

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GnssStyleTest {
    @Test fun `network RTK is ready out of the box and sends positions only for network solutions that need them`() {
        assertTrue(GnssStyle.RTK_NETWORK.problems().isEmpty())
        assertTrue(GnssStyle.RTK_NETWORK.sendsPositionToCaster)
        assertFalse(GnssStyle.RTK_NETWORK.copy(network = NetworkSolution.SINGLE_BASE).sendsPositionToCaster)
        assertFalse(GnssStyle.RTK_RADIO.sendsPositionToCaster)
    }

    @Test fun `radio and base styles say what still has to be set`() {
        val p = GnssStyle.RTK_RADIO.problems()
        assertTrue(p.any { it.startsWith("Set the radio frequency") })
        assertTrue(p.any { it.startsWith("Choose the known point") })
        val ready = GnssStyle.RTK_RADIO.copy(
            radio = RadioSettings(frequencyMHz = 461.025, callSign = "WQAB123"),
            base = BaseOptions(position = BasePosition.KnownPoint("CP1")),
        )
        assertEquals(emptyList<String>(), ready.problems())
        assertTrue(RadioSettings(frequencyMHz = 300.0).problems().any { it.contains("outside the usual") })
        assertTrue(RadioSettings(frequencyMHz = 461.0, callSign = "X", airLinkBps = 19200, protocol = RadioProtocol.TRIMTALK_450S).problems().any { it.contains("4FSK") })
        assertTrue(RadioSettings(frequencyMHz = 461.0).problems().any { it.contains("call sign") })
    }

    @Test fun `post-processed styles refuse a correction link, static needs the antenna code`() {
        assertTrue(GnssStyle.FAST_STATIC.problems().isEmpty())
        assertTrue(GnssStyle.FAST_STATIC.copy(link = CorrectionLink.RADIO).problems().any { it.contains("post-processed") })
        assertEquals(listOf("Set the NGS antenna code; OPUS needs it."), GnssStyle.STATIC_OPUS.problems())
        assertTrue(GnssStyle.STATIC_OPUS.copy(antennaCode = "TRM115000.00 NONE").problems().isEmpty())
        assertTrue(GnssStyle.RTK_LOGGING.copy(logging = null).problems().any { it.contains("logging settings") })
        assertTrue(GnssStyle.RTK_OWN_BASE_INTERNET.copy(network = NetworkSolution.VRS).problems().any { it.contains("Single base") })
        assertEquals(8, GnssStyle.PRESETS.map { it.name }.toSet().size)
    }

    @Test fun `occupation times follow the satellite count`() {
        val r = OccupationRule.FAST_STATIC
        assertNull(r.requiredMinutes(3))
        assertEquals(20.0, r.requiredMinutes(4))
        assertEquals(15.0, r.requiredMinutes(5))
        assertEquals(8.0, r.requiredMinutes(11))
        assertEquals(120.0, OccupationRule.OPUS_STATIC.requiredMinutes(4))
        val o = Occupation("BASE1", "Static", 0, 7_260_000, 8, "TRM115000.00 NONE", AntennaHeight(1.7295), 120.0)
        assertEquals(121.0, o.minutes, 1e-9)
        assertTrue(o.longEnough)
    }

    @Test fun `ARP heights from vertical, offset and slant measurements`() {
        assertEquals(1.7295, AntennaHeight(1.7295).arpHeightMeters, 1e-12)
        assertEquals(1.80, AntennaHeight(1.75, HeightMethod.VERTICAL_WITH_OFFSET, offsetToArpMeters = 0.05).arpHeightMeters, 1e-12)
        // 3-4-5 triangle: slant 0.5 at radius 0.3 is 0.4 vertical to the edge; ARP 0.05 below it.
        assertEquals(0.35, AntennaHeight(0.5, HeightMethod.SLANT, offsetToArpMeters = -0.05, radiusMeters = 0.3).arpHeightMeters, 1e-12)
        assertThrows(IllegalArgumentException::class.java) { AntennaHeight(0.1, HeightMethod.SLANT, radiusMeters = 0.2) }
    }
}
