package com.xcloud.tclnative

import com.xcloud.tclnative.settings.*
import com.xcloud.tclnative.webrtc.StreamResolution
import org.junit.Assert.*
import org.junit.Test

class ImageProfilesTest {
    @Test fun transientComparisonRestoresEverySavedModeIncludingLegacyAndSplit() {
        for (global in ImageComparison.entries) for (legacy in ImageComparison.entries) for (enabled in listOf(false, true)) {
            val settings = PlaybackSettings(imageComparison = global, imageLab = ImageLabSettings(
                enabled = enabled, comparison = legacy, frameGeneration = ExperimentalFrameGeneration.AUTO))
            val saved = settings.effectiveImageComparison()
            val temporary = settings.nextComparisonPreview(null)
            val target = if (saved == ImageComparison.ORIGINAL) ImageComparison.PROCESSED else ImageComparison.ORIGINAL
            assertEquals(target, temporary)
            assertNull(settings.nextComparisonPreview(temporary))
            assertEquals(saved, settings.effectiveImageComparison())
            for (mode in ImageComparison.entries) {
                val changed = settings.withImageComparison(mode)
                assertEquals(mode, changed.effectiveImageComparison())
                assertEquals(settings.imageLab.copy(comparison = ImageComparison.PROCESSED), changed.imageLab)
                assertEquals(changed, changed.withImageComparison(mode))
            }
        }
    }

    @Test fun changingPresetsCannotReviveADormantSplitWhenReopeningTheLab() {
        val old = PlaybackSettings(imageLab = ImageLabSettings(enabled = true, comparison = ImageComparison.SPLIT))
        for (profile in ImageProfile.entries - ImageProfile.CUSTOM) {
            val applied = ImageProfiles.apply(old, profile)
            assertEquals(ImageComparison.PROCESSED,
                applied.copy(imageLab = applied.imageLab.copy(enabled = true)).effectiveImageComparison())
        }
    }

    @Test fun legacyCinemaKeepsItsShadowLiftAndIntensityWhileSwitchingRoomModes() {
        assertEquals(SdrTone.CINEMA_BRIGHT, SdrTone.fromStored("CINEMA"))
        assertEquals(SdrTone.OFF, SdrTone.fromStored("invalid"))
        for (tone in SdrTone.entries) assertEquals(tone, SdrTone.fromStored(tone.name))
        val bright = PlaybackSettings(imageTreatment = ImageTreatmentSettings(tone=SdrTone.CINEMA_BRIGHT, toneIntensity=50))
        val dark = ImageProfiles.apply(bright, ImageProfile.CINEMA_DARK)
        assertEquals(50, ImageProfiles.intensity(dark))
        assertEquals(SdrTone.CINEMA_DARK, dark.imageTreatment.tone)
        assertEquals(50, ImageProfiles.intensity(ImageProfiles.apply(dark, ImageProfile.CINEMA_BRIGHT)))
    }

    @Test fun switchingProfilesKeepsOptedInMotionWithoutEnablingDormantChoices() {
        val lab = ImageLabSettings(enabled = true, frameGeneration = ExperimentalFrameGeneration.AUTO_60_TO_DISPLAY)
        var current = PlaybackSettings(imageLab = lab)
        for (profile in ImageProfile.entries.filterNot { it == ImageProfile.CUSTOM }) {
            current = ImageProfiles.apply(current, profile)
            assertEquals(profile, ImageProfiles.selected(current))
            assertTrue(current.imageLab.enabled)
            assertEquals(lab.frameGeneration, current.imageLab.frameGeneration)
            assertFalse(current.imageLab.hasImageEffects)
            val disabled = ImageProfiles.apply(current.copy(imageLab = lab.copy(enabled = false)), profile)
            assertFalse(disabled.imageLab.enabled)
            assertFalse(ImageProfiles.forRendering(current, directOutput = true).imageLab.enabled)
        }
    }

    @Test fun nativePresetsKeepDistinctRenderParametersWithManualSharpnessOnCompactDevices() {
        var settings = PlaybackSettings(imageTreatment = ImageTreatmentSettings(simpleSharpness = 100))
        val outputs = mutableSetOf<List<Any>>()
        for (profile in ImageProfile.entries.filterNot { it == ImageProfile.CUSTOM }) {
            settings = ImageProfiles.apply(settings, profile)
            val rendered = ImageProfiles.forRendering(settings.forSession())
            val budget = com.xcloud.tclnative.renderer.TreatmentBudget(rendered.imageTreatment,
                rendered.fsrOutput, rendered.fsr != FsrMode.OFF).forCompactVideo()
            val gl = budget.image.glOptions(budget.toneDetail)
            assertEquals(if (profile == ImageProfile.ORIGINAL) 0 else 100, budget.image.simpleSharpness)
            assertEquals(profile.tone.shaderId, gl.tone)
            if (profile == ImageProfile.LIGHT || profile == ImageProfile.FSR)
                assertEquals(ImageSharpening.RCAS_LUMA.ordinal, gl.sharpening)
            assertTrue(profile.name, outputs.add(listOf(rendered.fsr, rendered.sharpness,
                gl.sharpening, gl.tone, gl.toneIntensity)))
        }
    }

