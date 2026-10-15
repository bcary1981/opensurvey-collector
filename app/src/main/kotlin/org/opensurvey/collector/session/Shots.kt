// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: GPL-3.0-or-later

package org.opensurvey.collector.session

import android.media.AudioManager
import android.media.ToneGenerator
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.launch
import org.opensurvey.core.survey.MeasureProgress
import org.opensurvey.core.survey.MeasureSession
import org.opensurvey.platform.gnss.ConnectionState
import org.opensurvey.platform.gnss.GnssConnectionManager

object Shots {
    /**
     * Feeds receiver epochs to [session] until it completes or fails, reporting progress as it
     * goes. A receiver dropout ends the shot with a failure instead of leaving it hanging.
     * Cancelling the calling coroutine cancels the shot.
     */
    suspend fun collect(
        manager: GnssConnectionManager,
        session: MeasureSession,
        onProgress: (MeasureProgress.Collecting) -> Unit,
    ): MeasureProgress = coroutineScope {
        var result: MeasureProgress? = null
        val collector = launch {
            manager.epochs
                .transformWhile { e ->
                    val p = session.onEpoch(e)
                    emit(p)
                    p is MeasureProgress.Collecting
                }
                .collect { p -> if (p is MeasureProgress.Collecting) onProgress(p) else result = p }
        }
        val watchdog = launch {
            manager.connection.first { it !is ConnectionState.Connected }
            if (!session.isFinished) {
                session.cancel()
                result = MeasureProgress.Failed("Receiver link lost during the measurement")
                collector.cancel()
            }
        }
        collector.join()
        watchdog.cancel()
        result ?: MeasureProgress.Failed("Measurement cancelled")
    }

    /** The receiver, if it is connected right now. */
    fun connectedManager(): GnssConnectionManager? =
        org.opensurvey.platform.gnss.GnssHub.manager.value?.takeIf { it.connection.value is ConnectionState.Connected }

    /** Short confirmation tone, played only after a commit. */
    suspend fun beep(long: Boolean = false) {
        runCatching {
            val tone = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 90)
            tone.startTone(if (long) ToneGenerator.TONE_PROP_BEEP2 else ToneGenerator.TONE_PROP_ACK, 200)
            delay(400)
            tone.release()
        }
    }
}
