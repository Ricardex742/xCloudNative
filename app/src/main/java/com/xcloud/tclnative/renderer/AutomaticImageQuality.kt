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
    private val cadence = ImageCadenceWindow()

    fun reset() {
        output = Tier.LIGHT
        available = listOf(Tier.LIGHT)
        limit = Tier.UHD
        decision = "starting"
        resetCadence()
    }

    fun resetCadence() = cadence.reset()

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
            Tier.UHD -> 20_000
        }
        if (cadence.stableMs < requiredMs) return false
        output = next
        decision = "stable local cadence"
        resetCadence()
        return true
    }
}
