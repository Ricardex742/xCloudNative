package com.xcloud.tclnative.renderer

import com.xcloud.tclnative.webrtc.StreamMetrics

/** Local presentation only. Keep the session ceiling across profile edits and Surface recreation. */
internal class TvAutoOutput {
    private val cadence = ImageCadenceWindow()
    private var ceiling = 2160
    private var memoryLimit = 1080
    private var allocated = 0
    val mayProbe get() = ceiling > 1080
    var active: VideoViewport? = null
        private set
    var reason = "initial"
        private set

    fun memory(total: Long, available: Long, threshold: Long, low: Boolean): Boolean {
        // Four Surface buffers, plus room for the source-size finish and a spare.
        // A Surface already in use is accounted for by Android's free-memory reading.
        val free = available - threshold
        val current = allocated
        val limit = when {
            low || threshold <= 0 || available !in threshold..total || total <= 1280L * 1024 * 1024 -> 1080
            current > 1080 -> if (free >= 32L * 1024 * 1024) current else 1080
            free >= 4L * (4L * 3840 * 2160 + 2L * 1920 * 1080) -> 2160
            free >= 4L * (4L * 2560 * 1440 + 2L * 1920 * 1080) -> 1440
            else -> 1080
        }
        memoryLimit = limit
        return current > limit && lower("memory", true)
    }

    fun choose(enabled: Boolean, panelWidth: Int, panelHeight: Int, hz: Float,
               viewport: VideoViewport, sourceWidth: Int, sourceHeight: Int,
               limit: SurfaceOutputLimit): VideoViewport? {
        val top = minOf(ceiling, memoryLimit)
        val candidate = when {
            !enabled || hz < 59f || !hz.isFinite() || viewport.width <= 0 ||
                viewport.width * 9 != viewport.height * 16 || sourceWidth !in 1..1920 ||
                sourceHeight !in 1..1080 || sourceWidth * 9 != sourceHeight * 16 -> null
            top >= 2160 && panelWidth >= 3840 && panelHeight >= 2160 -> VideoViewport(3840, 2160)
            top >= 1440 && panelWidth >= 2560 && panelHeight >= 1440 -> VideoViewport(2560, 1440)
            else -> null
        }
        val next = candidate?.let(limit::limit)?.takeIf { it.height > 1080 }
        if (active != next) cadence.reset()
        active = next
        allocated = next?.height ?: 0
        return next
    }

    fun lower(cause: String, toSource: Boolean = false): Boolean {
        val height = active?.height ?: return false
        ceiling = if (toSource || height <= 1440) 1080 else 1440
        reason = cause
        cadence.reset()
        return true
    }

    fun resetCadence() = cadence.reset()

    fun observe(now: Long, frames: Long, metrics: StreamMetrics, eligible: Boolean, fps: Int): Boolean {
        if (active == null) return false
        cadence.sample(now, frames, metrics, eligible, fps, minimumRatio = .975)
        // One severe stall or two consecutive seconds of smaller misses.
        return (cadence.severeMs >= 900 || cadence.slowMs >= 1900) && lower("local cadence")
    }
}
