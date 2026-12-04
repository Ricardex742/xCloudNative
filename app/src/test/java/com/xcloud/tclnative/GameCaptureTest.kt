package com.xcloud.tclnative

import com.xcloud.tclnative.capture.CaptureSize
import com.xcloud.tclnative.capture.RecordingClock
import org.junit.Assert.assertEquals
import org.junit.Test

class GameCaptureTest {
    @Test fun encoderSizesRespectOrientationAspectAlignmentAndSourceDimensions() {
        assertEquals(CaptureSize(1280, 720), CaptureSize.fit(3840, 2160, 1280, 720, 16))
        assertEquals(CaptureSize(720, 1280), CaptureSize.fit(1080, 1920, 720, 1280, 2))
        assertEquals(CaptureSize(1280, 532), CaptureSize.fit(1920, 800, 1280, 720, 2))
        assertEquals(CaptureSize(640, 352), CaptureSize.fit(640, 360, 1280, 720, 16))
    }

    @Test fun audioAndVideoShareAnOriginAndAudioBlocksNeverOverlap() {
        val start = 5_000_000_000L
        val clock = RecordingClock(start)
        assertEquals(0L, clock.audioTime(start - 1_000_000L, 480, 48_000))
        assertEquals(10_000L, clock.audioTime(start + 9_000_000L, 480, 48_000))
        assertEquals(28_000L, clock.audioTime(start + 28_000_000L, 480, 48_000))
        assertEquals(33_333L, clock.elapsedUs(start + 33_333_000L))
        assertEquals(38_000L, clock.audioEndUs())
    }
}
