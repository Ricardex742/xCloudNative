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
    val startsWithOfficialTouch: Boolean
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
            remoteProfile: RemotePlayProfile = RemotePlayProfile()
        ): PlaybackLaunchPlan {
            val options = if (remote) remoteProfile.options(storedOptions.locale) else storedOptions
            val profile = options.playback(base)
            val settings = if (remote) profile.copy(
                resolution = if (remoteProfile.resolution == RemoteResolution.QHD) profile.resolution else remoteResolution(profile.resolution),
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
                offersOfficialTouch, offersOfficialTouch && choice == TouchMode.AUTO && !preferHybrid)
        }

        fun resumedVideo(
            configured: PlaybackSettings,
            active: PlaybackSettings,
            options: SessionOptions?,
            remote: Boolean
        ): PlaybackSettings {
            val base = configured.copy(videoMode = active.videoMode, videoCodec = active.videoCodec,
                tryDirectOutput = active.tryDirectOutput)
            val video = options?.playback(base) ?: base.forSession()
            return if (remote && options?.resolution != StreamResolution.QHD_1440) video.copy(resolution = remoteResolution(video.resolution)) else video
        }

        private fun remoteResolution(resolution: StreamResolution) =
            if (resolution.width <= StreamResolution.HD_720.width) StreamResolution.HD_720 else StreamResolution.HD_1080
    }
}
