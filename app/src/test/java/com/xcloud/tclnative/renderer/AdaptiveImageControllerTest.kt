package com.xcloud.tclnative.renderer

import com.xcloud.tclnative.settings.ImageSupersampling
import com.xcloud.tclnative.webrtc.StreamMetrics
import org.junit.Assert.*
import org.junit.Test

class AdaptiveImageControllerTest {
    private val hd = 1280L*720
    private val full = 1920L*1080
    private val options = AdaptiveImageController.Options(true,true,true)

    @Test fun capacityAndCadenceGateUpgradesAndRollbackDoesNotOscillate() {
        val capacity=ToneLabController.Capacity(800,true)
        fun limit(blocked:Boolean=false)=AdaptiveImageController.ceiling(capacity,full,full,blocked)
        assertEquals(0,limit(true))
        assertEquals(0,AdaptiveImageController.ceiling(capacity.copy(gles3=false),hd,full,false))
        assertEquals(0,AdaptiveImageController.ceiling(capacity.copy(freeAboveThresholdMiB=128),hd,full,false))
        assertEquals(3,limit())
        val controller=AdaptiveImageController()
        val metrics=StreamMetrics(intervalSeconds=1.0, receivedVideoBytes=500000,
            receivedFrames=60, decodedFrames=60, packetLossPercent=0.0, decodeMs=6.0)
        var now=0L
        var sent=0L
        fun tick(count:Int,frames:Int=60,blocked:Boolean=false) {
            repeat(count) {
                now+=1000; sent+=frames
                controller.observe(now,sent,metrics,limit(blocked),60)
            }
        }
        tick(6);assertEquals(0,controller.level)
        tick(1);assertEquals(1,controller.level)
        tick(13);assertEquals(2,controller.level)
        tick(4,35);assertEquals(1,controller.level)
        tick(60);assertEquals(1,controller.level)
        tick(1,blocked=true);assertEquals(0,controller.level)
        tick(7);assertEquals(1,controller.level)
    }

    @Test fun plansKeepHeavyReconstructionPathsSeparate() {
        fun plan(input:Long=hd, scaling:Boolean=false, tone:Boolean=false, resolve:Boolean=false,
                 filters:Boolean=true)=AdaptiveImageController.plan(options.copy(filters=filters),3,input,full,tone,resolve,scaling)
        val labOnly=options.copy(filters=false,detail=false)
        assertEquals(listOf(0,25,35,50), (0..3).map { tier ->
            AdaptiveImageController.plan(labOnly,tier,full,full,false,false,false).restoration
        })
        assertEquals(75,plan(scaling=true).detail)
        assertEquals(0,plan(scaling=true).neural)
        assertEquals(50,plan().neural)
        assertEquals(0,plan().temporal)
        assertEquals(0,plan(resolve=true).neural)
        assertEquals(50,plan(full,true).temporal)
        assertEquals(0,plan(full,true,resolve=true).temporal)
        assertEquals(0,plan(full,true,filters=false).temporal)
        assertEquals(ImageSupersampling.X150,plan(filters=false).scale)
        assertEquals(50,plan(filters=false).restoration)
        assertEquals(ImageSupersampling.X125,plan(full).scale)
        assertEquals(AdaptiveImageController.OFF,plan(tone=true))
    }
}
