package com.xcloud.tclnative

import com.xcloud.tclnative.settings.DesktopInputMode
import com.xcloud.tclnative.settings.InputDeviceProfile
import com.xcloud.tclnative.settings.PlaybackLaunchPlan
import com.xcloud.tclnative.settings.PlaybackSettings
import com.xcloud.tclnative.settings.PresentationPacing
import com.xcloud.tclnative.settings.PresentationRate
import com.xcloud.tclnative.settings.RemotePlayProfile
import com.xcloud.tclnative.settings.RemoteResolution
import com.xcloud.tclnative.settings.SessionOptions
import com.xcloud.tclnative.settings.StreamNetworkMode
import com.xcloud.tclnative.settings.TransmissionPreset
import com.xcloud.tclnative.settings.TouchMode
import com.xcloud.tclnative.settings.VideoCodecMode
import com.xcloud.tclnative.settings.VideoMode
import com.xcloud.tclnative.signaling.GameTitle
import com.xcloud.tclnative.webrtc.StreamResolution
import org.junit.Assert.*
import org.junit.Test

class PlaybackLaunchPlanTest {
    private val phone = InputDeviceProfile(television = false, touchscreen = true)
    private val game = GameTitle("game", "Game", supportedInputTypes = setOf("NativeTouch"), touchBundleIds = listOf("hud"))

    @Test fun remoteLaunchAndResumeShareTheConsoleLimitWithoutOverridingBaseline() {
        for (choice in RemoteResolution.entries) for (source in StreamResolution.entries) {
            for (codec in listOf(VideoCodecMode.H264, VideoCodecMode.H264_BASELINE)) {
                val saved = PlaybackSettings(resolution = source, videoCodec = codec)
                val plan = PlaybackLaunchPlan.resolve(saved, SessionOptions(), game, phone, remote = true,
                    remoteProfile = RemotePlayProfile(resolution = choice))
                val resumed = PlaybackLaunchPlan.resumedVideo(saved, plan.settings, plan.options, remote = true)
                val expected = when {
                    codec == VideoCodecMode.H264_BASELINE || choice == RemoteResolution.HD -> StreamResolution.HD_720
                    choice == RemoteResolution.QHD -> StreamResolution.QHD_1440
                    choice == RemoteResolution.AUTO && source.width <= 1280 -> StreamResolution.HD_720
                    else -> StreamResolution.HD_1080
                }
                assertEquals(expected, plan.settings.resolution)
                assertEquals(expected, resumed.resolution)
            }
        }
    }

    @Test fun windowFallbackLeavesEveryTransmissionPresetAndBaselineRestrictionIntact() {
        for (options in TransmissionPreset.entries.map { it.apply(SessionOptions()) } + SessionOptions()) {
            for (codec in listOf(VideoCodecMode.H264, VideoCodecMode.H264_BASELINE)) {
                val saved = PlaybackSettings(tryDirectOutput = true, videoCodec = codec)
                val full = PlaybackLaunchPlan.resolve(saved, options, game, phone, remote = false)
                val window = PlaybackLaunchPlan.resolve(saved, options, game, phone, remote = false, windowed = true)
                assertEquals(options, window.options)
                assertEquals(full.settings.copy(tryDirectOutput = false), window.settings)
                if (codec == VideoCodecMode.H264_BASELINE) assertEquals(StreamResolution.HD_720, window.settings.resolution)
                assertTrue(saved.tryDirectOutput)
            }
        }
    }

    @Test fun directOutputFallsBackOnlyForTheWindowedLaunchInCloudAndRemotePlay() {
        val saved = PlaybackSettings(tryDirectOutput = true, tryAsyncDirectDecoder = true,
            videoCodec = VideoCodecMode.H265, resolution = StreamResolution.HD_1080)
        for (remote in listOf(false, true)) {
            val options = SessionOptions(networkMode = StreamNetworkMode.QUALITY)
            val window = PlaybackLaunchPlan.resolve(saved, options, game, phone, remote, windowed = true)
            val full = PlaybackLaunchPlan.resolve(saved, options, game, phone, remote)
            assertTrue(window.directWindowFallback)
            assertFalse(window.settings.tryDirectOutput)
            assertFalse(window.settings.tryAsyncDirectDecoder)
            assertFalse(full.directWindowFallback)
            assertTrue(full.settings.tryDirectOutput)
            assertTrue(full.settings.tryAsyncDirectDecoder)
            assertEquals(full.settings.resolution, window.settings.resolution)
            assertEquals(VideoCodecMode.H264, window.settings.videoCodec)
            assertEquals(full.touchMode, window.touchMode)
            assertEquals(full.options, window.options)
            val resumed = PlaybackLaunchPlan.resumedVideo(saved, window.settings, window.options, remote)
            assertFalse(resumed.tryDirectOutput)
            assertFalse(resumed.tryAsyncDirectDecoder)
            val native = saved.copy(tryDirectOutput = false, tryAsyncDirectDecoder = false)
            assertEquals(PlaybackLaunchPlan.resolve(native, options, game, phone, remote),
                PlaybackLaunchPlan.resolve(native, options, game, phone, remote, windowed = true))
        }
    }

