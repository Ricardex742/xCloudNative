package com.xcloud.tclnative.renderer

import com.xcloud.tclnative.webrtc.StreamMetrics

/** Raises local output only after stable EGL submissions. A failed tier stays locked out. */
internal class AutomaticImageQuality {
    enum class Tier { LIGHT, HD, QHD, UHD }

    var output = Tier.LIGHT
        private set
    val ceiling get() = available.last()
    var decision = "starting"
        private set

    private var available = listOf(Tier.LIGHT)
    private var limit = Tier.UHD
    private var previousAt: Long? = null
    private var previousFrames = 0L
    private var stableMs = 0L
    private var slowMs = 0L

    fun reset() {
        output = Tier.LIGHT
        available = listOf(Tier.LIGHT)
        limit = Tier.UHD
        decision = "starting"
        resetCadence()
    }

    fun resetCadence() {
        previousAt = null
        stableMs = 0
        slowMs = 0
    }

    fun setAvailable(supported: List<Tier>) {
        // LIGHT is always present. When a buffer cannot get larger, there is no tier to test.
        available = supported.filter { it <= limit }
        if (output !in available) {
            output = available.last { it < output }
            decision = "device limit"
            resetCadence()
        }
    }

    fun reduce(reason: String, toBase: Boolean = false): Boolean {
        val index = available.indexOf(output)
        if (index <= 0) return false
        limit = available[if (toBase) 0 else index - 1]
        setAvailable(available)
        decision = reason
        return true
    }

    fun observe(now: Long, submitted: Long, metrics: StreamMetrics, eligible: Boolean, targetFps: Int): Boolean {
        val interval = metrics.intervalSeconds
        if (!eligible || interval == null || interval !in 0.5..2.5 ||
            (metrics.receivedVideoBytes ?: 0) <= 0 || metrics.packetLossPercent?.let { it in 0.0..0.5 } != true) {
            resetCadence()
            return false
        }
        val sourceFps = metrics.inboundFrameRate(interval)
        if (sourceFps == null || !sourceFps.isFinite() || sourceFps < 24.0) {
            resetCadence()
            return false
        }
        val elapsed = previousAt?.let { now - it }
        val frames = submitted - previousFrames
        previousAt = now
        previousFrames = submitted
        if (elapsed == null || elapsed !in 500L..2500L || frames < 0) {
            stableMs = 0
            slowMs = 0
            return false
        }
        val expected = minOf(sourceFps, targetFps.toDouble())
        val ratio = (frames * 1000.0 / elapsed) / expected
        val decodeHasHeadroom = metrics.decodeMs?.let { it >= 0 && it * sourceFps < 850.0 } ?: true
        stableMs = if (ratio >= 0.96 && decodeHasHeadroom) stableMs + elapsed else 0L
        slowMs = if (ratio < 0.94) slowMs + elapsed else 0L
        if (slowMs >= 4000 && reduce("local cadence rollback")) return true

        val next = available.getOrNull(available.indexOf(output) + 1) ?: return false
        val requiredMs = when (next) {
            Tier.LIGHT, Tier.HD -> 9_000
            Tier.QHD -> 12_000
            Tier.UHD -> 20_000
        }
        if (stableMs < requiredMs) return false
        output = next
        decision = "stable local cadence"
        resetCadence()
        return true
    }
}
