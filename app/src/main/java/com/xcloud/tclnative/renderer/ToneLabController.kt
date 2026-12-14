package com.xcloud.tclnative.renderer

import com.xcloud.tclnative.settings.ExperimentalFrameGeneration
import com.xcloud.tclnative.settings.HudProtection
import com.xcloud.tclnative.settings.ImageLabSettings
import com.xcloud.tclnative.settings.ImageSupersampling
import com.xcloud.tclnative.settings.ImageTreatmentSettings
import com.xcloud.tclnative.settings.SdrTone
import com.xcloud.tclnative.webrtc.StreamMetrics

/** Extra work for SDR profiles only. Start with the single-pass HUD mask, then probe one step at a time. */
internal class ToneLabController {
    enum class Tier(val stableMs: Long) {
        COMPACT(0), DETAIL(6_000), RESTORE(9_000), SUPERSAMPLE(16_000)
    }

    data class Capacity(val freeAboveThresholdMiB: Long, val gles3: Boolean) {
        fun ceiling(image: ImageTreatmentSettings, sourcePixels: Long, outputPixels: Long,
                    scaling: Boolean, compact: Boolean, generating: Boolean, limited: Boolean): Tier {
            if (!image.toneActive || limited || compact || generating || sourcePixels <= 0 ||
                sourcePixels > 2560L * 1440 || freeAboveThresholdMiB in 0..63) return Tier.COMPACT
            // Keep the cheap local mask when the existing chain already needs history or feature textures.
            if (image.temporal > 0 || image.neural > 0 || scaling && image.spatial) return Tier.COMPACT
            if (!gles3 || freeAboveThresholdMiB < 128 || sourcePixels > 1920L * 1080 ||
                outputPixels !in 1..(2560L * 1440) || scaling || image.spatial) return Tier.DETAIL
            if (freeAboveThresholdMiB < 384 || outputPixels > 1920L * 1080 ||
                image.simpleSharpness > 0 || image.toneIntensity < 50) return Tier.RESTORE
            return Tier.SUPERSAMPLE
        }
    }

    private val cadence = ImageCadenceWindow()
    private var limit = Tier.SUPERSAMPLE
    var tier = Tier.COMPACT
        private set
    var ceiling = Tier.COMPACT
        private set
    var reason = "starting"
        private set

    fun resetCadence() = cadence.reset()

    fun reset() {
        tier = Tier.COMPACT
        limit = Tier.SUPERSAMPLE
        ceiling = Tier.COMPACT
        reason = "starting"
        resetCadence()
    }

    fun constrain(available: Tier): Boolean {
        val next = minOf(limit, available)
        if (ceiling != next) resetCadence()
        ceiling = next
        if (tier <= ceiling) return false
        tier = ceiling
        reason = "device or filter limit"
        return true
    }

    fun reduce(): Boolean {
        if (tier == Tier.COMPACT) return false
        tier = Tier.entries[tier.ordinal - 1]
        // A tier which lost frames must not be retried each time the lighter one becomes stable.
        limit = tier
        ceiling = tier
        reason = "local cadence rollback"
        resetCadence()
        return true
    }

    fun observe(now: Long, submissions: Long, metrics: StreamMetrics, eligible: Boolean, targetFps: Int): Boolean {
        cadence.sample(now, submissions, metrics, eligible, targetFps)
        if (cadence.slowMs >= 4_000) return reduce()
        if (tier >= ceiling) return false
        val next = Tier.entries[tier.ordinal + 1]
        if (cadence.stableMs < next.stableMs) return false
        tier = next
        reason = "stable local cadence"
        resetCadence()
        return true
    }

    /** Never opt into interpolation, neural processing or change the user's stored values. */
    fun plan(image: ImageTreatmentSettings, saved: ImageLabSettings): ImageLabSettings {
        val restore = tier >= Tier.RESTORE
        // The cinema curve already lifts dark texture. Keep residual sharpening gentler there.
        val strength = if (image.tone == SdrTone.HDR) 36 else 22
        val residual = strength * image.toneIntensity * (200 - image.simpleSharpness) / 20_000
        return saved.copy(
            enabled = restore || saved.enabled,
            restoration = if (restore) residual.coerceAtLeast(1) else 0,
            protection = HudProtection.AUTO,
            supersampling = if (tier == Tier.SUPERSAMPLE) ImageSupersampling.X125 else ImageSupersampling.OFF,
            neural = false,
            frameGeneration = if (saved.enabled) saved.frameGeneration else ExperimentalFrameGeneration.OFF
        )
    }
}
