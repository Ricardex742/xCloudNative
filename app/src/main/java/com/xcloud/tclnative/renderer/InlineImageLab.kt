package com.xcloud.tclnative.renderer

import com.xcloud.tclnative.settings.ImageSharpening
import com.xcloud.tclnative.settings.ImageTreatmentSettings
import com.xcloud.tclnative.settings.SdrTone

/** Gain on supported luma detail in the existing finish. No intermediate target or history. */
internal object InlineImageLab {
    fun strength(image: ImageTreatmentSettings, automatic: Boolean, compact: Boolean,
                 scaling: Boolean, sharpness: Int, blocked: Boolean): Int {
        if (!automatic || blocked || image.hasAdditionalFilters) return 0
        if (scaling) {
            if (image.sharpening != ImageSharpening.RCAS_LUMA || sharpness <= 0) return 0
            return (if (compact) 34 else 40) * sharpness.coerceAtMost(100) / 100
        }
        if (!image.toneActive || image.sharpening != ImageSharpening.LEGACY ||
            maxOf(image.simpleSharpness, sharpness) <= 0) return 0
        // Relative gain on supported detail, not a share of GPU time. The
        // same taps reject isolated spikes, shallow codec steps and hard edges.
        val weight = when (image.tone) {
            SdrTone.HDR -> if (compact) 42 else 48
            else -> if (compact) 36 else 42
        }
        return weight * image.toneIntensity / 100
    }
}

/** A healthy pair of existing memory samples can restore just the inline gain. */
internal class InlineLabRecovery {
    var blocked = false
        private set
    private var healthyAt: Long? = null

    fun reset(pressure: Boolean) {
        blocked = pressure
        healthyAt = null
    }

    fun sample(nowMs: Long, headroomMiB: Long): Boolean {
        if (!blocked) return false
        val first = healthyAt
        when {
            headroomMiB < 128 -> healthyAt = null
            first == null || nowMs < first || nowMs - first > 15_000 -> healthyAt = nowMs
            nowMs - first >= 5_000 -> {
                reset(false)
                return true
            }
        }
        return false
    }
}