    @Test fun originalBypassesManualAdjustmentsWithoutDeletingThemOrTheLastProfileStrength() {
        val manual = PlaybackSettings(saturation = 125, brightness = 10, contrast = 110,
            imageTreatment = ImageTreatmentSettings(simpleSharpness = 100))
        assertEquals(ImageProfile.CUSTOM, ImageProfiles.selected(manual))
        assertSame(manual, ImageProfiles.forRendering(manual))
        val hdr = ImageProfiles.withIntensity(ImageProfiles.apply(manual, ImageProfile.HDR), 100)
        val fsr = ImageProfiles.withIntensity(ImageProfiles.apply(hdr, ImageProfile.FSR), 75)
        val original = ImageProfiles.apply(fsr, ImageProfile.ORIGINAL)
        val active = ImageProfiles.forRendering(original)
        assertEquals(ImageProfile.ORIGINAL, ImageProfiles.selected(original))
        assertEquals(0, active.imageTreatment.simpleSharpness)
        assertEquals(0, active.brightness)
        assertEquals(100, active.saturation)
        assertEquals(100, active.contrast)
        assertEquals(FsrMode.OFF, active.fsr)
        assertFalse(active.imageTreatment.active)
        val bright = ImageProfiles.apply(original, ImageProfile.CINEMA_BRIGHT)
        assertEquals(100, ImageProfiles.intensity(bright))
        assertEquals(100, ImageProfiles.forRendering(bright).imageTreatment.simpleSharpness)
        assertEquals(125, ImageProfiles.forRendering(bright).saturation)
        val light = ImageProfiles.withIntensity(ImageProfiles.apply(bright, ImageProfile.LIGHT), 25)
        assertEquals(75, ImageProfiles.intensity(ImageProfiles.apply(light, ImageProfile.FSR)))
        assertEquals(100, ImageProfiles.intensity(ImageProfiles.apply(light, ImageProfile.HDR)))
    }

    @Test fun simulatedProfilesStayInSdrAndKeepIndependentControls() {
        val base = PlaybackSettings(contrast=110, saturation=115, brightness=5,
            imageTreatment=ImageTreatmentSettings(simpleSharpness=100),
            imageLab=ImageLabSettings(enabled=true, restoration=25, frameGeneration=ExperimentalFrameGeneration.AUTO_30_TO_60))
        for ((profile, tone) in listOf(ImageProfile.HDR to SdrTone.HDR, ImageProfile.CINEMA_BRIGHT to SdrTone.CINEMA_BRIGHT,
            ImageProfile.CINEMA_DARK to SdrTone.CINEMA_DARK)) {
            val preset = ImageProfiles.apply(base, profile)
            assertEquals(profile, ImageProfiles.selected(preset))
            assertEquals(75, ImageProfiles.intensity(preset))
            assertEquals(base.imageLab, preset.imageLab)
            assertEquals(base.imageTreatment.copy(tone=tone), preset.imageTreatment)
            assertEquals(base.brightness, preset.brightness)
            assertEquals(base.contrast, preset.contrast)
            assertEquals(base.saturation, preset.saturation)
            assertEquals(base.videoCodec, preset.videoCodec)
            assertEquals(base.resolution, preset.resolution)
            val zero = ImageProfiles.withIntensity(preset,-7)
            assertEquals(profile, ImageProfiles.selected(zero))
            assertFalse(zero.imageTreatment.toneActive)
            assertFalse(zero.imageTreatment.glOptions().active())
            assertEquals(100, zero.imageTreatment.simpleSharpness)
            val full = ImageProfiles.withIntensity(zero,300).imageTreatment.glOptions()
            assertEquals(tone.shaderId, full.tone)
            assertEquals(100, full.toneIntensity)
            assertTrue(full.spatial())
            assertFalse(full.history())
            assertFalse(ImageProfiles.apply(preset,ImageProfile.FSR).imageTreatment.toneActive)
            assertFalse(preset.copy(videoMode=VideoMode.COMPATIBILITY).forSession().imageTreatment.active)
            val direct = ImageProfiles.forRendering(preset.copy(tryDirectOutput=true).forSession(),directOutput=true)
            assertTrue(direct.tryDirectOutput)
            assertEquals(ImageTreatmentSettings(),direct.imageTreatment)
            assertFalse(direct.imageLab.enabled)
            assertEquals(FsrMode.OFF,direct.fsr)
            assertTrue(ImageProfiles.forRendering(preset).imageTreatment.toneActive)
        }
    }

