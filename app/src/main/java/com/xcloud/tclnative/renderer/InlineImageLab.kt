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
            return (if (compact) 12 else 18) * sharpness.coerceAtMost(100) / 100
        }
        if (!image.toneActive || image.sharpening != ImageSharpening.LEGACY ||
            maxOf(image.simpleSharpness, sharpness) <= 0) return 0
        val full = if (image.tone == SdrTone.HDR) 20 else 16
        val weight = if (compact) full * 3 / 4 else full
        return weight * image.toneIntensity / 100
    }
}
