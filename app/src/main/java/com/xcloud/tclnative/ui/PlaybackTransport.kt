package com.xcloud.tclnative.ui

import com.xcloud.tclnative.diagnostics.RenderFailureException
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull

/** Signals shared by the renderer and peer for a single WebRTC connection. */
internal class PlaybackTransport(val epoch: Int) {
    val firstFrame = CompletableDeferred<Unit>()
    val failure = CompletableDeferred<Exception>()

    // Track arrival is a child coroutine. A renderer exception there would otherwise cancel
    // the entire owner, including the Xbox session that a reconnect can reuse.
    suspend fun attachVideo(current: () -> Boolean, attach: suspend () -> Unit) {
        if (!current()) return
        try {
            attach()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (current()) failure.complete(RenderFailureException(error))
        }
    }

    suspend fun awaitFirstFrame(timeoutMs: Long = 20_000) {
        val opening = epoch == 0
        withTimeoutOrNull(timeoutMs) {
            select<Unit> {
                // At startup the frame already activated playback. On reload, a known failure
                // must prevent the replacement connection from becoming active.
                if (opening) firstFrame.onAwait { }
                failure.onAwait { throw it }
                if (!opening) firstFrame.onAwait { }
            }
        } ?: throw IOException(if (opening) {
            "VIDEO: transporte conectado, mas nenhum quadro foi renderizado em ${timeoutMs / 1000}s."
        } else {
            "RECONNECT_FRAME_TIMEOUT: nenhum quadro na transmissão recarregada"
        })
    }
}
