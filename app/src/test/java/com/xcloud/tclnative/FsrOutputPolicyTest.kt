package com.xcloud.tclnative

import com.xcloud.tclnative.renderer.*
import com.xcloud.tclnative.settings.*
import org.junit.Assert.*
import org.junit.Test

class FsrOutputPolicyTest {
    @Test fun layoutSettingsAndDriverRefusalsConstrainTheSameTarget() {
        val fullHd = VideoViewport(1920, 1080)
        val qhd = VideoViewport(2560, 1440)
        val limit = SurfaceOutputLimit()
        fun surface(full: Boolean = true, low: Boolean = false, compact: Boolean = false) =
            SurfaceGeometry(1920, 1080, fullHd, 3840, 2160, true, full, low, compact)
        val tv = surface()
        assertTrue(tv.fitsFullHdSource(1920, 1080))
        assertFalse(tv.fitsFullHdSource(1280, 720))
        assertFalse(surface(full = false).fitsFullHdSource(1920, 1080))
        assertTrue(surface(low = true).constrainedTv)
        assertEquals(fullHd, surface(compact = true).target(FsrOutput.UHD_4K, 2160, limit))
        assertEquals(fullHd, surface(full = false).target(FsrOutput.UHD_4K, 2160, limit))
        assertEquals(qhd, tv.target(FsrOutput.UHD_4K, 1440, limit))
        limit.reject(VideoViewport(3840, 2160))
        assertEquals(qhd, tv.target(FsrOutput.UHD_4K, 2160, limit))
        assertEquals(fullHd, tv.target(FsrOutput.UHD_4K, 1080, limit))
        limit.reject(qhd)
        assertEquals(fullHd, surface().target(FsrOutput.UHD_4K, 2160, limit))
        limit.reject(fullHd)
        assertNull(tv.target(FsrOutput.AUTO, 1080, limit))
    }

    @Test fun portraitBudgetRoundsDownBeforeTheDriverLimitAndRejectsAnEmptyWindow() {
        val viewport = VideoViewport(1080, 2353)
        val portrait = SurfaceGeometry(1080, 2353, viewport, 1080, 2353, false, true, false, false)
        assertEquals(VideoViewport(720, 1568), portrait.target(FsrOutput.UHD_4K, 720, SurfaceOutputLimit()))
        val empty = SurfaceGeometry(0, 0, viewport, 1080, 2353, false, true, false, false)
        assertNull(empty.target(FsrOutput.AUTO, 2160, SurfaceOutputLimit()))
    }

