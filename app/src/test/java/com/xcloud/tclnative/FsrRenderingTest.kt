package com.xcloud.tclnative

import com.xcloud.tclnative.renderer.AspectTransform
import com.xcloud.tclnative.renderer.AspectVideoDrawer
import com.xcloud.tclnative.settings.FsrMode
import org.junit.Assert.*
import org.junit.Test
import org.webrtc.*

class FsrRenderingTest {
    private val identity=floatArrayOf(1f,0f,0f,0f,0f,1f,0f,0f,0f,0f,1f,0f,0f,0f,0f,1f)
    private class Ordinary: RendererCommon.GlDrawer {
        var draws=0;var released=false;var matrix: FloatArray?=null
        private fun draw(m: FloatArray) { draws++;matrix=m.copyOf() }
        override fun drawOes(t: Int,m: FloatArray,fw: Int,fh: Int,x: Int,y: Int,w: Int,h: Int)=draw(m)
        override fun drawRgb(t: Int,m: FloatArray,fw: Int,fh: Int,x: Int,y: Int,w: Int,h: Int)=draw(m)
        override fun drawYuv(t: IntArray,m: FloatArray,fw: Int,fh: Int,x: Int,y: Int,w: Int,h: Int)=draw(m)
        override fun release() { released=true }
    }
    private class Upscaler(var succeeds: Boolean=true,var rejection: String?=null): FsrUpscaler {
        var width=0;var height=0;var sharpness=0;var saturation=0;var released=false;var calls=0
        var matrix: FloatArray?=null
        var configurations=0
        override fun configure(w: Int,h: Int,s: Int,c: Int) { configurations++;width=w;height=h;sharpness=s;saturation=c }
        private fun draw(m: FloatArray): Boolean { calls++;matrix=m.copyOf();return succeeds }
        override fun drawOes(t: Int,m: FloatArray,fw: Int,fh: Int,x: Int,y: Int,w: Int,h: Int)=draw(m)
        override fun drawRgb(t: Int,m: FloatArray,fw: Int,fh: Int,x: Int,y: Int,w: Int,h: Int)=draw(m)
        override fun drawYuv(t: IntArray,m: FloatArray,fw: Int,fh: Int,x: Int,y: Int,w: Int,h: Int)=draw(m)
        override fun diagnostics()="FSR test status"
        override fun failureReason()=rejection
        override fun release() { released=true }
    }
    @Test fun alternatingDecoderAndGeneratedTexturesReuseIndependentProgramsUntilRelease() {
        val instances = mutableListOf<Ordinary>()
        val drawers = TextureDrawers { Ordinary().also(instances::add) }
        val first = drawers.get(false)
        assertEquals(1, instances.size)
        repeat(90) {
            assertNotSame(first, drawers.get(true))
            assertSame(first, drawers.get(false))
        }
        assertEquals(2, instances.size)
        drawers.release()
        assertTrue(instances.all { it.released })
        assertNotSame(first, drawers.get(false))
        drawers.release()
    }

    @Test fun onlyTheLatestEditIsConfirmedOnceAndNeverByAnOlderDraw() {
        val drawer = AspectVideoDrawer(false, { Fsr1PipelineTest.testUpscaler(tv=true) }, Ordinary())
        drawer.fsrEnabled = true
        var confirmations = 0
        drawer.onNextImageDraw { fail("superseded edit") }
        drawer.onDraw = {
            drawer.onDraw = null
            drawer.onNextImageDraw { confirmations++ }
        }
        drawer.drawOes(1,identity,1920,1080,0,0,1920,1080)
        assertTrue(drawer.awaitingImageDraw)
        assertEquals(FsrUpscaler.Stage.PENDING, drawer.fsrStage())
        repeat(3) { drawer.drawRgb(1,identity,1920,1080,0,0,1920,1080) }
        assertEquals(1,confirmations)
        assertFalse(drawer.awaitingImageDraw)
        assertEquals(FsrUpscaler.Stage.RCAS, drawer.fsrStage())
        drawer.release()
    }

