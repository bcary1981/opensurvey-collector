// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.instruments

import java.io.IOException
import java.util.Locale

/** Sends one GeoCOM request line and returns the instrument's reply line. Blocking. */
public fun interface GeoComLink {
    @Throws(IOException::class)
    public fun exchange(request: String, timeoutMillis: Long): String
}

/** The instrument refused or failed a request. [code] is the GeoCOM return code. */
public class GeoComException(public val code: Int, message: String) : IOException(message)

/** One reading: horizontal circle and zenith angle in degrees, slope distance in metres (null if none). */
public data class TpsMeasurement(
    public val hz: Double,
    public val zenith: Double,
    public val slopeDistance: Double?,
    /** Set when the instrument returned values with a warning (e.g. not fully corrected). */
    public val warningCode: Int? = null,
)

/**
 * Leica GeoCOM over a serial link (TPS1200, TS/TM30, TS16 and similar), using the published
 * ASCII protocol: requests `%R1Q,<rpc>:<params>`, replies `%R1P,<com>,<tid>:<rc>,<values>`.
 * Angles go over the wire in radians; this class speaks degrees.
 */
public class GeoCom(private val link: GeoComLink, private val timeoutMillis: Long = 10_000) {

    public fun instrumentName(): String = call(5004).getOrElse(0) { "" }.trim('"')

    /** Measures distance and angles in one go (BAP_MeasDistanceAngle). */
    public fun measure(mode: Int = BAP_DEF_DIST): TpsMeasurement {
        val r = callWithCode(17017, mode.toString(), timeout = 30_000)
        return TpsMeasurement(deg(r.values[0]), deg(r.values[1]), r.values[2].toDouble().takeIf { it > 0 }, r.warning)
    }

    /** Starts a distance measurement (TMC_DoMeasure); read it with [simpleMeasurement]. */
    public fun doMeasure(program: Int = TMC_DEF_DIST, inclination: Int = TMC_AUTO_INC) {
        call(2008, "$program,$inclination")
    }

    /** Angles plus the last measured distance (TMC_GetSimpleMea). */
    public fun simpleMeasurement(waitMillis: Int = 5_000, inclination: Int = TMC_AUTO_INC): TpsMeasurement {
        val r = callWithCode(2108, "$waitMillis,$inclination", timeout = waitMillis + timeoutMillis)
        return TpsMeasurement(deg(r.values[0]), deg(r.values[1]), r.values[2].toDouble().takeIf { it > 0 }, r.warning)
    }

    /** Current angles without a distance (TMC_GetAngle5). */
    public fun angles(inclination: Int = TMC_AUTO_INC): TpsMeasurement {
        val r = callWithCode(2107, inclination.toString())
        return TpsMeasurement(deg(r.values[0]), deg(r.values[1]), null, r.warning)
    }

    /** Sets the horizontal circle to [hz] degrees (clears any distance first, as the instrument requires). */
    public fun setOrientation(hz: Double) {
        doMeasure(TMC_CLEAR)
        call(2113, rad(hz))
    }

    /** Turns a motorised instrument to [hz] / [zenith] degrees (AUT_MakePositioning). */
    public fun turnTo(hz: Double, zenith: Double, precise: Boolean = false, lockOnTarget: Boolean = false) {
        call(9027, "${rad(hz)},${rad(zenith)},${if (precise) 1 else 0},${if (lockOnTarget) 1 else 0},0", timeout = 30_000)
    }

    /** Fine-points onto the prism with ATR within the search ranges (degrees). */
    public fun fineAdjust(searchHz: Double = 1.0, searchV: Double = 1.0) {
        call(9037, "${rad(searchHz)},${rad(searchV)}", timeout = 30_000)
    }

    private data class Reply(val values: List<String>, val warning: Int?)

    private fun call(rpc: Int, params: String = "", timeout: Long = timeoutMillis): List<String> = callWithCode(rpc, params, timeout).values

    private fun callWithCode(rpc: Int, params: String = "", timeout: Long = timeoutMillis): Reply {
        val reply = link.exchange("%R1Q,$rpc:$params", timeout).trim()
        val m = REPLY.matchEntire(reply) ?: throw IOException("Unexpected reply to $rpc: $reply")
        val com = m.groupValues[1].toInt()
        if (com != 0) throw GeoComException(com, "Communication error $com on request $rpc")
        val fields = split(m.groupValues[3])
        val rc = fields.firstOrNull()?.toIntOrNull() ?: throw IOException("No return code in reply to $rpc")
        return when (rc) {
            0 -> Reply(fields.drop(1), null)
            in WARNINGS -> Reply(fields.drop(1), rc)
            else -> throw GeoComException(rc, message(rc, rpc))
        }
    }

    private fun split(s: String): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        var quoted = false
        for (c in s) {
            when {
                c == '"' -> { quoted = !quoted; sb.append(c) }
                c == ',' && !quoted -> { out += sb.toString(); sb.clear() }
                else -> sb.append(c)
            }
        }
        out += sb.toString()
        return out
    }

    private fun deg(s: String) = Math.toDegrees(s.toDouble())
    private fun rad(d: Double) = "%.10f".format(Locale.US, Math.toRadians(d))

    public companion object {
        public const val TMC_STOP: Int = 0
        public const val TMC_DEF_DIST: Int = 1
        public const val TMC_CLEAR: Int = 3
        public const val TMC_AUTO_INC: Int = 1
        public const val BAP_DEF_DIST: Int = 2

        private val REPLY = Regex("""^%R1P,(\d+),(\d+):(.*)$""")

        /** Results returned with values that may be less accurate (no full correction, accuracy not guaranteed). */
        internal val WARNINGS = setOf(1283, 1284)

        internal fun message(rc: Int, rpc: Int): String = when (rc) {
            2 -> "Invalid parameter (request $rpc)"
            3 -> "Not available on this instrument (request $rpc)"
            1285 -> "No distance measured: aim at the target and measure again"
            1288, 1292 -> "Distance measurement failed: check the target"
            1293 -> "Instrument busy: try again"
            8710 -> "No target found by ATR"
            else -> "Instrument returned error $rc on request $rpc"
        }
    }
}
