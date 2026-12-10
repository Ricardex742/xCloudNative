package com.xcloud.tclnative.webrtc

internal class LiveResolutionAttempt(
    val resolution: StreamResolution,
    private val sentAtMs: Long,
    private val previouslyReceived: Pair<Int, Int>?,
    val renegotiated: Boolean = false
) {
    enum class Result { WAITING, RECEIVED, SIZE_ALREADY_MATCHED, DIFFERENT_SIZE, NO_VIDEO_SAMPLE }

    private var confirmed = false

    fun observe(metrics: StreamMetrics?) {
        if ((metrics?.decodedFrames ?: 0L) <= 0L) return
        if (matches(metrics?.width, metrics?.height)) confirmed = true
    }

    fun result(nowMs: Long, metrics: StreamMetrics?): Result = when {
        confirmed && matches(metrics?.width, metrics?.height) -> {
            if (matches(previouslyReceived?.first, previouslyReceived?.second)) Result.SIZE_ALREADY_MATCHED
            else Result.RECEIVED
        }
        confirmed && metrics?.width != null && metrics.height != null -> Result.DIFFERENT_SIZE
        nowMs - sentAtMs < 15_000L -> Result.WAITING
        metrics?.width != null && metrics.height != null -> Result.DIFFERENT_SIZE
        else -> Result.NO_VIDEO_SAMPLE
    }

    private fun matches(width: Int?, height: Int?) = width == resolution.width && height == resolution.height
}
