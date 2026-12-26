package org.webrtc

import android.opengl.GLES20
import com.xcloud.tclnative.renderer.AspectVideoDrawer
import com.xcloud.tclnative.settings.ImageLabSettings
import com.xcloud.tclnative.settings.ImageTreatmentSettings
import com.xcloud.tclnative.settings.SdrTone
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.webrtc.FsrUniformTest.RecordingGl as Gl

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], shadows = [FsrUniformTest.RecordingGl::class])
class ImageDrawCostTest {
    private val matrix = FloatArray(16) { if (it % 5 == 0) 1f else 0f }
    private val context get() = RuntimeEnvironment.getApplication()

    @Test fun onlyChangedAxesAreUploadedEvenWhenTheMatrixIsReused() {
        val color = TreatmentShaderDrawer(context, true)
        color.configure(TreatmentOptions(0,0,0,0,0,0,0,1,75,false), 100,100,0,100,true)
        val light = ImageAdjustmentDrawer()
        for (drawer in listOf<RendererCommon.GlDrawer>(color,light)) {
            fun draw(w: Int = 1920, h: Int = 1080, rgb: Boolean = false): List<String> {
                Gl.writes.clear()
                light.configure(100,100,w,h)
                if (rgb) drawer.drawRgb(43,matrix,w,h,0,0,1920,1080)
                else drawer.drawOes(42,matrix,w,h,0,0,1920,1080)
                return Gl.writes.filter { it == "step_x" || it == "step_y" }
            }
            val both = listOf("step_x","step_y")
            assertEquals(both,draw())
            repeat(60) { assertTrue(draw().isEmpty()) }
            matrix[12] += .125f
            assertTrue(draw().isEmpty())
            matrix[5] *= -1f
            assertEquals(listOf("step_y"),draw())
            matrix[0] *= .92f
            assertEquals(listOf("step_x"),draw())
            matrix[0] = 0f; matrix[1] = 1f; matrix[4] = -1f; matrix[5] = 0f
            assertEquals(both,draw())
            // Leaving the TV grid relinks the specialized color program.
            assertEquals(if (drawer === color) both else listOf("step_x"),draw(w=1440))
            assertEquals(listOf("step_x"),draw(w=1280))
            assertEquals(listOf("step_y"),draw(1280,720))
            assertEquals(both,draw(1280,720,rgb=true))
            assertTrue(draw(1280,720,rgb=true).isEmpty())
            drawer.release()
            matrix.indices.forEach { matrix[it] = if (it % 5 == 0) 1f else 0f }
        }
    }

    @Test fun sceneMeterUpdatesTimeAndHistoryEverySampleButOnlyResendsChangedAxes() {
        val meter = SceneLuminance(context,true)
        fun sample(id: Int): Set<String> {
            Gl.writes.clear()
            meter.measure(ImageTreatmentPipeline.Input.OES,id,null,matrix,1920,1080,id*100_000_000L)
            return Gl.writes.toSet()
        }
        assertTrue(sample(1).containsAll(listOf("previous_scene","scene_x","scene_y","response")))
        val previous = meter.texture()
        assertEquals(setOf("response"),sample(2))
        assertNotEquals(previous,meter.texture())
        matrix[5] = -1f
        assertEquals(setOf("scene_y","response"),sample(3))
        meter.release()
    }

    @Test fun pointSamplingRequiresAnExactNativeTvGridAndAnActiveFinish() {
        for (tv in listOf(false,true)) {
            val fsr = Fsr1Drawer(context,tv)
            fsr.configure(1920,1080,0,100)
            assertFalse(fsr.alignedRcas(1920,1080,0,0,1920,1080))
            fsr.setSimpleSharpness(50)
            assertEquals(tv,fsr.alignedRcas(1920,1080,0,0,1920,1080))
            assertFalse(fsr.alignedRcas(1920,1080,1,0,1920,1080))
            for ((w,h) in listOf(1918 to 1080,1920 to 1079,1280 to 720,2560 to 1440)) {
                assertFalse(fsr.alignedRcas(1920,1080,0,0,w,h))
                fsr.configure(w,h,100,100)
                assertFalse(fsr.alignedRcas(1920,1080,0,0,1920,1080))
                assertFalse(fsr.alignedRcas(w,h,0,0,w,h))
                fsr.configure(1920,1080,100,100)
            }
            fsr.release()
            assertFalse(fsr.alignedRcas(1920,1080,0,0,1920,1080))
        }
    }