    @Test fun largeTabletWindowLimitsTheBufferWhileTvUsesItsConfiguredOutput() {
        assertTrue(SurfaceMemoryBudget.applyLimit(2880, 1800, false))
        assertTrue(SurfaceMemoryBudget.applyLimit(2560, 1600, false))
        assertFalse(SurfaceMemoryBudget.applyLimit(2880, 1800, true))
        assertTrue(SurfaceMemoryBudget.applyLimit(3840, 2160, true, constrainedMemory = true))
        assertFalse(SurfaceMemoryBudget.applyLimit(1920, 1080, true, constrainedMemory = true))
        assertFalse(SurfaceMemoryBudget.applyLimit(3840, 2160, true, constrainedMemory = false))
        assertFalse(SurfaceMemoryBudget.applyLimit(2560, 1440, false))
        assertEquals(VideoViewport(1728, 1080), SurfaceMemoryBudget.cap(VideoViewport(2880, 1800)))
        assertEquals(VideoViewport(1728, 1080), SurfaceMemoryBudget.cap(VideoViewport(2560, 1600)))
        assertEquals(VideoViewport(1080, 1728), SurfaceMemoryBudget.cap(VideoViewport(1800, 2880)))
        assertEquals(VideoViewport(1280, 720), SurfaceMemoryBudget.cap(VideoViewport(1280, 720)))
    }
    @Test fun explicitQhdRequiresRoomForFourSurfaceBuffersAboveTheSystemThreshold() {
        val mib = 1024L * 1024
        val reserve = 4L * 2560 * 1440 * 4
        val threshold = 192 * mib
        val total = 2 * 1024 * mib
        assertTrue(SurfaceMemoryBudget.hasQhdHeadroom(total, threshold + reserve, threshold, false))
        assertFalse(SurfaceMemoryBudget.hasQhdHeadroom(total, threshold + reserve - 1, threshold, false))
        assertFalse(SurfaceMemoryBudget.hasQhdHeadroom(total, threshold + reserve, threshold, true))
        assertFalse(SurfaceMemoryBudget.hasQhdHeadroom(1024 * mib, threshold + reserve, threshold, false))
        assertFalse(SurfaceMemoryBudget.hasQhdHeadroom(total, reserve, 0, false))
    }
    private fun tv(mode: FsrOutput,w: Int=1920,h: Int=1080,viewport: VideoViewport=VideoViewport(w,h),pw: Int=3840,ph: Int=2160,full: Boolean=true)=
        FsrOutputPolicy.target(mode,w,h,viewport,pw,ph,true,full)
    @Test fun tcl1080UiCanRequest1440Or4kWithoutChangingTheLayoutOrSourceVideo() {
        assertEquals(VideoViewport(1920,1080),tv(FsrOutput.AUTO))
        assertEquals(VideoViewport(1920,1080),tv(FsrOutput.AUTO,w=3840,h=2160))
        assertEquals(VideoViewport(2560,1440),tv(FsrOutput.QHD_1440))
        assertEquals(VideoViewport(3840,2160),tv(FsrOutput.UHD_4K))
        assertTrue(org.webrtc.Fsr1Plan.create(1920,1080,3840,2160,8192,8192,23).active())
        assertTrue(org.webrtc.Fsr1Plan.create(1920,1080,2560,1440,8192,8192,23).active())
    }
    @Test fun aspectAndPhysicalOutputLimitsArePreservedAndNo4kBufferIsRequestedOn1080Tv() {
        assertEquals(VideoViewport(1920,1440),tv(FsrOutput.QHD_1440,viewport=VideoViewport(1440,1080)))
        assertEquals(VideoViewport(2880,2160),tv(FsrOutput.UHD_4K,viewport=VideoViewport(1440,1080)))
        assertEquals(VideoViewport(1920,1080),tv(FsrOutput.UHD_4K,pw=1920,ph=1080))
        assertEquals(VideoViewport(1920,1080),tv(FsrOutput.UHD_4K,pw=0,ph=0))
        assertEquals(VideoViewport(1920,1080),tv(FsrOutput.UHD_4K,full=false))
        assertNull(tv(FsrOutput.UHD_4K,w=0))
    }
    @Test fun automaticOnPhonesUsesTheWindowAndRotatedModesNeverGenerateOversizedBuffers() {
        assertEquals(VideoViewport(1452,684),FsrOutputPolicy.target(FsrOutput.AUTO,1452,684,VideoViewport(1452,684),720,1520,false))
        assertEquals(VideoViewport(1080,1920),FsrOutputPolicy.target(FsrOutput.UHD_4K,1080,1920,VideoViewport(1080,1920),1080,1920,false))
        assertEquals(VideoViewport(2160,3840),tv(FsrOutput.UHD_4K,w=1080,h=1920))
        assertEquals(VideoViewport(3840,2160),tv(FsrOutput.UHD_4K,pw=7680,ph=4320))
    }
    @Test fun automaticOnQhdPhoneLimitsFsrWorkWithoutChangingExplicitQhd() {
        val window=VideoViewport(2560,1440)
        assertEquals(VideoViewport(1920,1080),FsrOutputPolicy.target(FsrOutput.AUTO,2560,1440,window,1440,2560,false))
        assertEquals(window,FsrOutputPolicy.target(FsrOutput.QHD_1440,2560,1440,window,1440,2560,false))
    }
}
