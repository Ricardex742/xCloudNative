package com.xcloud.tclnative.renderer

import com.xcloud.tclnative.webrtc.StreamMetrics

/** Local presentation only. Keep the session ceiling across profile edits and Surface recreation. */
internal class TvAutoOutput {
    private val cadence = ImageCadenceWindow()
    private var ceiling = 2160
    private var memoryLimit = 1080
    private var allocated = 0
    private var recoverTo = 0
    private var spare = 0
    private var resumeSince: Long? = null
    private var attempts1440 = 0
    private var attempts2160 = 0
    var canRecover = false
        private set
    val mayProbe get() = ceiling > 1080
    var active: VideoViewport? = null
        private set
    var reason = "initial"
        private set

    fun forgetReserve() {
        spare = 0
        resumeSince = null
    }

    fun memory(total: Long, available: Long, threshold: Long, low: Boolean): Boolean {
        // Four Surface buffers, plus room for the source-size finish and a spare.
        // A Surface already in use is accounted for by Android's free-memory reading.
        val free = available - threshold
        val current = allocated
        val unsafe = low || threshold <= 0 || available !in threshold..total || total <= 1280L * 1024 * 1024
        spare = when {
            unsafe -> 1080
            free >= 4L * (4L * 3840 * 2160 + 2L * 1920 * 1080) -> 2160
            free >= 4L * (4L * 2560 * 1440 + 2L * 1920 * 1080) -> 1440
            else -> 1080
        }
        memoryLimit = when {
            unsafe -> 1080
            current > 1080 -> if (free >= 32L * 1024 * 1024) current else 1080
            else -> spare
        }
        if (spare <= ceiling) resumeSince = null
        return current > memoryLimit && lower("memory", true)
    }

    fun choose(enabled: Boolean, panelWidth: Int, panelHeight: Int, hz: Float,
               viewport: VideoViewport, sourceWidth: Int, sourceHeight: Int,
               limit: SurfaceOutputLimit): VideoViewport? {
        val candidate = when {
            !enabled || hz < 59f || !hz.isFinite() || viewport.width <= 0 ||
                viewport.width * 9 != viewport.height * 16 || sourceWidth !in 1..1920 ||
                sourceHeight !in 1..1080 || sourceWidth * 9 != sourceHeight * 16 -> null
            panelWidth >= 3840 && panelHeight >= 2160 -> VideoViewport(3840, 2160)
            panelWidth >= 2560 && panelHeight >= 1440 -> VideoViewport(2560, 1440)
            else -> null
        }
        val panel = candidate?.let(limit::limit)
        val supported = panel?.height ?: 0
        val top = minOf(ceiling, memoryLimit, supported)
        val next = when {
            top >= 2160 -> panel
            top >= 1440 -> VideoViewport(2560, 1440)
            else -> null
        }
        val permitted = minOf(recoverTo, supported) > ceiling
        if (active != next || canRecover != permitted) resetCadence()
        canRecover = permitted
        active = next
        allocated = next?.height ?: 0
        return next
    }

    fun lower(cause: String, toSource: Boolean = false): Boolean {
        // Failure, heat and memory limits are terminal for this surface.
        recoverTo = 0
        canRecover = false
        return demote(cause, toSource)
    }

    private fun demote(cause: String, toSource: Boolean): Boolean {
        val height = active?.height ?: return false
        ceiling = if (toSource || height <= 1440) 1080 else 1440
        reason = cause
        spare = 0
        resetCadence()
        return true
    }

    fun resetCadence() {
        cadence.reset()
        resumeSince = null
    }

    fun observe(now: Long, frames: Long, metrics: StreamMetrics, eligible: Boolean, fps: Int): Boolean {
        if (active == null && !canRecover) return false
        cadence.sample(now, frames, metrics, eligible, fps, minimumRatio = .975)
        if (active != null && (cadence.severeMs >= 900 || cadence.slowMs >= 1900)) {
            recoverTo = maxOf(recoverTo, allocated)
            return demote("local cadence", false)
        }
        // Climb one step at a time. Only a sustained run of full-rate local
        // submissions, good network and fresh allocation headroom can qualify.
        val next = if (ceiling == 1080) 1440 else 2160
        val attempts = if (next == 1440) attempts1440 else attempts2160
        if (!canRecover || attempts >= 2 || spare < next || cadence.fullRateMs == 0L ||
            cadence.slowMs != 0L || metrics.decodeMs?.let { it in 0.0..11.0 } != true ||
            metrics.packetLossPercent != 0.0) {
            resumeSince = null
            return false
        }
        val start = resumeSince ?: now.also { resumeSince = it }
        if (now - start < (if (attempts == 0) 20_000L else 60_000L)) return false
        if (next == 1440) attempts1440++ else attempts2160++
        ceiling = next
        memoryLimit = next
        spare = 0
        reason = "cadence recovered to $next"
        resetCadence()
        return true
    }
}
