package com.xcloud.tclnative.renderer

import kotlin.math.roundToInt

/** A window or output above QHD can reserve large Surface buffers before the first frame. */
internal object SurfaceMemoryBudget {
    fun applyLimit(width: Int, height: Int, tv: Boolean, constrainedMemory: Boolean = false): Boolean =
        (!tv || constrainedMemory) && width.toLong() * height > 2560L * 1440L

    // Reserve four RGBA QHD buffers above Android's own low-memory threshold.
    fun hasQhdHeadroom(total: Long, available: Long, threshold: Long, lowMemory: Boolean): Boolean =
        !lowMemory && total > 1280L * 1024 * 1024 && threshold > 0 && available <= total &&
            available - threshold >= 4L * 2560 * 1440 * 4

    // A 4K queue and intermediate textures must leave space for the decoder and the rest of the app.
    fun hasUhdHeadroom(total: Long, available: Long, threshold: Long, lowMemory: Boolean): Boolean =
        !lowMemory && total >= 5L * 1024 * 1024 * 1024 && threshold > 0 && available <= total &&
            available - threshold >= 512L * 1024 * 1024

    fun cap(target: VideoViewport, longEdge: Int = 1920, shortEdge: Int = 1080): VideoViewport {
        val scale = minOf(1.0, longEdge.toDouble() / maxOf(target.width, target.height),
            shortEdge.toDouble() / minOf(target.width, target.height))
        if (scale == 1.0) return target
        return VideoViewport((target.width * scale).roundToInt().coerceAtLeast(1),
            (target.height * scale).roundToInt().coerceAtLeast(1))
    }
}
