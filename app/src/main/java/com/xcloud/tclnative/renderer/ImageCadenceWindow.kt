package com.xcloud.tclnative.renderer

import com.xcloud.tclnative.webrtc.StreamMetrics

/** EGL submissions relative to inbound video. This measures sustained local throughput, not GPU time. */
internal class ImageCadenceWindow {
    private var previousAt: Long? = null
    private var previousFrames = 0L
    var stableMs = 0L
        private set
    var fullRateMs = 0L
        private set
    var severeMs = 0L
        private set
    var slowMs = 0L
        private set

    fun reset() {
        previousAt = null
        fullRateMs = 0
        stableMs = 0
        severeMs = 0
        slowMs = 0
    }

    fun sample(now: Long, submitted: Long, metrics: StreamMetrics, eligible: Boolean, targetFps: Int, minimumRatio: Double = .94) {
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
            fullRateMs = 0
            stableMs = 0
            severeMs = 0
            slowMs = 0
            return
        }
        // Some WebRTC paths report received == decoded even with sustained frame drops.
        // Only infer a 60 Hz source when the independent drop counter closes the gap,
        // the network is quiet and decode has headroom. Never add drops to received.
        val decoded = metrics.decodedFrames
        val dropped = metrics.droppedFrames
        val expected = if (targetFps >= 60 && decoded != null && decoded == metrics.receivedFrames &&
            dropped != null && dropped > 0 && sourceFps < 56.0 &&
            metrics.jitterMs?.let { it in 0.0..12.0 } == true &&
            metrics.decodeMs?.let { it in 0.0..14.0 } == true &&
            (sourceFps + dropped / interval) in 55.0..65.0) {
            60.0
        } else minOf(sourceFps, targetFps.toDouble())
        val ratio = (frames * 1000.0 / elapsed) / expected
        val decodeHasHeadroom = metrics.decodeMs?.let { it >= 0 && it * sourceFps < 850.0 } ?: true
        stableMs = if (ratio >= 0.96 && decodeHasHeadroom) stableMs + elapsed else 0L
        // A stable 30 fps game or a 60 fps decoder with a slow EGL queue
        // cannot establish enough margin to resume the full TV filter.
        fullRateMs = if (targetFps == 60 && sourceFps >= 58.0 && frames * 1000 >= elapsed * 58 &&
            ratio >= .96 && decodeHasHeadroom && metrics.decodeMs != null &&
            metrics.jitterMs?.let { it in 0.0..12.0 } == true && (dropped ?: 0L) == 0L)
            fullRateMs + elapsed else 0L
        severeMs = if (ratio < .78) severeMs + elapsed else 0L
        slowMs = if (ratio < minimumRatio) slowMs + elapsed else 0L
    }
}
