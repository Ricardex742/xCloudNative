package com.xcloud.tclnative

import android.content.Context
import com.xcloud.tclnative.renderer.VideoScalingPolicy
import com.xcloud.tclnative.renderer.VideoViewport
import com.xcloud.tclnative.settings.*
import com.xcloud.tclnative.webrtc.StreamResolution
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28])
class PlaybackSettingsTest {
    @Test fun automaticImageDefaultsRespectExistingManualSettingsAndGameScope() {
        val app = RuntimeEnvironment.getApplication()
        val prefs = app.getSharedPreferences("stream_preferences",Context.MODE_PRIVATE)
        prefs.edit().clear().putInt("image_cleanup",25).putInt("sharpness",50).commit()
        val store = PlaybackSettingsStore(app)
        val old = store.read()
        assertFalse(old.autoFilters)
        assertFalse(old.autoNativeSharpness)
        assertEquals(25, ImageProfiles.forRendering(old).imageTreatment.cleanup)
        val game = GameImageSettings(app,"filters","game",store)
        game.useGame(true)
        game.update(old,old.copy(autoFilters=true,autoNativeSharpness=true,sharpness=0))
        val local = GameImageSettings(app,"filters","game",store).read()
        assertTrue(local.autoFilters)
        assertTrue(local.autoNativeSharpness)
        assertEquals(25,local.imageTreatment.cleanup)
        assertEquals(old,store.read())
        game.useGame(false)
        prefs.edit().clear().putInt("sharpness",0).putInt("image_cleanup",0).commit()
        val defaults = PlaybackSettingsStore(app).read()
        assertTrue(defaults.autoFilters && defaults.autoNativeSharpness)
    }

    @Test fun gameImageOverridesSurviveRestartAndInheritAgainWithoutChangingOtherGames() {
        val app = RuntimeEnvironment.getApplication()
        val global = PlaybackSettingsStore(app)
        val a = GameImageSettings(app, "first", "A", global)
        val b = GameImageSettings(app, "first", "B", global)
        val other = GameImageSettings(app, "second", "A", global)
        a.useGame(true)
        val first = a.read()
        val tuned = ImageProfiles.apply(first, ImageProfile.LINHA_CLARA)
        a.update(first, tuned.copy(fsrSharpness = 75, imageTreatment = tuned.imageTreatment.copy(simpleSharpness = 100)))
        assertEquals(100, GameImageSettings(app, "first", "A", global).read().imageTreatment.simpleSharpness)
        assertEquals(75, a.read().fsrSharpness)
        assertEquals(global.read(), b.read())
        assertEquals(global.read(), other.read())
        b.useGame(true)
        b.update(b.read(), ImageProfiles.apply(b.read(), ImageProfile.PULSO_DE_COR))
        val base = global.read()
        global.update(base, ImageProfiles.apply(base, ImageProfile.FSR).copy(audioGain = 150))
        assertEquals(150, a.read().audioGain)
        assertEquals(ImageProfile.LINHA_CLARA, ImageProfiles.selected(a.read()))
        a.useGame(false)
        assertEquals(global.read(), a.read())
        assertEquals(ImageProfile.PULSO_DE_COR, ImageProfiles.selected(b.read()))
    }

