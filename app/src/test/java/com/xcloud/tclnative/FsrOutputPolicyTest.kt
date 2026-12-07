package com.xcloud.tclnative

import com.xcloud.tclnative.renderer.*
import com.xcloud.tclnative.settings.*
import org.junit.Assert.*
import org.junit.Test

class FsrOutputPolicyTest {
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