    @Test fun remoteUsesOnlyTheAccountLocaleAndClampsTheConsoleStream() {
        val options = SessionOptions(locale = "ja-JP", region = "BrazilSouth", maxBitrateKbps = 5000,
            resolution = StreamResolution.HD_720, presentationRate = PresentationRate.FPS_30)
        val base = PlaybackSettings(resolution = StreamResolution.QHD_1440, videoCodec = VideoCodecMode.H265,
            microphone = true, desktopInput = DesktopInputMode.NATIVE)

        val plan = PlaybackLaunchPlan.resolve(base, options, game, phone, remote = true,
            touchChoice = TouchMode.NATIVE)
        assertEquals(SessionOptions(locale = "ja-JP"), plan.options)
        assertEquals(StreamResolution.HD_1080, plan.settings.resolution)
        assertEquals(VideoCodecMode.H264, plan.settings.videoCodec)
        assertEquals(PresentationRate.AUTO, plan.settings.presentationRate)
        assertFalse(plan.settings.microphone)
        assertEquals(DesktopInputMode.OFF, plan.desktopMode)
        assertEquals(TouchMode.VIRTUAL, plan.touchMode)
        assertFalse(plan.offersOfficialTouch)

        val baseline = PlaybackLaunchPlan.resolve(base.copy(videoCodec = VideoCodecMode.H264_BASELINE), options, game,
            phone, remote = true, touchChoice = TouchMode.OFF)
        assertEquals(VideoCodecMode.H264_BASELINE, baseline.settings.videoCodec)
        assertEquals(StreamResolution.HD_720, baseline.settings.resolution)
        assertEquals(TouchMode.OFF, baseline.touchMode)
    }

    @Test fun directOutputAndItsOneLaunchFallbackKeepRemoteAndCloudPreferencesSeparate() {
        val saved = PlaybackSettings(tryDirectOutput = true, tryAsyncDirectDecoder = true,
            videoCodec = VideoCodecMode.H265, sharpness = 80)
        val console = RemotePlayProfile(RemoteResolution.HD, 6000, microphone = true)
        for (remote in listOf(false, true)) {
            val direct = PlaybackLaunchPlan.resolve(saved, SessionOptions(), game, phone, remote, remoteProfile = console)
            assertTrue(direct.settings.tryDirectOutput)
            assertEquals(VideoCodecMode.H264, direct.settings.videoCodec)
            assertTrue(direct.settings.tryAsyncDirectDecoder)
            if (remote) {
                assertTrue(direct.settings.microphone)
                assertEquals(6000, direct.options.maxBitrateKbps)
                assertEquals(StreamResolution.HD_720, direct.settings.resolution)
            }
            val retry = PlaybackLaunchPlan.resolve(saved.forCompatibilityLaunch(), SessionOptions(), game,
                phone, remote, remoteProfile = console)
            val resumed = PlaybackLaunchPlan.resumedVideo(saved, retry.settings, retry.options, remote)
            for (settings in listOf(retry.settings, resumed)) {
                assertFalse(settings.tryDirectOutput)
                assertFalse(settings.tryAsyncDirectDecoder)
                assertEquals(VideoMode.COMPATIBILITY, settings.videoMode)
                assertEquals(VideoCodecMode.H264_BASELINE, settings.videoCodec)
                assertEquals(StreamResolution.HD_720, settings.resolution)
            }
            assertEquals(80, saved.sharpness)
            assertEquals(VideoCodecMode.H265, saved.videoCodec)
            assertTrue(saved.tryDirectOutput)
        }
    }

    @Test fun remoteOverridesAreScopedToTheSelectedConsoleAndSurviveResume() {
        val base = PlaybackSettings(resolution = StreamResolution.HD_1080)
        val options = SessionOptions(locale = "ja-JP", region = "BrazilSouth", maxBitrateKbps = 15000)
        val console = RemotePlayProfile(RemoteResolution.HD, 6000, microphone = true)
        val remote = PlaybackLaunchPlan.resolve(base, options, game, phone, remote = true, remoteProfile = console)
        val cloud = PlaybackLaunchPlan.resolve(base, options, game, phone, remote = false, remoteProfile = console)
        assertEquals(6000, remote.options.maxBitrateKbps)
        assertEquals("ja-JP", remote.options.locale)
        assertTrue(remote.options.region.isEmpty())
        assertEquals(StreamResolution.HD_720, remote.settings.resolution)
        assertTrue(remote.settings.microphone)
        assertEquals(StreamResolution.HD_720,
            PlaybackLaunchPlan.resumedVideo(base, remote.settings, remote.options, remote = true).resolution)
        assertEquals(options, cloud.options)
        assertFalse(cloud.settings.microphone)
    }

