package com.xcloud.tclnative.renderer

import com.xcloud.tclnative.settings.FsrOutput
import org.junit.Assert.*
import org.junit.Test

class WideSourceTest {
    private fun panel(compact: Boolean = false, pressure: Boolean = false, full: Boolean = true) =
        SurfaceGeometry(2340,1080,VideoViewport(2340,1080),1080,2340,false,full,pressure,compact)

    @Test fun automaticKeepsDecodedGridInsideTheFullHdPixelBudget() {
        val limit = SurfaceOutputLimit()
        val geometry = panel()
        assertEquals(VideoViewport(2112,976), geometry.automaticTarget(2112,976,true,2160,limit,false))
        assertEquals(VideoViewport(2112,976), geometry.automaticTarget(2112,976,false,2160,limit,false))
        assertEquals(VideoViewport(1920,1080), geometry.automaticTarget(1920,1080,true,2160,limit,false))
        assertEquals(VideoViewport(1920,886), geometry.automaticTarget(1280,720,true,2160,limit,false))
        assertEquals(VideoViewport(2340,1080), geometry.target(FsrOutput.QHD_1440,2160,limit))
        assertEquals(VideoViewport(2304,1064), geometry.automaticTarget(2304,1064,true,2160,limit,true))
        assertEquals(VideoViewport(1920,886), geometry.automaticTarget(2304,1064,true,2160,limit,false))
        assertEquals(VideoViewport(1920,886), geometry.automaticTarget(2304,1064,true,1080,limit,true))
        assertEquals(VideoViewport(1920,886), geometry.automaticTarget(2560,1440,true,2160,limit,true))
    }

    @Test fun fallbackObeysMemoryWindowAndDriverLimits() {
        val limit = SurfaceOutputLimit()
        val small = VideoViewport(1920,886)
        for (surface in listOf(panel(compact=true),panel(pressure=true),panel(full=false)))
            assertEquals(small,surface.automaticTarget(2112,976,true,2160,limit,true))
        limit.reject(VideoViewport(2112,976))
        assertEquals(small,panel().automaticTarget(2112,976,true,2160,limit,true))
        limit.reject(small)
        assertNull(panel().automaticTarget(2112,976,true,2160,limit,true))
    }
}