    @Test fun qhdPersistsWithoutEnablingFsrAndTheLightProfilesStillUse720p() {
        val app=RuntimeEnvironment.getApplication();val store=PlaybackSettingsStore(app)
        val selected=PlaybackSettings(resolution=StreamResolution.QHD_1440,fsr=FsrMode.OFF)
        store.save(selected)
        assertEquals(selected,PlaybackSettingsStore(app).read())
        assertEquals(selected,selected.forSession())
        assertEquals(StreamResolution.HD_720,selected.copy(videoCodec=VideoCodecMode.H264_BASELINE).forSession().resolution)
        assertEquals(StreamResolution.HD_720,selected.copy(videoMode=VideoMode.COMPATIBILITY).forSession().resolution)
        assertEquals(FsrMode.OFF,store.read().fsr)
        assertEquals(FsrOutput.AUTO,store.read().fsrOutput)
        assertEquals(StreamResolution.HD_1080_HQ,PlaybackSettings().resolution)
    }
    @Test fun videoResolutionAndScalingSurviveReopeningAndLegacyVideoPreferenceIsKept() {
        val context=RuntimeEnvironment.getApplication()
        val prefs=context.getSharedPreferences("stream_preferences",Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        assertEquals(PlaybackSettings(),PlaybackSettingsStore(context).read())
        prefs.edit().putBoolean("low_latency_video",false).commit()
        assertEquals(VideoMode.ADAPTIVE,PlaybackSettingsStore(context).read().videoMode)
        val chosen=PlaybackSettings(VideoMode.LOW_LATENCY,StreamResolution.HD_720,false,VideoAspect.RATIO_18_9,
            localCoOp=true,rumble=false,touchMode=TouchMode.VIRTUAL,sharpness=50,saturation=125)
        PlaybackSettingsStore(context).save(chosen)
        assertEquals(chosen,PlaybackSettingsStore(context).read())
        prefs.edit().putString("video_mode","removed-mode").putString("resolution","unsupported").commit()
        assertEquals(chosen.copy(resolution=StreamResolution.HD_1080_HQ),PlaybackSettingsStore(context).read())
    }
    @Test fun oldSettingsDefaultToAutomaticDisplayAndCanOptOutWithoutLosingOtherChoices() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("stream_preferences", Context.MODE_PRIVATE).edit()
            .putBoolean("low_latency_video", false).putBoolean("native_upscaling", true)
            .putString("aspect", VideoAspect.RATIO_16_10.name).commit()
        val store = PlaybackSettingsStore(context)
        val before = store.read()
        assertTrue(before.matchDisplayMode)
        val edited = before.copy(matchDisplayMode = false)
        assertEquals(edited, store.update(before, edited))
        assertEquals(edited, PlaybackSettingsStore(context).read())
        assertEquals(VideoMode.ADAPTIVE, edited.videoMode)
        assertEquals(VideoAspect.RATIO_16_10, edited.aspect)
        assertTrue(edited.nativeUpscaling)
    }

    @Test fun portraitIsOptionalAndPersistsWithoutChangingTheLandscapeAspect() {
        val context = RuntimeEnvironment.getApplication()
        val store = PlaybackSettingsStore(context)
        val before = store.read().copy(aspect = VideoAspect.RATIO_16_10)
        store.save(before)
        assertFalse(store.read().portraitPlayback)
        store.update(before, before.copy(portraitPlayback = true))
        val after = PlaybackSettingsStore(context).read()
        assertTrue(after.portraitPlayback)
        assertEquals(VideoAspect.RATIO_16_10, after.aspect)
    }
    @Test fun performanceTrialsAreOptInAndIgnoredByCompatibility() {
        val store = PlaybackSettingsStore(RuntimeEnvironment.getApplication())
        val base = store.read()
        assertFalse(base.tryAlternateDecoder || base.tryMotionFence || base.tryIdleGamepadCadence || base.trySkipAudioSamples)
        val trials = base.copy(tryAlternateDecoder = true, tryMotionFence = true,
            tryIdleGamepadCadence = true, trySkipAudioSamples = true)
        assertEquals(trials, store.update(base, trials))
        assertEquals(trials, trials.forSession())
        val compatible = trials.copy(videoMode = VideoMode.COMPATIBILITY).forSession()
        assertFalse(compatible.tryAlternateDecoder || compatible.tryMotionFence || compatible.tryIdleGamepadCadence || compatible.trySkipAudioSamples)
    }

