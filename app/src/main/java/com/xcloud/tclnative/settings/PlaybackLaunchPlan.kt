package com.xcloud.tclnative.settings

import com.xcloud.tclnative.signaling.GameTitle
import com.xcloud.tclnative.webrtc.DesktopKeys
import com.xcloud.tclnative.webrtc.StreamResolution

internal data class PlaybackLaunchPlan(
    val options: SessionOptions,
    val settings: PlaybackSettings,
    val desktopMode: DesktopInputMode,
    val nativeDesktopUnavailable: Boolean,
    val touchMode: TouchMode,
    val offersOfficialTouch: Boolean,
    val startsWithOfficialTouch: Boolean,
    val directWindowFallback: Boolean
) {
    companion object {
        fun resolve(
            base: PlaybackSettings,
            storedOptions: SessionOptions,
            game: GameTitle,
            device: InputDeviceProfile,
            remote: Boolean,
            touchChoice: TouchMode? = null,
            savedTouch: TouchMode = TouchMode.AUTO,
            remoteProfile: RemotePlayProfile = RemotePlayProfile(),
            windowed: Boolean = false
        ): PlaybackLaunchPlan {
            val options = if (remote) remoteProfile.options(storedOptions.locale) else storedOptions
            val requested = options.playback(base)
            // Direct output requires fullscreen. Preserve the negotiated profile constraints
            // and the saved renderer. A later window transition is checked again at attachment.
            val directWindowFallback = windowed && requested.tryDirectOutput
            val profile = if (directWindowFallback) requested.copy(
                tryDirectOutput = false, tryAsyncDirectDecoder = false
            ) else requested
            val settings = if (remote) profile.copy(
                resolution = remoteResolution(profile.resolution, options),
                videoCodec = if (profile.videoCodec == VideoCodecMode.H264_BASELINE) profile.videoCodec else VideoCodecMode.H264,
                microphone = remoteProfile.microphone,
                desktopInput = DesktopInputMode.OFF
            ) else profile
            val nativeDesktopUnavailable = settings.desktopInput == DesktopInputMode.NATIVE &&
                !DesktopKeys.nativeSupported(game.supportedInputTypes)
            val desktopMode = if (nativeDesktopUnavailable) DesktopInputMode.OFF else settings.desktopInput
            val choice = touchChoice ?: if (!remote && savedTouch == TouchMode.VIRTUAL) TouchMode.VIRTUAL else settings.touchMode
            val cloudTouch = !remote && device.touchDevice && desktopMode == DesktopInputMode.OFF
            val preferHybrid = cloudTouch && touchChoice == null && savedTouch == TouchMode.NATIVE &&
                DeviceInputPolicy.supportsNativeTouch(game)
            val touchMode = when {
                remote && remoteProfile.screenOnly -> TouchMode.OFF
                remote && device.touchDevice && choice != TouchMode.OFF -> TouchMode.VIRTUAL
                !cloudTouch -> TouchMode.OFF
                preferHybrid -> TouchMode.NATIVE
                else -> DeviceInputPolicy.resolve(device, choice, game)
            }
            val offersOfficialTouch = cloudTouch && game.offersOfficialTouch()
            return PlaybackLaunchPlan(options, settings, desktopMode, nativeDesktopUnavailable, touchMode,
                offersOfficialTouch, offersOfficialTouch && choice == TouchMode.AUTO && !preferHybrid, directWindowFallback)
        }

        fun resumedVideo(
            configured: PlaybackSettings,
            active: PlaybackSettings,
            options: SessionOptions?,
            remote: Boolean
        ): PlaybackSettings {
            val base = configured.copy(videoMode = active.videoMode, videoCodec = active.videoCodec,
                tryDirectOutput = active.tryDirectOutput, tryAsyncDirectDecoder = active.tryAsyncDirectDecoder)
            val video = options?.playback(base) ?: base.forSession()
            return if (remote) video.copy(resolution = remoteResolution(video.resolution, options)) else video
        }

        // Launch and resume use the same console options. QHD is opt-in and must
        // never override a lower resolution already required by the chosen codec.
        private fun remoteResolution(resolution: StreamResolution, options: SessionOptions?) = when {
            options?.resolution == StreamResolution.QHD_1440 -> resolution
            resolution.width <= StreamResolution.HD_720.width -> StreamResolution.HD_720
            else -> StreamResolution.HD_1080
        }
    }
}
