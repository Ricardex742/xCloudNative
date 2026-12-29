package com.xcloud.tclnative.webrtc

import com.xcloud.tclnative.settings.StreamNetworkMode
import com.xcloud.tclnative.settings.DevicePerformancePolicy

object VideoLatencyPolicy {
    const val MAX_PLAYOUT_MS = 40
    // Present in the pinned native library. Parser: RtpVideoStreamReceiver2, min_ms/max_ms.
    fun fieldTrials(lowLatency: Boolean): String = fieldTrials(if (lowLatency) MAX_PLAYOUT_MS else null)

    internal fun fieldTrials(limitMs: Int?): String = if (limitMs != null)
        "WebRTC-ForcePlayoutDelay/min_ms:0,max_ms:$limitMs/" else ""

    // M137 VCMTiming and VideoStreamBufferController. Pace only complete,
    // decodable frames on the zero-minimum path, never delay a 60 Hz stream.
    // The size threshold bypasses pacing under backlog. It does not drop frames.
    internal fun receiverTrials(limitMs: Int?, compatibility: Boolean): String =
        fieldTrials(limitMs) + if (limitMs != null && !compatibility)
            "WebRTC-ZeroPlayoutDelay/min_pacing:5ms,max_decode_queue_size:12/" else ""

    // A constrained TV needs more jitter headroom than the 40 ms latency preset.
    // Request at most six 60 Hz intervals, without introducing a minimum wait.
    internal fun playoutLimit(mode: StreamNetworkMode, lowLatencyVideo: Boolean,
                              device: DevicePerformancePolicy, cloudTv: Boolean): Int? = when {
        forceShortPlayout(mode, lowLatencyVideo, device.compactVideo) -> MAX_PLAYOUT_MS
        cloudTv && device.constrainedMemory && lowLatencyVideo && mode == StreamNetworkMode.DEFAULT -> 100
        else -> null
    }

    internal fun forceShortPlayout(mode: StreamNetworkMode, lowLatencyVideo: Boolean, compactVideo: Boolean): Boolean =
        when (mode) {
            StreamNetworkMode.DEFAULT -> lowLatencyVideo && !compactVideo
            StreamNetworkMode.LATENCY -> true
            else -> false
        }
}
