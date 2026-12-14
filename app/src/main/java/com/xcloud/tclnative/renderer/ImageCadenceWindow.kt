package com.xcloud.tclnative.renderer

import com.xcloud.tclnative.webrtc.StreamMetrics

/** EGL submissions relative to inbound video. This measures sustained local throughput, not GPU time. */
internal class ImageCadenceWindow {
    private var previousAt: Long? = null
    private var previousFrames = 0L
    var stableMs = 0L
        private set
    var slowMs = 0L
        private set

    fun reset() {
        previousAt = null
        stableMs = 0
        slowMs = 0
    }

    fun sample(now: Long, submitted: Long, metrics: StreamMetrics, eligible: Boolean, targetFps: Int) {
        val interval = metrics.intervalSeconds
        if (!eligible || interval == null || interval !in 0.5..2.5 ||
            (metrics.receivedVideoBytes ?: 0) <= 0 || metrics.packetLossPercent?.let { it in 0.0..0.5 } != true) {
            reset()
            return
        }
        val sourceFps = metrics.inboundFrameRate(interval)
        if (sourceFps == null || !sourceFps.isFinite() || sourceFps < 24.0) {
            reset()
            return
        }
        val elapsed = previousAt?.let { now - it }
        val frames = submitted - previousFrames
        previousAt = now
        previousFrames = submitted
        if (elapsed == null || elapsed !in 500L..2500L || frames < 0) {
            stableMs = 0
            slowMs = 0
            return
        }
        val expected = minOf(sourceFps, targetFps.toDouble())
        val ratio = (frames * 1000.0 / elapsed) / expected
        val decodeHasHeadroom = metrics.decodeMs?.let { it >= 0 && it * sourceFps < 850.0 } ?: true
        stableMs = if (ratio >= 0.96 && decodeHasHeadroom) stableMs + elapsed else 0L
        slowMs = if (ratio < 0.94) slowMs + elapsed else 0L
    }
}