    @Test fun profilesReplaceOnlyTheProcessingChainAndKeepTransportAndColors() {
        val before=PlaybackSettings(resolution=StreamResolution.QHD_1440,videoCodec=VideoCodecMode.H264_MAIN,
            fsr=FsrMode.FSR1,fsrOutput=FsrOutput.UHD_4K,saturation=115,brightness=5,contrast=110,
            imageTreatment=ImageTreatmentSettings(deband=50,cleanup=50,neural=100,autoProtect=false),
            imageLab=ImageLabSettings(enabled=true),imageComparison=ImageComparison.SPLIT)
        for(profile in listOf(ImageProfile.ORIGINAL,ImageProfile.LIGHT,ImageProfile.FSR)) {
            val after=ImageProfiles.apply(before,profile)
            assertEquals(profile,ImageProfiles.selected(after));assertTrue(after.imageTreatment.autoProtect)
            assertEquals(before.resolution,after.resolution);assertEquals(before.videoCodec,after.videoCodec)
            assertEquals(before.videoMode,after.videoMode);assertEquals(before.touchMode,after.touchMode)
            assertEquals(before.saturation,after.saturation);assertEquals(before.brightness,after.brightness);assertEquals(before.contrast,after.contrast)
            assertFalse(after.imageLab.enabled);assertFalse(after.imageTreatment.spatial);assertEquals(0,after.imageTreatment.neural)
            assertEquals(ImageComparison.PROCESSED,after.imageComparison)
        }
        assertEquals(before,ImageProfiles.apply(before,ImageProfile.CUSTOM))
    }
    @Test fun oldCustomSettingsAreRecognizedWithoutMigrationAndIntensityIsBounded() {
        val old=PlaybackSettings(fsr=FsrMode.FSR1,imageTreatment=ImageTreatmentSettings(cleanup=50))
        assertEquals(ImageProfile.CUSTOM,ImageProfiles.selected(old));assertEquals(old,ImageProfiles.withIntensity(old,80))
        val recon=ImageProfiles.apply(old,ImageProfile.FSR)
        val high=ImageProfiles.withIntensity(recon,1000)
        assertEquals(100,high.fsrSharpness);assertEquals(0,high.reconstruction.strength);assertEquals(0,high.imageTreatment.temporal)
        val zero=ImageProfiles.withIntensity(recon,-100)
        assertEquals(0,zero.reconstruction.strength);assertEquals(0,zero.imageTreatment.temporal)
        assertEquals(ImageProfile.FSR,ImageProfiles.selected(zero))
    }
    @Test fun explicitComparisonTakesPriorityOverTheOptionalImageLab() {
        val value=PlaybackSettings(fsr=FsrMode.FSR1,
            imageLab=ImageLabSettings(enabled=true,comparison=ImageComparison.ORIGINAL))
        assertEquals(ImageComparison.ORIGINAL,value.effectiveImageComparison())
        assertEquals(ImageComparison.SPLIT,value.copy(imageComparison=ImageComparison.SPLIT).effectiveImageComparison())
        assertEquals(ImageComparison.PROCESSED,value.copy(videoMode=VideoMode.COMPATIBILITY).forSession().effectiveImageComparison())
    }
    @Test fun zeroFsrProfileBypassesProcessingUntilIntensityIncreasesWhileCustomFsrRetainsScaling() {
        val profile=ImageProfiles.apply(PlaybackSettings(saturation=115,brightness=10),ImageProfile.FSR)
        val zero=ImageProfiles.withIntensity(profile,0)
        val effective=ImageProfiles.forRendering(zero)
        assertEquals(FsrMode.OFF,effective.fsr)
        assertFalse(effective.imageTreatment.active)
        assertEquals(115,effective.saturation);assertEquals(10,effective.brightness)
        assertEquals(FsrMode.FSR1,zero.fsr);assertEquals(ImageProfile.FSR,ImageProfiles.selected(zero))
        val resumed=ImageProfiles.withIntensity(zero,25)
        assertSame(resumed,ImageProfiles.forRendering(resumed))
        val custom=zero.copy(fsrOutput=FsrOutput.QHD_1440)
        assertSame(custom,ImageProfiles.forRendering(custom))
    }
    @Test fun oldFsrPresetAt75UsesOnlyAmplificationAndAdaptiveSharpeningAfterMigration() {
        val old=PlaybackSettings(fsr=FsrMode.FSR1,fsrSharpness=37,reconstruction=ReconstructionSettings(strength=75),
            imageTreatment=ImageTreatmentSettings(sharpening=ImageSharpening.RCAS_LUMA,temporal=37))
        val migrated=ImageProfiles.migrateFsrPreset(old)
        assertEquals(ImageProfile.FSR,ImageProfiles.selected(migrated))
        assertEquals(75,ImageProfiles.intensity(migrated))
        assertSame(migrated,ImageProfiles.forRendering(migrated))
        assertEquals(FsrMode.FSR1,migrated.fsr);assertEquals(75,migrated.fsrSharpness)
        assertEquals(0,migrated.reconstruction.strength);assertEquals(0,migrated.imageTreatment.temporal)
        val custom=migrated.copy(reconstruction=ReconstructionSettings(strength=50),
            imageTreatment=migrated.imageTreatment.copy(temporal=25))
        assertSame(custom,ImageProfiles.forRendering(custom))
        assertSame(custom,ImageProfiles.migrateFsrPreset(custom))
    }
}