    @Test fun colorPlusRcasSharesTheTargetAndOnlyChangesThePrivateTextureFilterOnTransitions() {
        val pipeline = ImageTreatmentPipeline(context,true)
        val fsr = Fsr1Drawer(context,true)
        fsr.configure(1920,1080,100,100)
        fsr.setTreatmentFinishing(1,false)
        pipeline.configure(TreatmentOptions(1,0,0,0,0,0,0,3,100,false),100,100,0,100,100)
        // GLES object names are unsigned and may set the Java sign bit.
        val output = Int.MIN_VALUE + 927
        Gl.framebuffer = output
        fun draw(x: Int = 0) {
            Gl.queries.clear()
            Gl.filters.clear()
            Gl.targets.clear()
            assertTrue(pipeline.draw(ImageTreatmentPipeline.Input.OES,9001,null,matrix,1920,1080,1920,1080,
                x,0,1920,1080,fsr,false))
            assertTrue(fsr.diagnostics(),pipeline.didScaleThisFrame())
            assertEquals(output,Gl.framebuffer)
            assertEquals(output,Gl.targets.last())
            assertTrue(Gl.targets[Gl.targets.lastIndex-1] != output)
        }
        draw()
        val intermediate = Gl.filters.first().first
        assertTrue(intermediate != 9001 && intermediate > 0)
        assertEquals(List(2) { intermediate to GLES20.GL_NEAREST },Gl.filters)
        repeat(3) {
            draw()
            assertTrue(Gl.filters.isEmpty())
            assertEquals(1,Gl.queries.count { it == GLES20.GL_FRAMEBUFFER_BINDING })
            assertEquals(1,Gl.queries.count { it == GLES20.GL_VIEWPORT })
            assertEquals(1,Gl.queries.count { it == GLES20.GL_ACTIVE_TEXTURE })
            assertFalse(GLES20.GL_SCISSOR_BOX in Gl.queries)
        }
        draw(x=1)
        assertEquals(List(2) { intermediate to GLES20.GL_LINEAR },Gl.filters)
        draw()
        assertEquals(List(2) { intermediate to GLES20.GL_NEAREST },Gl.filters)
        pipeline.configureComparison(2)
        draw()
        assertEquals(List(2) { intermediate to GLES20.GL_LINEAR },Gl.filters)
        assertEquals(2,Gl.queries.count { it == GLES20.GL_FRAMEBUFFER_BINDING })
        assertTrue(GLES20.GL_SCISSOR_BOX in Gl.queries)
        pipeline.configureComparison(0)
        draw()
        assertEquals(List(2) { intermediate to GLES20.GL_NEAREST },Gl.filters)
        // A later standalone draw must capture the new destination independently.
        Gl.framebuffer = 931
        assertTrue(fsr.drawRgb(47,matrix,1920,1080,0,0,1920,1080))
        assertEquals(931,Gl.framebuffer)
        pipeline.release()
        fsr.release()
    }

    @Test fun rejectedRcasRestoresLinearSamplingAndTheDestinationForTheSameFrame() {
        val pipeline = ImageTreatmentPipeline(context,true)
        val fsr = Fsr1Drawer(context,true)
        fsr.configure(1920,1080,100,100)
        pipeline.configure(TreatmentOptions(1,0,0,0,0,0,0,3,100,false),100,100,0,100,100)
        Gl.framebuffer = 931
        Gl.failTarget = Gl.framebuffer
        Gl.failuresLeft = 2 // Direct RCAS and its single compatibility retry.
        Gl.filters.clear()
        Gl.targets.clear()
        assertTrue(pipeline.draw(ImageTreatmentPipeline.Input.OES,9001,null,matrix,1920,1080,1920,1080,
            0,0,1920,1080,fsr,false))
        assertEquals(0,Gl.failuresLeft)
        assertFalse(pipeline.didScaleThisFrame())
        assertEquals(3,Gl.targets.count { it == 931 })
        assertEquals(931,Gl.framebuffer)
        val intermediate = Gl.filters.first { it.second == GLES20.GL_NEAREST }.first
        assertEquals(List(2) { intermediate to GLES20.GL_LINEAR },Gl.filters.takeLast(2))
        pipeline.release()
        fsr.release()
    }

