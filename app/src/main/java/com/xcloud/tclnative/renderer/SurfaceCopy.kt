package com.xcloud.tclnative.renderer

import android.graphics.Bitmap
import android.view.PixelCopy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/** PixelCopy keeps writing after cancellation. Only the platform callback can release that bitmap. */
internal suspend fun awaitSurfaceCopy(
    destination: Bitmap,
    request: (PixelCopy.OnPixelCopyFinishedListener) -> Unit
): Bitmap {
    val result = CompletableDeferred<Int>()
    try {
        request { result.complete(it) }
    } catch (error: Exception) {
        destination.recycle()
        throw error
    }
    try {
        val status = withTimeoutOrNull(2_000L) { result.await() } ?: error("CAPTURE_TIMEOUT")
        check(status == PixelCopy.SUCCESS) { "CAPTURE_SURFACE/$status" }
        return destination
    } catch (error: Exception) {
        // Runs immediately if the copy already finished. Never hold up Activity teardown.
        result.invokeOnCompletion { destination.recycle() }
        throw error
    }
}
