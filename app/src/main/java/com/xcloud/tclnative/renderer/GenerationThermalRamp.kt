package com.xcloud.tclnative.renderer

import android.os.PowerManager

/** UI-thread only. Reduce extra slots progressively, never the original video cadence. */
internal class GenerationThermalRamp {
    private var lastStatus: Int? = null
    private var since = 0L
    private var lastAt = -1L
    private var step = 0
    val limited get() = step > 0

    fun reset() {
        lastStatus = null
        lastAt = -1
        step = 0
    }

    fun apply(target: GenerationTarget, maximum: Int, status: Int?, enabled: Boolean, now: Long): GenerationTarget {
        if (!enabled || status == null) {
            reset()
            return target
        }
        // Do not count a sleeping activity (or an old transport) as sustained cooling.
        if (status != lastStatus || lastAt < 0 || now - lastAt !in 0..5_000L) since = now
        lastStatus = status
        lastAt = now
        val elapsed = now - since
        when {
            status >= PowerManager.THERMAL_STATUS_SEVERE -> step = 2
            status == PowerManager.THERMAL_STATUS_MODERATE -> step =
                if (elapsed >= 10_000 || step == 2) 2 else 1
            status == PowerManager.THERMAL_STATUS_LIGHT && elapsed >= 8_000 -> step = 1
            status == PowerManager.THERMAL_STATUS_NONE && step > 0 && elapsed >= 12_000 -> {
                step--
                since = now
            }
        }
        if (target.pause != null || !limited || target.fps <= 60) return target
        val divisor = if (step == 1) 2 else 4
        val cap = 60 + ((maximum - 60).coerceAtLeast(0) + divisor - 1) / divisor
        return if (target.fps > cap) GenerationTarget(cap) else target
    }
}
