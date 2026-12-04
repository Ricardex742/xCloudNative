package com.xcloud.tclnative.capture

/** The two encoders use one monotonic origin. PCM also carries its duration to prevent overlap. */
internal class RecordingClock(private val originNs: Long) {
    fun elapsedUs(nowNs: Long) = ((nowNs - originNs) / 1_000L).coerceAtLeast(0L)
    private var nextAudioUs = 0L

    fun audioTime(firstSampleNs: Long, frames: Int, sampleRate: Int): Long {
        val start = maxOf(elapsedUs(firstSampleNs), nextAudioUs)
        nextAudioUs = start + frames.toLong() * 1_000_000L / sampleRate
        return start
    }

    fun audioEndUs() = nextAudioUs
}
