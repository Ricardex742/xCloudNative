package com.xcloud.tclnative.renderer

import com.xcloud.tclnative.webrtc.StreamMetrics

/** Optional, per-session output reconstruction. Never change the selected scale or profile. */
internal class TemporalUpscaleController {
    private val cadence = ImageCadenceWindow()
    private var refused = false
    private var uncertain = 0
    var active = false
        private set

    fun reset() {
        refused = false
        pause()
    }

    fun pause() {
        active = false
        uncertain = 0
        cadence.reset()
    }

    fun observe(now: Long, submissions: Long, metrics: StreamMetrics, eligible: Boolean, targetFps: Int) {
        if (!eligible || refused) {
            pause()
            return
        }
        cadence.sample(now, submissions, metrics, true, targetFps)
        // Missing samples cannot demonstrate headroom. Require a new stable
        // window after a stall or network loss, without blaming the GPU.
        uncertain = if (active && cadence.stableMs==0L && cadence.slowMs==0L) uncertain+1 else 0
        if (uncertain >= 3) {
            pause()
        } else if (active && cadence.slowMs >= 1_500) {
            // Roll back before the normal image/scale controllers and do not oscillate.
            refused = true
            pause()
        } else if (!active && cadence.stableMs >= 8_000) {
            active = true
        }
    }

    companion object {
        fun supported(capacity: ToneLabController.Capacity, compact: Boolean, limited: Boolean,
                      generating: Boolean, input: Long, output: Long, restoring: Boolean,
                      scaling: Boolean): Boolean =
            !compact && !limited && !generating && capacity.gles3 && capacity.freeAboveThresholdMiB >= 384 &&
                input in 1L..(1920L*1080) && output in input..(2560L*1440) &&
                (restoring || scaling && output > input)
    }
}
