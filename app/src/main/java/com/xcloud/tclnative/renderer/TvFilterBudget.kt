package com.xcloud.tclnative.renderer

import com.xcloud.tclnative.webrtc.StreamMetrics

/** Only the local video Surface changes. Never resize the stream, Android layout or controls. */
internal class TvFilterBudget {
    private val cadence = ImageCadenceWindow()
    private var rejected = false
    var shortEdge: Int? = null
        private set

    fun resetCadence() = cadence.reset()

    fun reset() {
        shortEdge = null
        rejected = false
        resetCadence()
    }

    fun rejectSize() {
        reset()
        rejected = true
    }

    fun cap(viewport: VideoViewport): VideoViewport {
        val edge = shortEdge ?: return viewport
        return SurfaceMemoryBudget.cap(viewport, edge * 16 / 9, edge)
    }

    fun observe(now: Long, submitted: Long, metrics: StreamMetrics, targetFps: Int,
                eligible: Boolean, width: Int, height: Int): Boolean {
        // A 30 fps source and a 30 fps presentation limit must both remain valid at 30.
        val edge = minOf(width, height)
        val next = when {
            edge > 1080 -> 1080
            edge > 900 -> 900
            edge > 810 -> 810
            edge > 720 -> 720
            else -> 0
        }
        val ready = eligible && !rejected && next > 0 && next < (shortEdge ?: Int.MAX_VALUE)
        cadence.sample(now, submitted, metrics, ready && submitted > 0, targetFps)
        if (cadence.slowMs < 4_000) return false
        // Keep the highest sustainable size. Do not probe a failed tier again for this profile.
        shortEdge = next
        resetCadence()
        return true
    }
}