    @Test fun layoutFitsSmallAndOversizedSourcesWithoutCroppingOrDependingOnHardwareScaling() {
        assertEquals(VideoViewport(1920,1080),VideoScalingPolicy.viewport(1920,1080,1280,720))
        assertEquals(VideoViewport(1280,720),VideoScalingPolicy.viewport(1280,720,1920,1080))
        assertEquals(VideoViewport(3840,2160),VideoScalingPolicy.viewport(3840,2160,1920,1080))
        assertEquals(VideoViewport(405,720),VideoScalingPolicy.viewport(1280,720,1080,1920))
        assertEquals(VideoViewport(1,1),VideoScalingPolicy.viewport(0,0,0,0))
    }
    @Test fun upgradingALegacyInstallPreservesExplicitSettingsEvenOnAConstrainedDevice() {
        val context = RuntimeEnvironment.getApplication()
        val policy = DevicePerformancePolicy(constrainedMemory = true)
        assertEquals(StreamResolution.HD_720, PlaybackSettingsStore(context, policy).read().resolution)
        context.getSharedPreferences("stream_preferences", Context.MODE_PRIVATE).edit()
            .putString("touch_mode", "WEB_NATIVE")
            .putString("resolution", StreamResolution.HD_1080_HQ.name)
            .putString("video_codec", "HEVC")
            .putString("fsr_mode", FsrMode.FSR1.name)
            .commit()
        val migrated = PlaybackSettingsStore(context, policy).read()
        assertEquals(TouchMode.NATIVE, migrated.touchMode)
        assertEquals(StreamResolution.HD_1080_HQ, migrated.resolution)
        assertEquals(VideoCodecMode.H264, migrated.videoCodec)
        assertEquals(FsrMode.FSR1, migrated.fsr)
        assertEquals(migrated, PlaybackSettingsStore(context, policy).read())
    }
    @Test fun lightCodecPersistsAndRemovedExperimentalPreferencesMigrateToStandard() {
        val context=RuntimeEnvironment.getApplication()
        val prefs=context.getSharedPreferences("stream_preferences",Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val store=PlaybackSettingsStore(context)
        assertEquals(VideoCodecMode.H264,store.read().videoCodec)
        for(mode in VideoCodecMode.entries) {
            val selected=PlaybackSettings(videoCodec=mode,resolution=StreamResolution.HD_720,touchMode=TouchMode.NATIVE)
            store.save(selected)
            assertEquals(selected,PlaybackSettingsStore(context).read())
        }
        for(removed in listOf("H264_HIGH","HEVC")) {
            prefs.edit().putString("video_codec",removed).commit()
            assertEquals(VideoCodecMode.H264,PlaybackSettingsStore(context).read().videoCodec)
            assertEquals("H264",prefs.getString("video_codec",null))
        }
        prefs.edit().putString("video_codec","removed-or-invalid").commit()
        assertEquals(VideoCodecMode.H264,store.read().videoCodec)
        assertEquals(StreamResolution.HD_720,store.read().resolution)
    }
    @Test fun lightSessionEnforces720pWithoutChangingFsrOrOtherSavedSettings() {
        val saved=PlaybackSettings(videoCodec=VideoCodecMode.H264_BASELINE,fsr=FsrMode.FSR1,fsrSharpness=75)
        assertEquals(StreamResolution.HD_1080_HQ,saved.resolution)
        assertEquals(saved.copy(resolution=StreamResolution.HD_720),saved.forSession())
        assertEquals(PlaybackSettings(),PlaybackSettings().forSession())
    }

    @Test fun directOutputUsesShortPresentationAndHardwareAvcWhileKeepingSavedFilters() {
        val original = PlaybackSettings(tryDirectOutput = true, videoMode = VideoMode.COMPATIBILITY,
            videoCodec = VideoCodecMode.H265, fsr = FsrMode.FSR1, sharpness = 100,
            presentationRate = PresentationRate.FPS_30, presentationPacing = PresentationPacing.SMOOTH)
        val session = SessionOptions(networkMode = StreamNetworkMode.QUALITY).playback(original)
        assertTrue(session.tryDirectOutput)
        assertEquals(VideoMode.LOW_LATENCY, session.videoMode)
        assertEquals(VideoCodecMode.H264, session.videoCodec)
        assertEquals(PresentationRate.AUTO, session.presentationRate)
        assertEquals(PresentationPacing.OFF, session.presentationPacing)
        assertEquals(VideoCodecMode.H265, original.videoCodec)
        assertEquals(FsrMode.FSR1, original.fsr)
        assertEquals(FsrMode.OFF, ImageProfiles.forRendering(session, directOutput = true).fsr)
        assertEquals(0, ImageProfiles.forRendering(session, directOutput = true).sharpness)
        assertEquals(FsrMode.FSR1, ImageProfiles.forRendering(session).fsr)
    }
    @Test fun statisticsRequireManualActivationAndEveryNewGameStartsHidden() {
        val visibility=StatisticsVisibility()
        assertEquals(0,visibility.mode)
        assertEquals(1,visibility.cycle())
        assertEquals(2,visibility.cycle())
        visibility.beginSession()
        assertEquals(0,visibility.mode)
        assertEquals(1,visibility.cycle())
        assertEquals(2,visibility.cycle())
        assertEquals(0,visibility.cycle())
    }
    @Test fun fsrDefaultsOffPersistsIndependentlyAndUnknownModesStayOff() {
        val context=RuntimeEnvironment.getApplication()
        val prefs=context.getSharedPreferences("stream_preferences",Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val store=PlaybackSettingsStore(context)
        assertEquals(FsrMode.OFF,store.read().fsr)
        val selected=PlaybackSettings(fsr=FsrMode.FSR1,fsrSharpness=75,nativeUpscaling=false,
            videoCodec=VideoCodecMode.H264_BASELINE,touchMode=TouchMode.NATIVE)
        store.save(selected);assertEquals(selected,PlaybackSettingsStore(context).read())
        prefs.edit().putString("fsr_mode","future-or-invalid").putInt("fsr_sharpness",400).commit()
        assertEquals(selected.copy(fsr=FsrMode.OFF,fsrSharpness=100),store.read())
        prefs.edit().putInt("fsr_sharpness",-10).commit()
        assertEquals(0,store.read().fsrSharpness)
    }
}
