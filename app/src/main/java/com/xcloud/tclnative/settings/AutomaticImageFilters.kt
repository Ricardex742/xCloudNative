package com.xcloud.tclnative.settings

/** Shared by the preview and the renderer. No device queries or preference writes per frame. */
internal data class AutomaticImageFilters(val strength: Int = 0, val nativeSharpness: Int = 0) {
    // The four weights use the same ratios as the fused GLSL finish in LabDetailShader.
    val cleanup get() = strength
    val deband get() = strength * 3 / 5
    val chroma get() = strength / 2
    val antialias get() = strength * 2 / 5

    companion object {
        val OFF = AutomaticImageFilters()

        fun plan(value: PlaybackSettings, policy: DevicePerformancePolicy, tv: Boolean): AutomaticImageFilters {
            if (value.tryDirectOutput || value.videoMode == VideoMode.COMPATIBILITY ||
                value.effectiveImageComparison() == ImageComparison.ORIGINAL) return OFF
            val profile = ImageProfiles.selected(value)
            if (profile == ImageProfile.ORIGINAL || profile.adjustable && ImageProfiles.intensity(value) == 0) return OFF
            val treatment = value.imageTreatment
            val compact = policy.compactVideo || value.imageLab.enabled &&
                value.imageLab.frameGeneration != ExperimentalFrameGeneration.OFF
            val strength = when {
                !value.autoFilters -> 0
                policy.constrainedMemory -> 10
                compact -> 20
                tv -> 30
                else -> 40
            }
            // RCAS/USM and simple sharpening already share a finish. Never supply a second estimate.
            val native = when {
                !value.autoNativeSharpness || !value.nativeUpscaling || value.fsr != FsrMode.OFF ||
                    profile == ImageProfile.LIGHT || treatment.simpleSharpness > 0 -> 0
                policy.constrainedMemory -> 12
                compact -> 18
                tv -> 24
                else -> 32
            }
            return AutomaticImageFilters(strength, native)
        }
    }
}
