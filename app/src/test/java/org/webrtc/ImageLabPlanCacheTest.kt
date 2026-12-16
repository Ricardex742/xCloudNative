package org.webrtc

import org.junit.Assert.*
import org.junit.Test

class ImageLabPlanCacheTest {
    @Test fun repeatsReuseThePlanAndTransitionsRecheckTheBudget() {
        val cache = ImageLabPlan.Cache()
        fun plan(w: Int=1920,h: Int=1080,ow: Int=1920,oh: Int=1080,scale: Float=1.5f,
                 max: Int=4096,reserved: Long=0,copies: Int=1) = cache.get(w,h,ow,oh,scale,max,reserved,copies)
        val normal = checkNotNull(plan())
        assertSame(normal,plan())
        assertNotSame(normal,plan(w=1280,h=720))
        assertEquals(1920,plan(ow=1280,oh=720)!!.width)
        assertEquals(1080,plan(scale=1f)!!.height)
        assertEquals(1f,plan(max=2048)!!.scale,0f)
        assertNull(plan(max=1024))
        assertEquals(1.5f,plan(reserved=30L*1024*1024)!!.scale,0f)
        assertEquals(1.25f,plan(reserved=30L*1024*1024,copies=2)!!.scale,0f)
        assertNull(plan(reserved=ImageLabPlan.LIMIT))
        assertEquals(normal.bytes,plan()!!.bytes)
    }
}