    @Test fun explicitTouchChoiceWinsOverBothSavedHudModes() {
        val settings = PlaybackSettings()
        val options = SessionOptions()
        val automatic = PlaybackLaunchPlan.resolve(settings, options, game, phone, remote = false)
        assertEquals(TouchMode.NATIVE, automatic.touchMode)
        assertTrue(automatic.startsWithOfficialTouch)

        val virtual = PlaybackLaunchPlan.resolve(settings, options, game, phone, remote = false, savedTouch = TouchMode.VIRTUAL)
        assertEquals(TouchMode.VIRTUAL, virtual.touchMode)
        assertTrue(virtual.offersOfficialTouch)
        assertFalse(virtual.startsWithOfficialTouch)

        val hybrid = PlaybackLaunchPlan.resolve(settings.copy(touchMode = TouchMode.OFF), options, game, phone,
            remote = false, savedTouch = TouchMode.NATIVE)
        assertEquals(TouchMode.NATIVE, hybrid.touchMode)
        assertFalse(hybrid.startsWithOfficialTouch)

        val explicit = PlaybackLaunchPlan.resolve(settings, options, game, phone, remote = false,
            touchChoice = TouchMode.AUTO, savedTouch = TouchMode.VIRTUAL)
        assertTrue(explicit.startsWithOfficialTouch)
        val disabled = PlaybackLaunchPlan.resolve(settings, options, game, phone, remote = false,
            touchChoice = TouchMode.OFF, savedTouch = TouchMode.NATIVE)
        assertEquals(TouchMode.OFF, disabled.touchMode)
        assertFalse(disabled.startsWithOfficialTouch)
    }

    @Test fun cloudUsesTheTitleProfileAndChecksNativeDesktopBeforeEnablingTouch() {
        val base = PlaybackSettings(desktopInput = DesktopInputMode.NATIVE, videoMode = VideoMode.ADAPTIVE,
            videoCodec = VideoCodecMode.H265)
        val options = SessionOptions(resolution = StreamResolution.QHD_1440, networkMode = StreamNetworkMode.QUALITY)
        val unsupported = PlaybackLaunchPlan.resolve(base, options, game, phone, remote = false)
        assertEquals(options, unsupported.options)
        assertEquals(StreamResolution.QHD_1440, unsupported.settings.resolution)
        assertEquals(VideoCodecMode.H265, unsupported.settings.videoCodec)
        assertEquals(PresentationPacing.SMOOTH, unsupported.settings.presentationPacing)
        assertTrue(unsupported.nativeDesktopUnavailable)
        assertEquals(DesktopInputMode.OFF, unsupported.desktopMode)
        assertEquals(TouchMode.NATIVE, unsupported.touchMode)

        val keyboardGame = game.copy(supportedInputTypes = game.supportedInputTypes + "MKB")
        val supported = PlaybackLaunchPlan.resolve(base, options, keyboardGame, phone, remote = false)
        assertFalse(supported.nativeDesktopUnavailable)
        assertEquals(DesktopInputMode.NATIVE, supported.desktopMode)
        assertEquals(TouchMode.OFF, supported.touchMode)
        assertFalse(supported.offersOfficialTouch)
    }

    @Test fun resumeKeepsTheNegotiatedVideoModeAndCodec() {
        val active = PlaybackSettings(videoMode = VideoMode.ADAPTIVE, videoCodec = VideoCodecMode.H264_BASELINE)
        val configured = PlaybackSettings(videoMode = VideoMode.COMPATIBILITY, videoCodec = VideoCodecMode.H265,
            resolution = StreamResolution.QHD_1440, nativeUpscaling = false)
        val options = SessionOptions(presentationRate = PresentationRate.FPS_60)
        val cloud = PlaybackLaunchPlan.resumedVideo(configured, active, options, remote = false)
        assertEquals(VideoMode.ADAPTIVE, cloud.videoMode)
        assertEquals(VideoCodecMode.H264_BASELINE, cloud.videoCodec)
        assertEquals(StreamResolution.HD_720, cloud.resolution)
        assertEquals(PresentationRate.FPS_60, cloud.presentationRate)
        assertFalse(cloud.nativeUpscaling)

        val remote = PlaybackLaunchPlan.resumedVideo(configured, active.copy(videoCodec = VideoCodecMode.H264), null, remote = true)
        assertEquals(StreamResolution.HD_1080, remote.resolution)
        assertEquals(VideoCodecMode.H264, remote.videoCodec)
    }
}
