package com.xcloud.tclnative

import com.xcloud.tclnative.settings.*
import org.junit.Assert.*
import org.junit.Test

class AutomaticImageFiltersTest {
    private val bright = ImageProfiles.apply(PlaybackSettings(imageLab=ImageLabSettings()), ImageProfile.CINEMA_BRIGHT)
    private val full = DevicePerformancePolicy(false)
    private fun plan(value: PlaybackSettings) = AutomaticImageFilters.plan(value, full, true)

    @Test fun scalesByDeviceWithoutOverwritingTheProfile() {
        val plans = listOf(
            AutomaticImageFilters.plan(bright, DevicePerformancePolicy(true), true),
            AutomaticImageFilters.plan(bright, DevicePerformancePolicy(false, true), true),
            plan(bright), AutomaticImageFilters.plan(bright, full, false))
        assertTrue(plans.zipWithNext().all { (a,b) -> a.strength < b.strength && a.nativeSharpness < b.nativeSharpness })
        assertTrue(plans.all { it.deband > 0 && it.chroma > 0 && it.cleanup > 0 && it.antialias > 0 })
        assertEquals(0, bright.sharpness)
        assertFalse(bright.imageTreatment.hasAdditionalFilters)
        assertEquals(ImageProfile.CINEMA_BRIGHT, ImageProfiles.selected(bright))
    }

    @Test fun neverStacksSharpeningOrForcesAnExtraTemporalStage() {
        for (profile in ImageProfile.entries.filter { it.adjustable }) {
            val preset = ImageProfiles.apply(bright, profile)
            val manual = preset.copy(imageTreatment=preset.imageTreatment.copy(simpleSharpness=100))
            assertTrue(plan(manual).strength > 0)
            assertEquals(0, plan(manual).nativeSharpness)
            if (profile.tone == SdrTone.OFF) assertEquals(0, plan(preset).nativeSharpness)
            assertEquals(AutomaticImageFilters.OFF, plan(ImageProfiles.withIntensity(preset, 0)))
            assertFalse(ImageProfiles.forRendering(manual).imageTreatment.hasAdditionalFilters)
        }
        assertEquals(0, plan(bright.copy(autoNativeSharpness=false)).nativeSharpness)
        assertEquals(0, plan(bright.copy(nativeUpscaling=false)).nativeSharpness)
    }

    @Test fun bypassAndManualChoicesRemainReversible() {
        for (neutral in listOf(PlaybackSettings(), ImageProfiles.apply(bright, ImageProfile.ORIGINAL),
            bright.copy(tryDirectOutput=true), bright.copy(videoMode=VideoMode.COMPATIBILITY),
            bright.copy(imageComparison=ImageComparison.ORIGINAL))) {
            assertEquals(AutomaticImageFilters.OFF, plan(neutral))
        }
        val manual = bright.copy(imageTreatment=bright.imageTreatment.copy(temporal=50, neural=75, cleanup=25),
            autoFilters=false, autoNativeSharpness=false)
        assertEquals(AutomaticImageFilters.OFF, plan(manual))
        val temporary = manual.copy(autoFilters=true)
        assertTrue(plan(temporary).strength > 0)
        assertFalse(ImageProfiles.forRendering(temporary).imageTreatment.hasAdditionalFilters)
        assertEquals(manual, ImageProfiles.forRendering(temporary.copy(autoFilters=false)))
    }
}
