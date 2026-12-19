package com.xcloud.tclnative

import com.xcloud.tclnative.catalog.GameLibrary
import com.xcloud.tclnative.settings.*
import com.xcloud.tclnative.signaling.GameTitle
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class ScopedImageSettingsTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Test fun legacyComparisonCanBeReplacedIndependentlyInRemoteAndPerTitleEditors() {
        val cloud = PlaybackSettingsStore(app)
        val saved = PlaybackSettings(imageLab = ImageLabSettings(enabled = true, comparison = ImageComparison.SPLIT))
        cloud.save(saved)
        val remote = RemoteImageSettings(app, cloud)
        val game = GameImageSettings(app, "owner", "lab", cloud)
        game.useGame(true)
        for ((editor, mode) in listOf(remote to ImageComparison.ORIGINAL, game to ImageComparison.PROCESSED)) {
            val base = editor.read()
            assertEquals(ImageComparison.SPLIT, base.effectiveImageComparison())
            editor.update(base, base.withImageComparison(mode))
        }
        assertEquals(ImageComparison.SPLIT, cloud.read().effectiveImageComparison())
        assertEquals(ImageComparison.ORIGINAL, RemoteImageSettings(app, cloud).read().effectiveImageComparison())
        assertEquals(ImageComparison.PROCESSED, GameImageSettings(app, "owner", "lab", cloud).read().effectiveImageComparison())
        game.useGame(false)
        assertEquals(ImageComparison.SPLIT, game.read().effectiveImageComparison())
    }

    @Test fun customGenerationAndManualZeroSurviveGameBackupAndLegacyMerge() {
        val cloud=PlaybackSettingsStore(app)
        val base=PlaybackSettings()
        cloud.save(base)
        val remote=RemoteImageSettings(app,cloud)
        val game=GameImageSettings(app,"owner","game",cloud)
        game.useGame(true)
        val custom=base.copy(imageLab=base.imageLab.selectGeneration(ExperimentalFrameGeneration.CUSTOM_AUTO).copy(
            destination=GenerationDestination.FPS_90, multiplier=GenerationMultiplier.X150,
            generationPerformanceProtection=false, generationThermalProtection=false),
            reconstruction=ReconstructionSettings(automaticStrength=false))
        game.update(base,custom)
        assertEquals(custom,game.read())
        val backup=PortablePreferences(app,"owner",GameLibrary(app,"owner"),listOf("game"))
        val groups=setOf(BackupGroup.IMAGE)
        val file=backup.export(groups)
        game.update(custom,base)
        backup.restore(file,groups,true)
        assertEquals(custom,game.read())
        assertEquals(base,cloud.read())
        assertEquals(base,remote.read())
        val image=file.getJSONObject("image")
        image.keys().asSequence().filter {it.startsWith("image_lab_generation_")}.toList().forEach {image.remove(it)}
        image.put("image_lab_frame_generation","TRIAL_30_TO_60_NO_SUSPENSION")
        image.put("image_lab_enabled",true)
        image.remove("image_lab_auto")
        image.put("reconstruction_strength",75)
        image.remove("reconstruction_auto_strength")
        backup.restore(file,groups,false)
        val legacy=cloud.read()
        assertFalse(legacy.imageLab.performanceProtection)
        assertFalse(legacy.imageLab.autoLab)
        assertFalse(legacy.reconstruction.automaticStrength)
        assertEquals(75,legacy.reconstruction.strength)
        assertEquals(ExperimentalFrameGeneration.AUTO_30_TO_60,legacy.imageLab.frameGeneration)
        assertEquals(base,remote.read())
    }

    @Test fun thermalProtectionDefaultsOnAndRemainsLocalToTheSelectedImageSettings() {
        val cloud=PlaybackSettingsStore(app)
        val mode=ExperimentalFrameGeneration.AUTO_60_TO_DISPLAY
        cloud.save(PlaybackSettings(imageLab=ImageLabSettings(enabled=true,frameGeneration=mode)))
        app.getSharedPreferences("stream_preferences",0).edit().remove("image_lab_generation_thermal_protection").commit()
        val remote=RemoteImageSettings(app,cloud)
        val game=GameImageSettings(app,"account","thermal",cloud)
        game.useGame(true)
        assertTrue(cloud.read().imageLab.generationThermalProtection)
        fun disable(store: PlaybackSettingsEditor) {
            val current=store.read()
            store.update(current,current.copy(imageLab=current.imageLab.copy(generationThermalProtection=false)))
            val saved=store.read()
            assertFalse(saved.imageLab.generationThermalProtection)
            for (profile in listOf(ImageProfile.CINEMA_BRIGHT,ImageProfile.CINEMA_DARK,ImageProfile.HDR)) {
                val lab=ImageProfiles.apply(saved,profile).imageLab
                assertEquals(mode,lab.frameGeneration)
                assertFalse(lab.generationThermalProtection)
            }
        }
        disable(game)
        assertTrue(cloud.read().imageLab.generationThermalProtection)
        assertTrue(remote.read().imageLab.generationThermalProtection)
        disable(remote)
        assertTrue(cloud.read().imageLab.generationThermalProtection)
        assertFalse(RemoteImageSettings(app,cloud).read().imageLab.generationThermalProtection)
        assertFalse(GameImageSettings(app,"account","thermal",cloud).read().imageLab.generationThermalProtection)
    }

    @Test fun retiredPresetsMigrateIndependentlyOnDiskAndWhenImportedIntoLiveStores() {
        fun legacy(file: String, mode: String, strength: Int) {
            app.getSharedPreferences(file, 0).edit().clear().putString("fsr_mode", mode)
                .putInt("fsr_sharpness", strength).putInt("saturation", 110).commit()
        }
        legacy("stream_preferences", "LINHA_CLARA", 25)
        legacy(RemoteImageSettings.FILE, "PULSO_DE_COR", 75)
        legacy(GameImageSettings.fileName("owner","game"), "LINHA_CLARA", 0)
        val cloud = PlaybackSettingsStore(app)
        val remote = RemoteImageSettings(app, cloud)
        val game = GameImageSettings(app, "owner", "game", cloud)
        fun check(value: PlaybackSettings, level: Int) {
            assertEquals(ImageProfile.FSR, ImageProfiles.selected(value))
            assertEquals(level, value.fsrSharpness)
            assertEquals(level, value.savedFsrIntensity)
            assertEquals(110, value.saturation)
        }
        check(cloud.read(), 25)
        check(remote.read(), 75)
        check(game.read(), 0)
        assertEquals(FsrMode.OFF, ImageProfiles.forRendering(game.read()).fsr)
        game.useGame(true)
        val backup = PortablePreferences(app, "owner", GameLibrary(app, "owner"), listOf("game"))
        val groups = setOf(BackupGroup.IMAGE)
        val data = backup.export(groups)
        data.getJSONObject("image").put("fsr_mode", "PULSO_DE_COR").put("fsr_sharpness", 100)
        data.getJSONObject("remoteImage").put("fsr_mode", "LINHA_CLARA").put("fsr_sharpness", 25)
        data.getJSONObject("games").getJSONObject("game").put("fsr_mode", "PULSO_DE_COR")
            .put("fsr_sharpness", 50).put("image_sdr_tone", "HDR")
        backup.restore(data, groups, replace = true)
        check(cloud.read(), 100)
        check(remote.read(), 25)
        assertEquals(FsrMode.FSR1, game.read().fsr)
        assertEquals(50, game.read().savedFsrIntensity)
        assertEquals(SdrTone.HDR, game.read().imageTreatment.tone)
    }

    @Test fun upgradeCopiesTheDefaultOnceAndPreservesExistingGameFiles() {
        val cloud = PlaybackSettingsStore(app)
        val original = PlaybackSettings(
            fsr = FsrMode.FSR1, fsrOutput = FsrOutput.QHD_1440, fsrSharpness = 80, savedFsrIntensity = 80,
            nativeUpscaling = false, sharpness = 35, aspect = VideoAspect.ZOOM,
            saturation = 105, brightness = 5, contrast = 110,
            imageTreatment = ImageTreatmentSettings(deband = 25, simpleSharpness = 75, tone = SdrTone.HDR),
            reconstruction = ReconstructionSettings(strength = 75),
            imageLab = ImageLabSettings(enabled = true, frameGeneration = ExperimentalFrameGeneration.AUTO_60_TO_DISPLAY),
            imageComparison = ImageComparison.SPLIT
        )
        cloud.save(original)
        // Previous versions saved a full PlaybackSettings file for a custom game.
        PlaybackSettingsStore(app, preferenceName = GameImageSettings.fileName("account", "title"))
            .save(original.copy(fsrSharpness = 15, audioGain = 250))
        RemoteImageSettings(app, cloud)
        cloud.save(PlaybackSettings(audioGain = 120))
        val remote = RemoteImageSettings(app, cloud)
        assertEquals(original.copy(audioGain = 120), remote.read())
        val game = GameImageSettings(app, "account", "title", cloud)
        assertTrue(game.enabled)
        assertEquals(15, game.read().fsrSharpness)
        assertEquals(120, game.read().audioGain)
        assertEquals(cloud.read(), GameImageSettings(app, "other", "title", cloud).read())
        assertEquals(cloud.read(), GameImageSettings(app, "account", "other", cloud).read())
        game.useGame(false)
        assertEquals(cloud.read(), game.read())
        assertEquals(original.copy(audioGain = 120), remote.read())
    }

    @Test fun staleEditorsShareAudioAndControlsButNeverCopyImagesAcrossScopes() {
        val cloud = PlaybackSettingsStore(app)
        cloud.save(PlaybackSettings())
        val remote = RemoteImageSettings(app, cloud)
        val game = GameImageSettings(app, "account", "title", cloud)
        game.useGame(true)
        val before = remote.read()
        game.update(game.read(), ImageProfiles.apply(game.read(), ImageProfile.FSR))
        cloud.save(ImageProfiles.apply(cloud.read(), ImageProfile.CINEMA_BRIGHT).copy(audioGain = 125))
        remote.update(before, ImageProfiles.apply(before, ImageProfile.CINEMA_DARK))
        remote.update(before, before.copy(aspect = VideoAspect.ORIGINAL, rumble = false))
        assertEquals(ImageProfile.CINEMA_BRIGHT, ImageProfiles.selected(cloud.read()))
        assertEquals(ImageProfile.FSR, ImageProfiles.selected(game.read()))
        assertEquals(ImageProfile.CINEMA_DARK, ImageProfiles.selected(remote.read()))
        assertEquals(VideoAspect.RATIO_16_9, cloud.read().aspect)
        assertEquals(VideoAspect.ORIGINAL, remote.read().aspect)
        for (editor in listOf(cloud, game, remote)) {
            assertEquals(125, editor.read().audioGain)
            assertFalse(editor.read().rumble)
        }
        val keys = app.getSharedPreferences(RemoteImageSettings.FILE, 0).all.keys
        assertFalse(keys.any { it in setOf("audio_gain", "rumble", "video_codec", "resolution", "microphone") })
    }

    @Test fun remoteLaunchAndResumeKeepRemoteImageAndIgnoreCloudSessionOverrides() {
        val cloud = PlaybackSettingsStore(app)
        cloud.save(PlaybackSettings())
        val remote = RemoteImageSettings(app, cloud)
        remote.update(remote.read(), remote.read().copy(saturation = 85, aspect = VideoAspect.ZOOM))
        val options = SessionOptions(color = TransmissionColor.SATURATION, aspect = VideoAspect.RATIO_18_9)
        val plan = PlaybackLaunchPlan.resolve(remote.applyTo(cloud.read()), options, GameTitle("id", "Demo"),
            InputDeviceProfile(television = true, touchscreen = false), remote = true)
        assertEquals(85, plan.settings.saturation)
        assertEquals(VideoAspect.ZOOM, plan.settings.aspect)
        cloud.save(cloud.read().copy(saturation = 105))
        remote.update(remote.read(), remote.read().copy(saturation = 95))
        val resumed = PlaybackLaunchPlan.resumedVideo(remote.applyTo(cloud.read()), plan.settings, plan.options, true)
        assertEquals(95, resumed.saturation)
        assertEquals(VideoAspect.ZOOM, resumed.aspect)
        assertEquals(105, cloud.read().saturation)
        assertEquals(115, options.playback(cloud.read()).saturation)
    }

    @Test fun backupsRestoreThreeScopesAndOlderBackupsLeaveRemoteIntact() {
        val cloud = PlaybackSettingsStore(app)
        cloud.save(PlaybackSettings(sharpness = 15, aspect = VideoAspect.ZOOM))
        val remote = RemoteImageSettings(app, cloud)
        remote.update(remote.read(), remote.read().copy(sharpness = 35, aspect = VideoAspect.ORIGINAL))
        val game = GameImageSettings(app, "owner", "game", cloud)
        game.useGame(true)
        game.update(game.read(), game.read().copy(sharpness = 65))
        val backup = PortablePreferences(app, "owner", GameLibrary(app, "owner"), listOf("game"))
        val image = setOf(BackupGroup.IMAGE)
        val file = JSONObject(backup.export(image).toString())
        assertEquals(3, backup.inspect(file)[BackupGroup.IMAGE])
        assertFalse(backup.export(setOf(BackupGroup.STREAM)).has("remoteImage"))
        game.useGame(false)
        cloud.save(PlaybackSettings(audioGain = 125))
        remote.update(remote.read(), remote.read().copy(sharpness = 75, aspect = VideoAspect.ZOOM))
        backup.restore(file, image, true)
        assertEquals(15, cloud.read().sharpness)
        assertEquals(VideoAspect.ZOOM, cloud.read().aspect)
        assertEquals(35, remote.read().sharpness)
        assertEquals(VideoAspect.ORIGINAL, remote.read().aspect)
        assertEquals(65, game.read().sharpness)
        assertEquals(125, remote.read().audioGain)
        file.getJSONObject("remoteImage").put("microphone", true)
        assertThrows(IllegalArgumentException::class.java) { backup.restore(file, image, true) }
        file.remove("remoteImage")
        file.getJSONObject("image").remove("aspect")
        file.getJSONObject("image").put("sharpness", 55)
        file.put("stream", JSONObject().put("aspect", "RATIO_18_9")).put("options", JSONObject())
        backup.restore(file, image, true)
        assertEquals(VideoAspect.ZOOM, cloud.read().aspect)
        assertEquals(55, cloud.read().sharpness)
        assertEquals(35, remote.read().sharpness)
        backup.restore(file, setOf(BackupGroup.STREAM), false)
        assertEquals(VideoAspect.RATIO_18_9, cloud.read().aspect)
        assertEquals(VideoAspect.ORIGINAL, remote.read().aspect)
    }
}
