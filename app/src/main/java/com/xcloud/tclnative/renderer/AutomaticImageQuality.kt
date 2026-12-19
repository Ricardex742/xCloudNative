package com.xcloud.tclnative.renderer

import com.xcloud.tclnative.webrtc.StreamMetrics

/** Raises local output only after stable EGL submissions. A failed tier stays locked out. */
internal class AutomaticImageQuality {
    enum class Tier { LIGHT, HD, QHD }

    var output = Tier.LIGHT
        private set
    val ceiling get() = available.last()
    var decision = "starting"
        private set

    private var available = listOf(Tier.LIGHT)
    private var limit = Tier.QHD
    private val cadence = ImageCadenceWindow()

    fun reset() {
        output = Tier.LIGHT
        available = listOf(Tier.LIGHT)
        limit = Tier.QHD
        decision = "starting"
        resetCadence()
    }

    fun resetCadence() = cadence.reset()

    /** Advertise a step only if it can produce a larger buffer after all caps. */
    fun selectBuffer(base: VideoViewport?, hd: VideoViewport?, qhd: VideoViewport?, canProbe: Boolean): VideoViewport? {
        fun pixels(value: VideoViewport) = value.width.toLong() * value.height
        setAvailable(buildList {
            add(Tier.LIGHT)
            if (canProbe && hd != null && hd != base) add(Tier.HD)
            if (canProbe && hd != null && qhd != null &&
                pixels(qhd) > 1920L * 1080 && pixels(qhd) > pixels(hd)) add(Tier.QHD)
        })
        return when (output) {
            Tier.LIGHT -> base
            Tier.HD -> hd
            Tier.QHD -> qhd
        }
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
        cadence.sample(now, submitted, metrics, eligible, targetFps)
        if (cadence.slowMs >= 4000 && reduce("local cadence rollback")) return true

        val next = available.getOrNull(available.indexOf(output) + 1) ?: return false
        val requiredMs = when (next) {
            Tier.LIGHT, Tier.HD -> 9_000
            Tier.QHD -> 12_000
        }
        if (cadence.stableMs < requiredMs) return false
        output = next
        decision = "stable local cadence"
        resetCadence()
        return true
    }
}
