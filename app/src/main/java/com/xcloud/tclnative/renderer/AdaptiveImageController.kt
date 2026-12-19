package com.xcloud.tclnative.renderer

import com.xcloud.tclnative.settings.ImageSupersampling
import com.xcloud.tclnative.webrtc.StreamMetrics

/** Probe optional passes only after sustained local delivery. No preference writes or per-frame queries. */
internal class AdaptiveImageController {
    data class Plan(val temporal: Int = 0, val neural: Int = 0, val detail: Int = 0,
                    val restoration: Int = 0, val scale: ImageSupersampling = ImageSupersampling.OFF)
    data class Options(val filters: Boolean, val detail: Boolean, val lab: Boolean)
    private val cadence = ImageCadenceWindow()
    var level = 0
        private set
    private var accepted = 3
    private var uncertain = 0

    fun reset() {
        accepted = 3
        pause()
    }

    fun pause() {
        level = 0
        uncertain = 0
        cadence.reset()
    }

    fun observe(now: Long, submissions: Long, metrics: StreamMetrics, ceiling: Int, fps: Int): Boolean {
        val before = level
        val limit = minOf(accepted, ceiling)
        if (limit == 0) pause()
        else if (level > limit) {
            level = limit
            cadence.reset()
        } else {
            cadence.sample(now, submissions, metrics, true, fps)
            uncertain = if (cadence.stableMs == 0L && cadence.slowMs == 0L) uncertain + 1 else 0
            if (level > 0 && cadence.slowMs >= 1_500) {
                // Only measured local drops blacklist a tier for this session.
                level--
                accepted = level
                cadence.reset()
            } else if (uncertain >= 3) pause()
            else if (level < limit && cadence.stableMs >= (level + 1) * 6_000L) {
                level++
                cadence.reset()
            }
        }
        return level != before
    }

    companion object {
        val OFF = Plan()
        fun ceiling(capacity: ToneLabController.Capacity, input: Long, output: Long, blocked: Boolean): Int = when {
            blocked || !capacity.gles3 || input !in 1..1920L*1080 || output !in 1..2560L*1440 -> 0
            capacity.freeAboveThresholdMiB < 192 -> 0
            capacity.freeAboveThresholdMiB < 384 || output > 1920L*1080 -> 1
            capacity.freeAboveThresholdMiB < 768 -> 2
            else -> 3
        }

        fun plan(options: Options, tier: Int, input: Long, output: Long, tone: Boolean,
                 resolving: Boolean, scaling: Boolean): Plan {
            if (tier <= 0) return OFF
            val small = input <= 1280L * 720
            // Use one reconstruction path. The existing tone lab owns restoration and scale for SDR.
            val detail = if (options.detail && scaling) tier * 25 else 0
            val neural = options.filters && small && tier >= 2 && !resolving && detail == 0 && !tone
            val supersample = options.lab && !tone && !scaling && !neural && output <= 1920L*1080 && tier >= 2
            val temporal = options.filters && !resolving && !neural && !supersample && !tone && output <= input
            return Plan(
                temporal = if (!temporal) 0 else if (tier >= 2) 50 else 25,
                neural = if (neural) (tier - 1) * 25 else 0,
                detail = detail,
                restoration = if (!options.lab || tone || neural || detail > 0) 0 else when (tier) {
                    1 -> 15
                    2 -> 35
                    else -> 50
                },
                scale = when {
                    !supersample -> ImageSupersampling.OFF
                    tier == 3 && small -> ImageSupersampling.X150
                    else -> ImageSupersampling.X125
                }
            )
        }
    }
}