    @Test fun repeatedSettingsKeepLiveEditsComparisonLabAndRecreationWorking() {
        val drawer = AspectVideoDrawer(false, treatmentFactory = { ImageTreatmentPipeline(context,true) })
        val hdr = ImageTreatmentSettings(tone=SdrTone.HDR, toneIntensity=75, simpleSharpness=100)
        drawer.treatment = hdr
        fun draw(): List<String> {
            Gl.writes.clear()
            drawer.drawOes(99,matrix,1920,1080,0,0,1920,1080)
            return Gl.writes
        }
        assertTrue("tone_amount" in draw())
        assertFalse("tone_amount" in draw())
        drawer.brightness = 20
        assertTrue("brightness" in draw())
        drawer.automaticFilter = 25
        assertTrue("auto_filter" in draw())
        drawer.treatment = hdr.copy(toneIntensity=100)
        assertTrue("tone_amount" in draw())
        val lab = ImageLabSettings(enabled=true,restoration=35)
        drawer.configureLab(lab,1,0)
        draw()
        assertEquals(35,drawer.effectiveLab()?.restoration)
        drawer.configureLab(lab.copy(restoration=50),1,0)
        draw()
        assertEquals(50,drawer.effectiveLab()?.restoration)
        drawer.configureLab(lab,1,1)
        draw()
        assertEquals(0,drawer.effectiveLab()?.level)
        drawer.configureLab(ImageLabSettings(),0,0)
        drawer.treatment = ImageTreatmentSettings()
        draw()
        drawer.treatment = hdr
        assertTrue("tone_amount" in draw())
        drawer.release()
    }

    @Test fun adaptiveAndManualSharpnessShareOnePassAndOnlyRefreshWeightsOnChange() {
        val pipeline = ImageTreatmentPipeline(context,true)
        val options = TreatmentOptions(1,0,0,0,0,0,0)
        Gl.framebuffer = 803
        fun draw(adaptive: Int, manual: Int, updated: Boolean) {
            Gl.writes.clear()
            Gl.targets.clear()
            Gl.queries.clear()
            pipeline.configure(options,adaptive,100,0,100,manual)
            assertTrue(pipeline.draw(ImageTreatmentPipeline.Input.OES,991,null,matrix,1920,1080,
                1920,1080,0,0,1920,1080,null,false))
            assertEquals(listOf(803),Gl.targets)
            assertEquals(0L,pipeline.estimatedTargetBytes())
            assertEquals(updated,"light_params" in Gl.writes)
            assertFalse(GLES20.GL_FRAMEBUFFER_BINDING in Gl.queries)
            assertFalse(GLES20.GL_SCISSOR_TEST in Gl.queries)
            assertFalse(GLES20.GL_BLEND in Gl.queries)
            assertTrue(GLES20.GL_ACTIVE_TEXTURE in Gl.queries && GLES20.GL_VIEWPORT in Gl.queries)
        }
        draw(50,0,true)
        assertEquals(.5f to 0f,Gl.lightParams)
        draw(50,0,false)
        draw(50,100,true)
        assertEquals(.5f to (2f/3f),Gl.lightParams)
        draw(100,100,true)
        assertEquals(1f to .5f,Gl.lightParams)
        draw(100,100,false)
        assertEquals(1,Gl.programs.size)
        pipeline.release()
        assertTrue(Gl.programs.isEmpty())
    }