    @Test fun offUsesOnlyTheOrdinaryDrawerAndNeverCreatesGpuUpscalingResources() {
        val base=Ordinary();var factories=0
        val drawer=AspectVideoDrawer(false,{ factories++;Upscaler() },base)
        repeat(10) { drawer.drawRgb(1,identity,1280,720,0,0,1920,1080) }
        assertEquals(10,base.draws);assertEquals(0,factories);assertTrue(drawer.fsrDiagnostics().contains("desligado"))
        drawer.release();assertTrue(base.released)
    }
    @Test fun unchangedSettingsSkipConfigurationButNeverSkipADraw() {
        var fsr = Upscaler()
        val drawer = AspectVideoDrawer(false,{fsr},Ordinary()).apply { fsrEnabled=true }
        fun render(w: Int = 1920) = drawer.drawOes(1,identity,w,1080,0,0,1920,1080)
        repeat(60) { render() }
        assertEquals(1,fsr.configurations)
        assertEquals(60,fsr.calls)
        drawer.fsrSharpness = 75
        render()
        assertEquals(75,fsr.sharpness)
        render(1440)
        assertEquals(1440,fsr.width)
        drawer.automaticFilter = 25
        render(1440)
        assertEquals(4,fsr.configurations)
        drawer.fsrEnabled = false
        render(1440)
        assertTrue(fsr.released)
        fsr = Upscaler()
        drawer.fsrEnabled = true
        render(1440)
        assertEquals(1,fsr.configurations)
        drawer.treatment = drawer.treatment.copy(simpleSharpness=50)
        render(1440)
        assertEquals(2,fsr.configurations)
        drawer.release()
    }
    @Test fun activeFsrGetsTheImageControlsWithoutDrawingASecondUnsharpPass() {
        val base=Ordinary();val fsr=Upscaler()
        val drawer=AspectVideoDrawer(false,{fsr},base).apply { fsrEnabled=true;fsrSharpness=25;sharpness=100;saturation=125 }
        drawer.drawRgb(1,identity,1280,720,0,0,1920,1080)
        assertEquals(0,base.draws);assertEquals(25,fsr.sharpness);assertEquals(125,fsr.saturation)
        assertEquals(1280,fsr.width);assertEquals(720,fsr.height)
        assertArrayEquals(identity,fsr.matrix,0f)
        drawer.release();assertTrue(fsr.released);assertTrue(base.released)
    }
    @Test fun adaptiveSharpeningAloneUsesTheFsrDrawerWithoutAnImageTreatmentPipeline() {
        val fsr=Upscaler()
        val drawer=AspectVideoDrawer(false,{fsr},Ordinary(),treatmentFactory={ error("No separate filter needed") }).apply {
            fsrEnabled=true;fsrSharpness=25
            treatment=com.xcloud.tclnative.settings.ImageTreatmentSettings(sharpening=com.xcloud.tclnative.settings.ImageSharpening.RCAS_LUMA)
        }
        drawer.drawRgb(1,identity,1280,720,0,0,1920,1080)
        assertEquals(1,fsr.calls)
        assertEquals(25,fsr.sharpness)
        drawer.release()
    }
    @Test fun failedFsrDrawFallsBackForEveryInputTypeWithoutChangingTheTextureTransform() {
        val base=Ordinary();val fsr=Upscaler(false)
        val drawer=AspectVideoDrawer(false,{fsr},base).apply { fsrEnabled=true }
        drawer.drawOes(1,identity,1280,720,0,0,1920,1080)
        drawer.drawRgb(1,identity,1280,720,0,0,1920,1080)
        drawer.drawYuv(intArrayOf(1,2,3),identity,1280,720,0,0,1920,1080)
        assertEquals(3,base.draws);assertEquals(3,fsr.calls);assertArrayEquals(identity,base.matrix,0f)
    }
    @Test fun gpuRejectionRequestsOneSurfaceFallbackWhileNoUpscalingDoesNotDisableTheFilter() {
        val failures=mutableListOf<String>();val base=Ordinary();val fsr=Upscaler(false)
        val drawer=AspectVideoDrawer(false,{fsr},base) { failures.add(it) }.apply { fsrEnabled=true }
        drawer.drawRgb(1,identity,1920,1080,0,0,1920,1080)
        assertTrue(failures.isEmpty())
        fsr.rejection="limite de textura da GPU"
        repeat(3) { drawer.drawRgb(1,identity,1920,1080,0,0,3840,2160) }
        assertEquals(listOf("limite de textura da GPU"),failures);assertEquals(4,base.draws)
    }
    @Test fun performanceCounterTracksOnlySuccessfulFsrDrawsAcrossAllInputTypes() {
        val fsr=Upscaler();var count=0
        val drawer=AspectVideoDrawer(false,{fsr},Ordinary()).apply { fsrEnabled=true;onFsrDraw={count++} }
        drawer.drawOes(1,identity,1920,1080,0,0,3840,2160)
        drawer.drawRgb(1,identity,1920,1080,0,0,3840,2160)
        drawer.drawYuv(intArrayOf(1,2,3),identity,1920,1080,0,0,3840,2160)
        assertEquals(3,count)
        fsr.succeeds=false
        drawer.drawRgb(1,identity,1920,1080,0,0,3840,2160)
        drawer.fsrEnabled=false
        drawer.drawRgb(1,identity,1920,1080,0,0,3840,2160)
        assertEquals(3,count)
    }
    @Test fun returningToNativeReleasesFsrAndNewFailureIsReportedOnce() {
        val base = Ordinary()
        val initial = Upscaler()
        val rejected = Upscaler(false, "unsupported shader")
        val failures = mutableListOf<FsrMode>()
        val drawer = AspectVideoDrawer(false, { if (initial.released) rejected else initial }, base,
            onScaleFailure = { mode, _ -> failures.add(mode) }).apply { fsrEnabled = true }
        fun draw() = drawer.drawRgb(1,identity,1280,720,0,0,1920,1080)
        draw()
        assertEquals(1, initial.calls)
        drawer.fsrEnabled = false
        draw()
        assertTrue(initial.released)
        drawer.fsrEnabled = true
        repeat(2) { draw() }
        assertEquals(3, base.draws)
        assertEquals(listOf(FsrMode.FSR1), failures)
        drawer.release()
        assertTrue(rejected.released)
    }
    @Test fun stretchingUsesTheUncroppedSourceAndPreservesRotationMirroringAndOffsetsForFsr() {
        val base=Ordinary();val fsr=Upscaler(false)
        val drawer=AspectVideoDrawer(true,{fsr},base).apply {
            fsrEnabled=true;sourceWidth=1920;sourceHeight=1080;sourceAspect=16f/9;layoutAspect=4f/3
        }
        val transformed=floatArrayOf(0f,1f,0f,0f,-1f,0f,0f,0f,0f,0f,1f,0f,.8f,.1f,0f,1f)
        val expected=FloatArray(16);AspectTransform.undoCrop(transformed,16f/9,4f/3,expected)
        drawer.drawOes(1,transformed,1440,1080,0,0,2560,1920)
        assertEquals(1920,fsr.width);assertEquals(1080,fsr.height)
        assertArrayEquals(expected,fsr.matrix,.00001f);assertArrayEquals(expected,base.matrix,.00001f)
    }
    @Test fun planGuardsNoUpscalingGpuLimitsPrecisionAndWorkingStorageBeforeAllocation() {
        fun plan(iw: Int,ih: Int,ow: Int,oh: Int,max: Int=8192,precision: Int=23)=Fsr1Plan.create(iw,ih,ow,oh,max,max,precision)
        val fourK=plan(1920,1080,3840,2160)
        assertTrue(fourK.active());assertEquals(41_472_000L,fourK.workingBytes)
        assertTrue(fourK.workingBytes<=Fsr1Plan.MAX_BYTES)
        assertFalse(plan(1920,1080,1920,1080).active())
        assertFalse(plan(1920,1080,1280,720).active())
        assertFalse(plan(1280,720,1920,1080,1024).active())
        assertFalse(plan(1280,720,1920,1080,precision=10).active())
        assertFalse(plan(1280,720,7680,4320).active())
        assertFalse(plan(0,720,1920,1080).active())
        assertFalse(plan(Int.MAX_VALUE,Int.MAX_VALUE,Int.MAX_VALUE,Int.MAX_VALUE).active())
        val mixed=plan(2080,992,1920,1080)
        assertTrue(mixed.active());assertEquals(1920,mixed.inputWidth);assertEquals(992,mixed.inputHeight)
        assertEquals(0f,Fsr1Plan.rcasStrength(0),0f);assertEquals(.5f,Fsr1Plan.rcasStrength(50),0f)
        assertEquals(1f,Fsr1Plan.rcasStrength(100),0f)
    }
}
