package com.xcloud.tclnative

import com.xcloud.tclnative.renderer.FsrPerformanceGuard
import com.xcloud.tclnative.renderer.TreatmentBudget
import com.xcloud.tclnative.settings.*
import com.xcloud.tclnative.webrtc.StreamMetrics
import org.junit.Assert.*
import org.junit.Test

class TreatmentBudgetTest {
    @Test fun compactGradeKeepsColorAndSavesTheWiderSamplesBeforeDroppingTheEffect() {
        val preset=ImageTreatmentSettings(simpleSharpness=100,tone=SdrTone.CINEMA_BRIGHT)
        val full=TreatmentBudget(preset,FsrOutput.AUTO,false)
        assertTrue(full.toneDetail)
        for (light in listOf(full.forCompactVideo(),full.underMemoryPressure(),full.reduce(1080)!!.effective)) {
            assertFalse(light.toneDetail)
            assertEquals(preset,light.image)
            assertFalse(light.image.glOptions(light.toneDetail).toneDetail)
            assertTrue(light.image.glOptions(light.toneDetail).active())
            val colorOnly=light.reduce(1080)!!.effective
            assertEquals(preset.copy(simpleSharpness=0),colorOnly.image)
            assertFalse(colorOnly.reduce(1080)!!.effective.image.toneActive)
        }
        assertEquals(preset,full.image)
    }

    @Test fun memoryPressureLimitsOptionalBuffersAndKeepsBaseImageControls() {
        val requested = TreatmentBudget(
            ImageTreatmentSettings(neural = 60, temporal = 50, deband = 35), FsrOutput.UHD_4K, true)
        val limited = requested.underMemoryPressure()
        assertEquals(1080, limited.maxOutputHeight)
        assertEquals(requested.image.copy(neural = 0, temporal = 0), limited.image)
        assertTrue(limited.scaling)
        assertEquals(FsrOutput.UHD_4K, requested.output)
        assertEquals(2160, requested.maxOutputHeight)
    }

    @Test fun cutsAreProgressiveBoundedAndLeaveTheRequestedSettingsIntact() {
        val requested=ImageTreatmentSettings(ImageSharpening.RCAS_LUMA,100,100,100,100,50,100)
        var effective=TreatmentBudget(requested,FsrOutput.UHD_4K,true)
        val stages=mutableListOf<String>()
        repeat(16) {
            val height=if(effective.scaling) effective.maxOutputHeight else 1080
            effective.reduce(height)?.let { cut ->
                assertNotEquals(effective,cut.effective);stages+=cut.stage;effective=cut.effective
            }
        }
        assertEquals(listOf("temporal","output 1440p","output native","antialias","neural",
            "deband 25%","deband off","cleanup","chroma","scaling off","image treatment off"),stages)
        assertFalse(effective.image.active);assertFalse(effective.scaling)
        assertEquals(100,requested.neural);assertEquals(50,requested.temporal)
        assertNull(effective.reduce(1080))
    }

    @Test fun compactVideoKeepsSimpleSharpnessWhileReducingCostlyPassesAndOutput() {
        val image = ImageTreatmentSettings(sharpening = ImageSharpening.RCAS_LUMA, temporal = 50,
            neural = 80, antialias = 40, deband = 20, simpleSharpness = 100)
        val requested = TreatmentBudget(image, FsrOutput.UHD_4K, true)
        val compact = requested.forCompactVideo()
        assertEquals(1080, compact.maxOutputHeight)
        assertEquals(image.copy(temporal = 0, neural = 0, antialias = 0), compact.image)
        val withoutScaling = compact.copy(scaling = false, image = image.copy(temporal = 0, antialias = 0, neural = 0, deband = 0))
        val adaptiveOnly = withoutScaling.reduce(1080)!!.effective
        assertEquals(ImageTreatmentSettings(sharpening = ImageSharpening.RCAS_LUMA), adaptiveOnly.image)
        assertEquals(ImageTreatmentSettings(), adaptiveOnly.reduce(1080)?.effective?.image)
        assertEquals(2160, requested.maxOutputHeight)
    }
    @Test fun automaticTabletOutputCanBeReducedWithoutRepeatingTheSameCutForever() {
        val auto=TreatmentBudget(ImageTreatmentSettings(),FsrOutput.AUTO,true)
        val cut=auto.reduce(1440)!!
        assertEquals(1080,cut.effective.maxOutputHeight)
        assertEquals("output native",cut.stage)
        assertEquals("scaling off",cut.effective.reduce(1080)!!.stage)
    }
    @Test fun fortyFiveDrawsAgainstSixtyDecodedFramesTriggerButAThirtyFpsSourceDoesNot() {
        val sample=StreamMetrics(receivedVideoBytes=500000,packetLossPercent=0.0,intervalSeconds=1.0,decodedFrames=60)
        val slow=FsrPerformanceGuard()
        var triggered=false
        repeat(12) { if(slow.observe(it*1000L,(it+1L)*45,sample,true)!=null) triggered=true }
        assertTrue(triggered)
        val healthy=FsrPerformanceGuard()
        repeat(20) { assertNull(healthy.observe(it*1000L,(it+1L)*30,sample.copy(decodedFrames=30),true)) }
        val idle=FsrPerformanceGuard()
        repeat(20) { assertNull(idle.observe(it*1000L,(it+1L)*3,sample.copy(decodedFrames=3),true)) }
    }
    @Test fun gpuBackpressureMustNotHideBehindTheFallingDecoderFps() {
        val sample=StreamMetrics(receivedVideoBytes=500000,packetLossPercent=0.0,intervalSeconds=1.0,
            receivedFrames=60,decodedFrames=6,fps=6.0)
        val guard=FsrPerformanceGuard();var observed=false
        repeat(12) { if(guard.observe(it*1000L,(it+1L)*6,sample,true)!=null) observed=true }
        assertTrue(observed)
    }
}