    @Test fun advancedSpatialControlsReuseOnePassUntilHistoryOrComparisonIsNeeded() {
        val pipeline=ImageTreatmentPipeline.forVideoSurface(context,true,true)
        Gl.framebuffer=731
        fun draw() {
            Gl.queries.clear()
            Gl.targets.clear()
            assertTrue(pipeline.draw(ImageTreatmentPipeline.Input.OES,44,null,matrix,1920,1080,
                1920,1080,0,0,1920,1080,null,false))
            assertEquals(731,Gl.framebuffer)
        }
        try {
            for (mask in 1..15) {
                fun strength(bit:Int)=if (mask and bit==0) 0 else 75
                val o=TreatmentOptions(0,strength(1),strength(2),strength(4),strength(8),0,0)
                pipeline.configure(o,100,100,0,100,0)
                repeat(3) {
                    draw()
                    assertEquals(listOf(731),Gl.targets)
                    assertTrue(Gl.queries.isEmpty())
                }
            }
            pipeline.configureComparison(2)
            draw()
            assertTrue(GLES20.GL_FRAMEBUFFER_BINDING in Gl.queries)
            assertTrue(Gl.targets.size>=2)
            pipeline.configureComparison(0)
            pipeline.configure(TreatmentOptions(0,0,50,0,0,25,0),100,100,0,100,0)
            draw()
            assertTrue(GLES20.GL_FRAMEBUFFER_BINDING in Gl.queries)
        } finally { pipeline.release() }
    }

    @Test fun dedicatedTvSurfaceAvoidsDriverQueriesOnSteadyNativeDraws() {
        val pipeline=ImageTreatmentPipeline.forVideoSurface(context,true,true)
        val fsr=Fsr1Drawer.forVideoSurface(context,true)
        fsr.configure(1920,1080,100,100)
        fsr.setSimpleSharpness(100)
        fsr.setTreatmentFinishing(1,false)
        fsr.setAutomaticFilter(20)
        pipeline.configure(TreatmentOptions(1,0,0,0,0,0,0),100,100,0,100,100)
        Gl.framebuffer=730
        assertTrue(fsr.drawOes(37,matrix,1920,1080,0,0,1920,1080))
        repeat(60) {
            Gl.queries.clear()
            Gl.targets.clear()
            assertTrue(pipeline.draw(ImageTreatmentPipeline.Input.OES,44,null,matrix,1920,1080,
                1920,1080,0,0,1920,1080,null,false))
            assertTrue(fsr.drawOes(37,matrix,1920,1080,0,0,1920,1080))
            assertEquals(listOf(730,730),Gl.targets)
            assertTrue(Gl.queries.toString(),Gl.queries.isEmpty())
        }
        // A resize needs an intermediate, and must switch back to its actual target.
        Gl.queries.clear()
        assertTrue(fsr.drawOes(37,matrix,1920,1080,0,0,2560,1440))
        assertTrue(GLES20.GL_FRAMEBUFFER_BINDING in Gl.queries)
        assertEquals(730,Gl.framebuffer)
        assertEquals(730,Gl.targets.last())
        Gl.queries.clear()
        assertTrue(fsr.drawOes(37,matrix,1920,1080,0,0,1920,1080))
        assertTrue(Gl.queries.isEmpty())
        assertEquals(730,Gl.targets.last())
        fsr.release()
        pipeline.release()
    }

    @Test fun nativeTvCompatibilityRetrySavesTheTargetBeforeTheIntermediatePass() {
        val fsr=Fsr1Drawer.forVideoSurface(context,true)
        fsr.configure(1920,1080,100,100)
        Gl.framebuffer=732
        Gl.targets.clear()
        Gl.queries.clear()
        Gl.failTarget=732
        Gl.failuresLeft=1
        assertTrue(fsr.drawOes(73,matrix,1920,1080,0,0,1920,1080))
        assertEquals(0,Gl.failuresLeft)
        assertEquals(732,Gl.framebuffer)
        assertEquals(732,Gl.targets.last())
        assertEquals(1,Gl.queries.count { it==GLES20.GL_FRAMEBUFFER_BINDING })
        assertEquals(2,fsr.lastPassCount())
        fsr.release()
    }
}
