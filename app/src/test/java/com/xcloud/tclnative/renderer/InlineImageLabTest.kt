package com.xcloud.tclnative.renderer

import com.xcloud.tclnative.settings.*
import org.junit.Assert.*
import org.junit.Test

class InlineImageLabTest {
    @Test fun compactAndMobileUseSupportedDetailWithoutOverridingOtherStages() {
        for (profile in listOf(ImageProfile.CINEMA_BRIGHT, ImageProfile.CINEMA_DARK, ImageProfile.HDR, ImageProfile.FSR)) {
            val config = ImageProfiles.withIntensity(ImageProfiles.apply(PlaybackSettings(), profile), 100)
            val image = config.imageTreatment
            val scale = profile == ImageProfile.FSR
            assertTrue(ImageProfiles.automaticLab(config))
            fun gain(compact: Boolean = true, blocked: Boolean = false, auto: Boolean = true,
                     sharpness: Int = 100, options: ImageTreatmentSettings = image) =
                InlineImageLab.strength(options,auto,compact,scale,sharpness,blocked)
            val peak = when (profile) {
                ImageProfile.HDR -> 42
                ImageProfile.FSR -> 34
                else -> 36
            }
            assertEquals(peak,gain())
            if (scale) assertEquals(peak/2,gain(sharpness=50))
            else assertEquals(peak/2,gain(options=image.copy(toneIntensity=50)))
            assertTrue(gain(false) > gain())
            assertEquals(0, gain(blocked=true))
            assertEquals(0, gain(auto=false))
            assertEquals(0, gain(sharpness=0))
            assertEquals(0, gain(options=image.copy(temporal=25)))
            assertEquals(0, gain(options=image.copy(neural=25)))
            assertEquals(0, gain(options=image.copy(deband=25)))
            if (!scale) {
                assertEquals(0, gain(options=image.copy(toneIntensity=0)))
                assertTrue(gain(options=image.copy(toneIntensity=25)) in 1 until gain())
            }
        }
    }
    @Test fun neutralAndLightStayNeutralAndZeroIntensityKeepsTheCorrectSwitch() {
        val base = PlaybackSettings(imageLab=ImageLabSettings(autoLab=false, autoToneLab=true))
        for (profile in listOf(ImageProfile.ORIGINAL,ImageProfile.LIGHT)) {
            val config = ImageProfiles.apply(base, profile)
            assertFalse(ImageProfiles.supportsAutomaticLab(config))
            assertEquals(0, InlineImageLab.strength(config.imageTreatment,true,true,false,100,false))
        }
        val hdr = ImageProfiles.withIntensity(ImageProfiles.apply(base,ImageProfile.HDR),0)
        assertTrue(ImageProfiles.automaticLab(hdr))
        assertFalse(ImageProfiles.automaticLab(ImageProfiles.apply(hdr,ImageProfile.FSR)))
    }

    @Test fun onlyTheInlineGainCanResumeAfterTwoRecentHealthySamples() {
        val gate = InlineLabRecovery()
        assertFalse(gate.blocked)
        gate.reset(true)
        assertFalse(gate.sample(0, 400))
        assertFalse(gate.sample(5000, -1))
        assertFalse(gate.sample(10000, 400))
        assertFalse(gate.sample(15000, 80))
        assertFalse(gate.sample(20000, 400))
        assertFalse(gate.sample(40000, 400))
        assertFalse(gate.sample(44999, 400))
        assertTrue(gate.blocked)
        assertTrue(gate.sample(45000, 400))
        assertFalse(gate.blocked)
        assertFalse(gate.sample(50000, 400))
        gate.reset(true)
        assertTrue(gate.blocked)
        assertFalse(gate.sample(55000, 400))
        gate.reset(false)
        assertFalse(gate.blocked)
    }
}
