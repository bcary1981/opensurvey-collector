// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: GPL-3.0-or-later

package org.opensurvey.platform.gnss

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Destination for every byte received from the receiver. */
interface RawLogSink {
    fun write(bytes: ByteArray, offset: Int, length: Int)
    fun close()
}

/**
 * Writes the raw receiver stream to rotating files, byte for byte.
 *
 * Purpose: support tickets ("my receiver won't fix"), replay tests, and rebuilding a
 * session if the job database is ever damaged. Logging must never take down the link,
 * so IO errors are swallowed and counted.
 */
class RawNmeaLogger(
    private val directory: File,
    private val maxFileBytes: Long = 16L * 1024 * 1024,
    private val maxFiles: Int = 20,
    private val wallClockMillis: () -> Long = System::currentTimeMillis,
) : RawLogSink {

    private var out: OutputStream? = null
    private var written = 0L

    @Volatile var errorCount: Int = 0
        private set

    @Synchronized
    override fun write(bytes: ByteArray, offset: Int, length: Int) {
        try {
            val stream = out?.takeIf { written < maxFileBytes } ?: rotate()
            stream.write(bytes, offset, length)
            stream.flush() // a few KB/s: flushing every chunk is cheap and survives a crash
            written += length
        } catch (_: IOException) {
            errorCount++
            closeQuietly()
        }
    }

    @Synchronized
    override fun close() = closeQuietly()

    /** Current log files, newest last. */
    fun files(): List<File> =
        directory.listFiles { f -> f.name.startsWith(PREFIX) && f.name.endsWith(SUFFIX) }
            ?.sortedBy { it.name }
            .orEmpty()

    private fun rotate(): OutputStream {
        closeQuietly()
        if (!directory.exists() && !directory.mkdirs()) throw IOException("Cannot create $directory")
        val fmt = SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        val file = File(directory, PREFIX + fmt.format(Date(wallClockMillis())) + SUFFIX)
        val stream = BufferedOutputStream(FileOutputStream(file, true), 8192)
        out = stream
        written = file.length()
        prune()
        return stream
    }

    private fun prune() {
        val all = files()
        if (all.size > maxFiles) all.take(all.size - maxFiles).forEach { it.delete() }
    }

    private fun closeQuietly() {
        runCatching { out?.close() }
        out = null
        written = 0
    }

    private companion object {
        const val PREFIX = "raw-"
        const val SUFFIX = ".nmea"
    }
}
