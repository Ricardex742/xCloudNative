package org.webrtc

import org.junit.Assert.*
import org.junit.Test

class ImageLabPlanCacheTest {
    @Test fun appliedLabReusesTheSnapshotAndReportsFallbackInsteadOfRequestedScale() {
        val off = ImageLabPipeline.Applied.OFF
        val plan = ImageLabPlan.choose(1920, 1080, 1920, 1080, 2f, 4096, 1920L*1080*12, 2)!!
        val scaled = off.next(plan.width, plan.height, plan.scale, 35, false)
        assertEquals(3, scaled.level)
        assertEquals(1.25f, scaled.scale, 0f)
        assertSame(scaled, scaled.next(2400, 1350, 1.25f, 35, false))
        val neural = scaled.next(1920, 1080, 1f, 35, true)
        assertEquals(2, neural.level)
        val spatial = neural.next(1920, 1080, 1f, 35, false)
        assertEquals(1, spatial.level)
        assertFalse(spatial.neural)
        assertEquals(75, spatial.next(1920, 1080, 1f, 75, false).restoration)
        assertEquals(0, off.level)
    }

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

    @Test fun stageReservationCannotWrapIntoAnAffordablePlan() {
        assertNull(ImageLabPlan.choose(1920,1080,3840,2160,1f,4096,Long.MAX_VALUE,1))
        assertNull(ImageLabPlan.choose(Int.MAX_VALUE,Int.MAX_VALUE,1920,1080,1f,Int.MAX_VALUE,0,1))
        val exact = ImageLabPlan.LIMIT - 4L * (1920*1080 + 3840*2160)
        assertEquals(ImageLabPlan.LIMIT,ImageLabPlan.choose(1920,1080,3840,2160,1f,4096,exact,1)!!.bytes)
        assertNull(ImageLabPlan.choose(1920,1080,3840,2160,1f,4096,exact+1,1))
    }

    @Test fun oneDecisionPerStablePairOfLabBudgetsEvenWhenTheNeuralStageDoesNotFit() {
        val cache = ImageLabPlan.Cache()
        val pixels = 1920L*1080
        fun plan(w: Int, h: Int, fallback: Long=pixels*12) =
            cache.get(1920,1080,w,h,2f,4096,pixels*28,2,fallback)
        val spatial = checkNotNull(plan(2560,1440))
        assertTrue(cache.spatialFallback())
        assertEquals(1f,spatial.scale,0f)
        assertEquals(62_668_800L,spatial.bytes)
        repeat(600) { assertSame(spatial,plan(2560,1440)) }
        // Explicit neural processing is not optional. Never borrow its memory.
        assertNull(plan(2560,1440,-1))
        assertFalse(cache.spatialFallback())
        repeat(600) { assertNull(plan(3840,2160)) }
        assertFalse(cache.spatialFallback())
        val smaller = checkNotNull(plan(1920,1080))
        assertEquals(1.25f,smaller.scale,0f)
        assertTrue(cache.spatialFallback())
        val primary = cache.get(1280,720,1280,720,1f,4096,1280L*720*28,2,1280L*720*12)
        assertNotNull(primary)
        assertFalse(cache.spatialFallback())
    }

    @Test fun bothBudgetsMatchTheOldTwoStepChoiceAcrossResolutionScaleAndHistory() {
        val cache=ImageLabPlan.Cache()
        val sizes=listOf(1280 to 720,1920 to 1080,2560 to 1440,3840 to 2160)
        for ((iw,ih) in sizes.take(2)) for ((ow,oh) in sizes)
            for (scale in listOf(1f,1.25f,1.5f,2f)) for (history in listOf(false,true))
                for (limit in listOf(2048,4096)) for (fsr in listOf(false,true)) {
                    val pixels=iw.toLong()*ih
                    val spatial=pixels*(if (fsr) 12 else 8) + (if (history) pixels*4+64*36*4 else 0L)
                    val stages=if(fsr) 2 else 1
                    val primary=spatial+pixels*16
                    fun one(reserve: Long) = ImageLabPlan.choose(iw,ih,ow,oh,scale,limit,reserve,stages)
                    val full=one(primary)
                    val expected=full ?: one(spatial)
                    val result=cache.get(iw,ih,ow,oh,scale,limit,primary,stages,spatial)
                    assertEquals(expected?.bytes,result?.bytes)
                    assertEquals(expected?.scale,result?.scale)
                    assertEquals(expected?.width,result?.width)
                    assertEquals(expected?.height,result?.height)
                    assertEquals(full==null && expected!=null,cache.spatialFallback())
                }
    }
}
