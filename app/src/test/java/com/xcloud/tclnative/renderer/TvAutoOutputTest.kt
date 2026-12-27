package com.xcloud.tclnative.renderer

import com.xcloud.tclnative.webrtc.StreamMetrics
import org.junit.Assert.*
import org.junit.Test

class TvAutoOutputTest {
    private val tv = TvAutoOutput()
    private val limit = SurfaceOutputLimit()
    private val ui = VideoViewport(1920, 1080)
    private val input = StreamMetrics(intervalSeconds = 1.0, receivedVideoBytes = 500000,
        receivedFrames = 60, decodedFrames = 60, packetLossPercent = 0.0, decodeMs = 6.0, jitterMs = 2.0)
    private var time = 0L
    private var count = 0L
    private fun memory(free: Int, low: Boolean = false) =
        tv.memory(1900L shl 20, (free + 100L) shl 20, 100L shl 20, low)
    private fun select(width: Int = 3840, height: Int = 2160, hz: Float = 59.94f,
                       enabled: Boolean = true, source: VideoViewport = ui) =
        tv.choose(enabled, width, height, hz, ui, source.width, source.height, limit)?.height
    private fun tick(fps: Int, metrics: StreamMetrics = input, ready: Boolean = true): Boolean {
        time += 1000
        count += fps
        return tv.observe(time, count, metrics, ready, 60)
    }

    @Test fun panelCanExceedAndroidWindowButMustSupportSixty() {
        assertNull(select())
        memory(230)
        assertEquals(2160, select())
        assertNull(select(hz = 30f))
        assertNull(select(hz = Float.NaN))
        assertNull(select(enabled = false))
        assertNull(select(1920, 1080))
        assertEquals(1440, select(2560, 1440))
        assertNull(select(source = VideoViewport(1920, 800)))
        assertNull(select(source = VideoViewport(2560, 1440)))
        assertEquals(2160, select(source = VideoViewport(1280, 720)))
    }

    @Test fun reduceBeforeDroppingEffectsAndHoldAcrossProfileEdits() {
        memory(220)
        assertEquals(2160, select())
        repeat(10) { assertFalse(tick(59)) }
        assertFalse(tick(56))
        assertFalse(tick(60))
        assertFalse(tick(57))
        assertTrue(tick(57))
        assertEquals(1440, select())
        assertFalse(tick(24))
        assertTrue(tick(40))
        assertNull(select())
        assertNull(select(enabled = false))
        memory(500)
        assertNull(select())
        assertFalse(tv.mayProbe)
    }

    @Test fun resizingRemoteThirtyAndLossDoNotDemote() {
        memory(220)
        select()
        repeat(6) { assertFalse(tick(30, input.copy(receivedFrames = 30, decodedFrames = 30))) }
        repeat(6) { assertFalse(tick(22, input.copy(packetLossPercent = 2.0))) }
        repeat(6) { assertFalse(tick(10, ready = false)) }
        repeat(5) { assertFalse(tick(60)) }
        assertEquals(2160, select())
    }

    @Test fun pressureAndRejectionCannotStartAResizeLoop() {
        memory(50)
        assertNull(select())
        memory(90)
        assertEquals(1440, select())
        assertFalse(memory(60))
        assertEquals(1440, select())
        assertTrue(memory(18))
        assertNull(select())
        memory(300)
        assertNull(select())
    }

    @Test fun followSurfaceCeiling() {
        memory(250)
        select()
        limit.reject(tv.active!!)
        assertEquals(1440, select())
        limit.reject(tv.active!!)
        assertNull(select())
    }

    @Test fun onlyScaleWholeVideoWithoutInsets() {
        assertTrue(TvScalePass.fits(1920, 1080, 0, 0, 3840, 2160))
        assertTrue(TvScalePass.fits(1280, 720, 0, 0, 2560, 1440))
        assertFalse(TvScalePass.fits(1920, 1080, 0, 1, 3840, 2160))
        assertFalse(TvScalePass.fits(1920, 1080, 0, 0, 1920, 1080))
        assertFalse(TvScalePass.fits(2560, 1440, 0, 0, 3840, 2160))
    }
}
