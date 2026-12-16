package org.webrtc

import org.junit.Assert.*
import org.junit.Test

class TemporalResolvePlanTest {
    @Test fun doNotTradeAnExistingSpatialTierForHistory() {
        val hd=1920*1080
        fun plan(used:Long)=ImageLabPlan.choose(1920,1080,1920,1080,1.25f,4096,used,1)
        val regular=plan(8L*hd)
        val crowded=plan(40L*1024*1024)
        assertTrue(TemporalResolvePlan.fits(regular,1920,1080,1920,1080,false))
        assertFalse(TemporalResolvePlan.fits(regular,1920,1080,1920,1080,true))
        assertEquals(1.25f,crowded.scale,0f)
        assertFalse(TemporalResolvePlan.fits(crowded,1920,1080,1920,1080,false))
        assertFalse(TemporalResolvePlan.fits(null,1280,720,1920,1080,true))
        val larger=ImageLabPlan.choose(1920,1080,2560,1440,1f,4096,8L*hd,2)
        assertTrue(TemporalResolvePlan.fits(larger,1920,1080,2560,1440,true))
    }

    @Test fun noHistoryAcrossMissingOrIncompleteFramesAndGeometryChanges() {
        val pair=TemporalResolvePlan()
        fun reuse(w:Int=1280,ow:Int=1920,reset:Boolean=false)=pair.start(w,720,ow,1080,reset)
        assertFalse(reuse())
        assertFalse(reuse())
        pair.commit()
        assertTrue(reuse())
        pair.commit()
        assertFalse(reuse(ow=1918))
        pair.commit()
        assertFalse(reuse(w=1278,ow=1918))
        pair.commit()
        assertFalse(reuse(w=1278,ow=1918,reset=true))
        pair.commit()
        pair.reset()
        assertFalse(reuse(w=1278,ow=1918))
    }
}
