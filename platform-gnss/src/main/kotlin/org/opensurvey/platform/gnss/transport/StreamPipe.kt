// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: GPL-3.0-or-later

package org.opensurvey.platform.gnss.transport

import java.io.IOException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Turns pushed chunks (BLE notifications, location callbacks) into the blocking reads the
 * connection manager expects. [close] wakes a pending read with -1.
 */
internal class StreamPipe(private val capacity: Int = 4096) {
    private val queue = LinkedBlockingQueue<ByteArray>(capacity)
    @Volatile private var closed = false
    private var pending: ByteArray? = null
    private var pendingOff = 0

    /** Drops the oldest chunk when the reader falls behind: fresh data matters more than old. */
    fun push(bytes: ByteArray) {
        if (closed || bytes.isEmpty()) return
        while (!queue.offer(bytes)) queue.poll()
    }

    @Throws(IOException::class)
    fun read(buffer: ByteArray): Int {
        while (true) {
            pending?.let { p ->
                val n = minOf(buffer.size, p.size - pendingOff)
                System.arraycopy(p, pendingOff, buffer, 0, n)
                pendingOff += n
                if (pendingOff >= p.size) { pending = null; pendingOff = 0 }
                return n
            }
            if (closed) return -1
            val next = try {
                queue.poll(500, TimeUnit.MILLISECONDS)
            } catch (e: InterruptedException) {
                throw IOException("Interrupted", e)
            }
            if (next == null) {
                if (closed) return -1
                return 0
            }
            if (next === END) return -1
            pending = next
            pendingOff = 0
        }
    }

    fun close() {
        closed = true
        queue.clear()
        queue.offer(END)
    }

    private companion object { val END = ByteArray(0) }
}
