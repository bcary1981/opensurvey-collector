// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: Apache-2.0

package org.opensurvey.core.geodesy

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import kotlin.math.floor

/**
 * A geoid model grid: geoid height N in metres, so orthometric height H = h − N.
 *
 * Reads the NGS binary grid format used for GEOID18, GEOID12B and their regional pieces
 * (a 44-byte header, then rows of 32-bit floats from south to north, west to east). Both
 * byte orders are detected. The file is memory-mapped, so a 30 MB national grid costs
 * no heap; crop it to the job area for offline packs.
 *
 * Interpolation is bilinear, as PROJ does for geoid grids. Points outside the grid, or in a
 * cell with a missing value, return null: the app must never invent a geoid height.
 */
public class GeoidGrid private constructor(
    public val name: String,
    private val data: ByteBuffer,
    private val dataOffset: Int,
    public val southLat: Double,
    /** Western edge in degrees east, 0–360 as stored by NGS. */
    public val westLon: Double,
    public val dLat: Double,
    public val dLon: Double,
    public val rows: Int,
    public val cols: Int,
) {
    public val northLat: Double get() = southLat + (rows - 1) * dLat
    public val eastLon: Double get() = westLon + (cols - 1) * dLon

    /** Geoid height in metres at [latDeg], [lonDeg] (either −180..180 or 0..360), or null outside the grid. */
    public fun geoidHeight(latDeg: Double, lonDeg: Double): Double? {
        val lon = if (lonDeg < westLon) lonDeg + 360.0 else lonDeg
        val y = (latDeg - southLat) / dLat
        val x = (lon - westLon) / dLon
        if (y < 0 || x < 0 || y > rows - 1 || x > cols - 1) return null
        val r0 = floor(y).toInt().coerceAtMost(rows - 2)
        val c0 = floor(x).toInt().coerceAtMost(cols - 2)
        val fy = y - r0
        val fx = x - c0
        val v00 = value(r0, c0); val v01 = value(r0, c0 + 1)
        val v10 = value(r0 + 1, c0); val v11 = value(r0 + 1, c0 + 1)
        if (listOf(v00, v01, v10, v11).any { it.isNaN() || it < -9000 || it > 9000 }) return null
        val south = v00 + (v01 - v00) * fx
        val north = v10 + (v11 - v10) * fx
        return south.toDouble() + (north.toDouble() - south.toDouble()) * fy
    }

    /** Orthometric height H = h − N, or null where the grid has no value. */
    public fun orthometricHeight(latDeg: Double, lonDeg: Double, ellipsoidHeight: Double): Double? =
        geoidHeight(latDeg, lonDeg)?.let { ellipsoidHeight - it }

    public fun covers(latDeg: Double, lonDeg: Double): Boolean = geoidHeight(latDeg, lonDeg) != null

    private fun value(row: Int, col: Int): Float = data.getFloat(dataOffset + 4 * (row * cols + col))

    public companion object {
        private const val HEADER = 44

        /** Opens an NGS .bin grid by memory-mapping it. Throws [IOException] if it isn't one. */
        public fun open(file: File, name: String = file.nameWithoutExtension): GeoidGrid {
            RandomAccessFile(file, "r").use { raf ->
                val buf = raf.channel.map(FileChannel.MapMode.READ_ONLY, 0, raf.length())
                return parse(buf, name)
            }
        }

        /** Parses a grid held in memory (tests, cropped grids). */
        public fun parse(bytes: ByteBuffer, name: String): GeoidGrid {
            if (bytes.capacity() < HEADER) throw IOException("$name: too small to be a geoid grid")
            for (order in listOf(ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN)) {
                val b = bytes.duplicate().order(order)
                val south = b.getDouble(0); val west = b.getDouble(8)
                val dLat = b.getDouble(16); val dLon = b.getDouble(24)
                val rows = b.getInt(32); val cols = b.getInt(36); val kind = b.getInt(40)
                val plausible = kind == 1 && rows in 2..100_000 && cols in 2..100_000 &&
                    south in -90.0..90.0 && west in -360.0..360.0 && dLat > 0 && dLon > 0 && dLat < 10 && dLon < 10
                if (!plausible) continue
                val needed = HEADER.toLong() + 4L * rows * cols
                if (bytes.capacity() < needed) throw IOException("$name: truncated (${bytes.capacity()} of $needed bytes)")
                return GeoidGrid(name, b, HEADER, south, if (west < 0) west + 360 else west, dLat, dLon, rows, cols)
            }
            throw IOException("$name: not an NGS binary geoid grid")
        }

        /** Writes a grid in NGS format (little-endian). Used to crop national grids into job packs. */
        public fun encode(southLat: Double, westLon: Double, dLat: Double, dLon: Double, rows: Int, cols: Int, values: FloatArray): ByteBuffer {
            require(values.size == rows * cols)
            val b = ByteBuffer.allocate(HEADER + 4 * values.size).order(ByteOrder.LITTLE_ENDIAN)
            b.putDouble(southLat).putDouble(westLon).putDouble(dLat).putDouble(dLon)
            b.putInt(rows).putInt(cols).putInt(1)
            values.forEach { b.putFloat(it) }
            b.flip()
            return b
        }
    }
}
