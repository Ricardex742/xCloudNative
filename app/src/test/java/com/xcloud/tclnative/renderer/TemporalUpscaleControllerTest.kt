package com.xcloud.tclnative.renderer

import com.xcloud.tclnative.webrtc.StreamMetrics
import org.junit.Assert.*
import org.junit.Test

class TemporalUpscaleControllerTest {
    private val controller=TemporalUpscaleController()
    private val metrics=StreamMetrics(intervalSeconds=1.0,receivedVideoBytes=500_000,receivedFrames=60,
        decodedFrames=60,packetLossPercent=0.0,decodeMs=8.0)
    private var time=0L
    private var frames=0L
    private fun tick(count:Int,fps:Int=60,eligible:Boolean=true,sample:StreamMetrics=metrics) {
        repeat(count) {
            time+=1000
            frames+=fps
            controller.observe(time,frames,sample,eligible,60)
        }
    }

    @Test fun needsStableFramesAndRollsBackBeforeLosingTheProfile() {
        tick(12,sample=metrics.copy(packetLossPercent=2.0))
        tick(8)
        assertFalse(controller.active)
        tick(1)
        assertTrue(controller.active)
        tick(3,42)
        assertFalse(controller.active)
        tick(40)
        assertFalse(controller.active)
        controller.reset()
        tick(9)
        assertTrue(controller.active)
        tick(3,sample=metrics.copy(packetLossPercent=8.0))
        assertFalse(controller.active)
        tick(9)
        assertTrue(controller.active)
        tick(1,eligible=false)
        assertFalse(controller.active)
        tick(8)
        assertFalse(controller.active)
    }

    @Test fun preservesResolutionAndDoesNotStackOnWeakOrBusyDevices() {
        fun supported(ram:Long=512,gles:Boolean=true,compact:Boolean=false,limited:Boolean=false,
                      generating:Boolean=false,src:Long=1280L*720,dst:Long=1920L*1080,
                      lab:Boolean=false,scaler:Boolean=true)=TemporalUpscaleController.supported(
            ToneLabController.Capacity(ram,gles),compact,limited,generating,src,dst,lab,scaler)
        assertTrue(supported())
        assertTrue(supported(lab=true,scaler=false,src=1920L*1080))
        assertFalse(supported(src=1920L*1080))
        assertFalse(supported(compact=true))
        assertFalse(supported(ram=-1))
        assertFalse(supported(ram=383))
        assertFalse(supported(gles=false))
        assertFalse(supported(limited=true))
        assertFalse(supported(generating=true))
        assertFalse(supported(dst=3840L*2160))
        assertFalse(supported(lab=true,dst=720L*480))
    }
}
