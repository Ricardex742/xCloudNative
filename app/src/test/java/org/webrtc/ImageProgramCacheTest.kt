package org.webrtc

import com.xcloud.tclnative.renderer.AspectVideoDrawer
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
class ImageProgramCacheTest {
    private val matrix = FloatArray(16) { if (it % 5 == 0) 1f else 0f }
    private val context get() = RuntimeEnvironment.getApplication()

    // The first Robolectric draw may spend longer than the live 200 ms reset
    // threshold loading classes. Model consecutive frames independently of host load.
    private val lastFrame = ImageTreatmentPipeline::class.java.getDeclaredField("lastFrameNs").apply {
        isAccessible = true
    }
    private fun nextFrame(pipeline: ImageTreatmentPipeline) {
        lastFrame.setLong(pipeline,System.nanoTime()-16_666_666L)
    }

    @Test fun uhdUsesOneTableAndCanRejectARefreshWithoutLosingTheFrame() {
        val pipeline = ImageTreatmentPipeline.forVideoSurface(context,true,true)
        val destination = 803
        val previous = Gl.framebuffer
        Gl.framebuffer = destination
        Gl.halfLinear = true
        try {
            pipeline.setUhdSource(true)
            pipeline.configureLabResidual(76)
            fun draw(tone: Int) {
                Gl.targets.clear()
                pipeline.configure(TreatmentOptions(0,0,0,0,0,0,0,tone,100,false),0,100,0,100,100)
                assertTrue(pipeline.draw(ImageTreatmentPipeline.Input.OES,991,null,matrix,1920,1080,
                    1920,1080,0,0,1920,1080,null,false))
                assertEquals(destination,Gl.targets.last())
                assertEquals(destination,Gl.framebuffer)
                assertNull(pipeline.failureReason())
            }
            draw(TreatmentOptions.TONE_CINEMA_BRIGHT)
            assertEquals(3,Gl.targets.size)
            val table = Gl.targets[1]
            assertNotEquals(destination,table)
            assertEquals(TvGradeTable.BYTES,pipeline.estimatedTargetBytes())
            assertTrue(pipeline.programDiagnostics().contains("/axis/table"))
            val textures = Gl.textures.toSet()
            draw(TreatmentOptions.TONE_CINEMA_DARK)
            assertEquals(table,Gl.targets[1])
            assertEquals(textures,Gl.textures)
            Gl.failTarget = table
            Gl.failuresLeft = 1
            draw(TreatmentOptions.TONE_CINEMA_BRIGHT)
            assertEquals(0,Gl.failuresLeft)
            assertEquals(0L,pipeline.estimatedTargetBytes())
            assertFalse(pipeline.programDiagnostics().contains("/axis/table"))
            draw(TreatmentOptions.TONE_CINEMA_DARK)
            assertFalse(table in Gl.targets)
        } finally {
            Gl.halfLinear = false
            Gl.failTarget = -1
            Gl.failuresLeft = 0
            pipeline.release()
            Gl.framebuffer = previous
        }
    }

    @Test fun inlineRestorationReusesTheSameProgramAndTargetsAndClearsOnBypass() {
        val drawer = AspectVideoDrawer(false,fsrFactory={ Fsr1Drawer(context,true) },
            treatmentFactory={ ImageTreatmentPipeline(context,true) })
        try {
            val settings = com.xcloud.tclnative.settings.ImageLabSettings()
            for (fsr in listOf(false,true)) {
                drawer.fsrEnabled = fsr
                drawer.fsrSharpness = 100
                drawer.treatment = if (fsr) ImageTreatmentSettings(
                    sharpening=com.xcloud.tclnative.settings.ImageSharpening.RCAS_LUMA)
                    else ImageTreatmentSettings(tone=SdrTone.CINEMA_BRIGHT,toneIntensity=100,simpleSharpness=100)
                fun frame(strength: Int) {
                    drawer.configureLab(settings,0,0,strength)
                    drawer.drawOes(453,matrix,1920,1080,0,0,1920,1080)
                    assertEquals(strength,drawer.effectiveResidual())
                    assertEquals(strength/100f, Gl.floats.getValue(Gl.currentProgram to "lab_residual"),0f)
                }
                frame(0)
                val programs = Gl.programs.toSet()
                val textures = Gl.textures.toSet()
                repeat(6) {
                    frame(12)
                    frame(0)
                    assertEquals(programs,Gl.programs)
                    assertEquals(textures,Gl.textures)
                }
            }
        } finally { drawer.release() }
    }

    @Test fun cinemaSharesOnlyEquivalentNativeAndEconomyPrograms() {
        fun exercise(intensity: Int, cleanup: Int, separate: Boolean, route: String) {
            val filter = TreatmentShaderDrawer(context,true)
            val known = mutableSetOf<Int>()
            try {
                filter.setAutomaticFilter(cleanup)
                repeat(10) { cycle ->
                    for (eco in listOf(false,true)) for (tone in 1..3) {
                        filter.configure(TreatmentOptions(0,0,0,0,0,0,0,tone,intensity,false),100,100,0,100,true)
                        filter.setEconomyFinish(eco)
                        filter.drawOes(700,matrix,1920,1080,0,0,1920,1080)
                        if (tone != 1) assertEquals((tone-2).toFloat(),Gl.floats.getValue(Gl.currentProgram to "night"),0f)
                        if (cycle == 0 && tone != 3 && (!eco || separate)) assertTrue(known.add(Gl.currentProgram))
                        else assertTrue(Gl.currentProgram in known)
                    }
                }
                val count = if (separate) 4 else 2
                assertEquals(count,known.size)
                assertTrue(filter.diagnostics("test").contains("last=OES/native/cinema/$route"))
                assertTrue(filter.diagnostics("test").contains("misses=$count reuses=${40-count}"))
                filter.trim()
                assertEquals(setOf(Gl.currentProgram),Gl.programs)
            } finally {
                filter.release()
            }
            assertTrue(Gl.programs.isEmpty())
        }
        // Paused cleanup and economy now use identical code at partial
        // and full strength. Only positive cleanup needs another pair.
        exercise(100,0,false,"peak/axis")
        exercise(100,20,true,"peak/axis")
        exercise(99,0,false,"slider")
        exercise(25,20,true,"slider")
        exercise(25,0,false,"slider")
    }

    @Test fun peakOnlyUsesAlignedTapsWhenTheMatrixPreservesBothAxes() {
        val filter = TreatmentShaderDrawer(context,true)
        filter.setAutomaticFilter(20)
        fun draw(tone: Int, amount: Int = 100): Int {
            filter.configure(TreatmentOptions(0,0,0,0,0,0,0,tone,amount,false),100,100,0,100,true)
            filter.drawOes(700,matrix,1920,1080,0,0,1920,1080)
            return Gl.currentProgram
        }
        val bright = draw(2)
        assertTrue(filter.diagnostics("test").contains("last=OES/native/cinema/peak/axis"))
        matrix[0] = -.85f
        matrix[12] = .92f
        assertEquals(bright,draw(3))
        matrix[1] = .125f
        val rotated = draw(3)
        assertNotEquals(bright,rotated)
        matrix[1] = 0f
        matrix[4] = .125f
        assertEquals(rotated,draw(2))
        matrix[4] = 0f
        assertEquals(bright,draw(2))
        val partial = draw(2,99)
        assertNotEquals(bright,partial)
        assertEquals(partial,draw(3,25))
        assertEquals(.25f,Gl.floats.getValue(partial to "tone_amount"),0f)
        assertNotEquals(partial,run {
            filter.configure(TreatmentOptions(0,0,0,0,0,0,0,3,25,false),100,110,0,100,true)
            filter.drawOes(700,matrix,1920,1080,0,0,1920,1080)
            Gl.currentProgram
        })
        assertEquals(partial,draw(2,50))
        val hdr = draw(1)
        assertTrue(filter.diagnostics("test").contains("last=OES/native/grade/peak/axis"))
        assertNotEquals(bright,hdr)
        filter.release()
    }

    @Test fun tvReusesPositiveCleanupStrengthsAndCanResumeAfterManualDisable() {
        val filter = TreatmentShaderDrawer(context,true,3)
        fun draw(amount: Int): Int {
            filter.configure(TreatmentOptions(0,0,0,0,0,0,0,2,50,false),50,100,0,100,true)
            filter.setAutomaticFilter(amount)
            filter.drawOes(700,matrix,1920,1080,0,0,1920,1080)
            return Gl.currentProgram
        }
        val active = draw(20)
        assertEquals(active,draw(40))
        val paused = draw(0)
        assertNotEquals(active,paused)
        assertEquals(active,draw(15))
        assertEquals(.15f,Gl.floats.getValue(active to "auto_filter"),.0001f)
        assertEquals(paused,draw(0))
        filter.release()
    }

    @Test fun compactCacheEvictsTheLeastRecentSourceAndUploadsChangesOnAHistoricalProgram() {
        val filter = TreatmentShaderDrawer(context,true,3)
        fun draw(tone: Int, intensity: Int = 55, rgb: Boolean = false): Int {
            filter.configure(TreatmentOptions(0,0,0,0,0,0,0,tone,intensity,false),50,100,0,100,true)
            Gl.writes.clear()
            if (rgb) filter.drawRgb(83,matrix,1920,1080,0,0,1920,1080)
            else filter.drawOes(85,matrix,1920,1080,0,0,1920,1080)
            return Gl.currentProgram
        }
        val hdr = draw(1)
        val bright = draw(2)
        val generated = draw(1,rgb=true)
        assertNotEquals(hdr,generated)
        matrix[5] = -1f
        assertEquals(hdr,draw(1,85))
        assertTrue("step_y" in Gl.writes)
        assertFalse("step_x" in Gl.writes)
        assertEquals(.85f,Gl.floats.getValue(hdr to "tone_amount"),.0001f)
        val dark = draw(3,rgb=true)
        assertEquals(setOf(hdr,generated,dark),Gl.programs)
        assertNotEquals(bright,draw(2))
        assertFalse(generated in Gl.programs)
        filter.release()
        assertTrue(Gl.programs.isEmpty())
    }

    @Test fun thermalModeOriginalAndFsrReturnWithoutRecompilingOrKeepingFrameTextures() {
        var engines=0
        var scalers=0
        val drawer = AspectVideoDrawer(false,fsrFactory={ scalers++; Fsr1Drawer(context,true) },
            treatmentFactory={ engines++; ImageTreatmentPipeline(context,true) })
        fun draw(tone: SdrTone, scale: Boolean, economy: Boolean = false) {
            drawer.fsrEnabled = scale
            drawer.economyFinish = economy
            drawer.treatment = if (tone == SdrTone.OFF) ImageTreatmentSettings() else
                ImageTreatmentSettings(tone=tone,toneIntensity=100,simpleSharpness=100)
            drawer.drawOes(453,matrix,1920,1080,0,0,1920,1080)
            if (scale) assertEquals(FsrUpscaler.Stage.RCAS,drawer.fsrStage())
        }
        var warm = emptySet<Int>()
        repeat(8) { cycle ->
            draw(SdrTone.HDR,false)
            draw(SdrTone.HDR,false,true)
            draw(SdrTone.CINEMA_DARK,true)
            assertTrue(Gl.textures.size >= 3)
            draw(SdrTone.OFF,false)
            assertEquals("Treatment: off",drawer.treatmentDiagnostics())
            assertEquals(FsrUpscaler.Stage.OFF,drawer.fsrStage())
            assertTrue(Gl.textures.isEmpty())
            if (cycle==0) warm=Gl.programs.toSet() else assertEquals(warm,Gl.programs)
        }
        assertEquals(1,engines)
        assertEquals(1,scalers)
        drawer.onMemoryPressure()
        assertEquals(warm,Gl.programs)
        draw(SdrTone.OFF,false)
        assertEquals(1,Gl.programs.size) // Only the stock original-video program.
        assertFalse(drawer.hasImagePrograms)
        draw(SdrTone.HDR,true)
        assertEquals(2,engines)
        assertEquals(2,scalers)
        assertTrue(drawer.treatmentDiagnostics().contains("limit=1"))
        draw(SdrTone.OFF,false)
        assertTrue(Gl.textures.isEmpty())
        assertEquals(1,Gl.programs.size)
        drawer.release()
        assertTrue(Gl.programs.isEmpty())
    }

    @Test fun labRetiresUnusedScratchAndKeepsSeparateOutputPrograms() {
        val pipeline = ImageTreatmentPipeline(context,true)
        val frameBytes=1920L*1080*4
        fun draw(tone:Int, cleanup:Int, restoration:Int):Long {
            pipeline.configure(TreatmentOptions(0,0,cleanup,0,0,0,0,tone,100,false),100,100,0,100,100)
            pipeline.configureLab(true,restoration,1,1f,0,1,false)
            assertTrue(pipeline.draw(ImageTreatmentPipeline.Input.OES,991,null,matrix,1920,1080,
                1920,1080,0,0,1920,1080,null,false))
            return pipeline.estimatedTargetBytes()
        }
        assertEquals(3*frameBytes,draw(1,25,35))
        val full=Gl.textures.toSet()
        assertEquals(2*frameBytes,draw(2,0,35))
        val reduced=Gl.textures.toSet()
        assertEquals(1,(full-reduced).size)
        assertTrue(full.containsAll(reduced))
        assertEquals(frameBytes,draw(3,0,0))
        assertEquals(1,(reduced-Gl.textures).size)
        val active=Gl.programs.toSet()
        repeat(3) { for(tone in 1..3) assertEquals(frameBytes,draw(tone,0,0)) }
        assertEquals(active,Gl.programs)
        assertTrue(pipeline.programDiagnostics().contains("FINISH_PROGRAMS/resident=3"))
        pipeline.trimPrograms()
        assertTrue(pipeline.programDiagnostics().contains("FINISH_PROGRAMS/resident=1"))
        draw(1,25,35)
        val pair=Gl.programs.toSet()
        draw(1,25,35)
        assertEquals(pair,Gl.programs)
        pipeline.release()
        assertTrue(Gl.textures.isEmpty())
        assertTrue(Gl.programs.isEmpty())
    }

    @Test fun historyAndLabTargetsAreRetiredBeforeReturningToTheSameProgram() {
        val pipeline = ImageTreatmentPipeline(context,true,true)
        pipeline.configure(TreatmentOptions(0,0,0,0,0,25,0,1,100,false),50,100,0,100,0)
        pipeline.configureLab(true,35,1,1f,0,1,false)
        fun draw() {
            nextFrame(pipeline)
            assertTrue(pipeline.draw(ImageTreatmentPipeline.Input.OES,991,null,matrix,1280,720,
                1280,720,0,0,1280,720,null,false))
            assertTrue(pipeline.estimatedTargetBytes()>0)
        }
        draw()
        draw()
        assertEquals(25,pipeline.effectiveTemporal())
        val linked=Gl.programs.toSet()
        pipeline.showOriginal()
        assertEquals(0L,pipeline.estimatedTargetBytes())
        assertEquals(0,pipeline.effectiveTemporal())
        assertEquals(0,pipeline.effectiveLab().level)
        assertTrue(Gl.textures.isEmpty())
        draw()
        assertEquals(0,pipeline.effectiveTemporal())
        draw()
        assertEquals(25,pipeline.effectiveTemporal())
        assertEquals(linked,Gl.programs)
        pipeline.release()
        assertTrue(Gl.textures.isEmpty())
        assertTrue(Gl.programs.isEmpty())
    }

    @Test fun nativeExternalLabAvoidsTheCaptureAndRestoresFallbacksOnTheSameFrame() {
        val pipeline=ImageTreatmentPipeline.forVideoSurface(context,true,true)
        val frame=1920L*1080*4
        Gl.framebuffer=719
        fun draw(strength:Int=35, sharp:Int=0, compare:Int=0, scale:Float=1f):Int {
            pipeline.configure(TreatmentOptions.OFF,sharp,100,0,100,0)
            pipeline.configureLab(true,strength,1,scale,compare,3,false)
            Gl.queries.clear()
            Gl.targets.clear()
            assertTrue(pipeline.draw(ImageTreatmentPipeline.Input.OES,991,null,matrix,1920,1080,
                1920,1080,0,0,1920,1080,null,false))
            assertEquals(719,Gl.framebuffer)
            assertEquals(strength,pipeline.effectiveLab().restoration)
            return Gl.targets.size
        }
        try {
            repeat(60) {
                assertEquals(1,draw(if(it<30) 35 else 70))
                assertEquals(listOf(android.opengl.GLES20.GL_BLEND),Gl.queries)
            }
            assertEquals(0L,pipeline.estimatedTargetBytes())
            assertTrue(pipeline.diagnostics().contains("LAB_COMPOSITE/EXTERNAL_RESTORE"))
            matrix[5]=-1f;matrix[13]=1f
            assertEquals(1,draw())
            matrix[12]=.1f
            assertEquals(2,draw())
            assertTrue(android.opengl.GLES20.GL_FRAMEBUFFER_BINDING in Gl.queries)
            assertTrue(android.opengl.GLES20.GL_SCISSOR_TEST in Gl.queries)
            assertEquals(frame,pipeline.estimatedTargetBytes())
            matrix[12]=0f
            assertEquals(3,draw(sharp=100))
            assertEquals(2,draw(compare=2))
            assertTrue(draw(scale=1.25f)>2)
            assertEquals(1,draw())
            assertEquals(0L,pipeline.estimatedTargetBytes())
            Gl.failTarget=719;Gl.failuresLeft=1
            assertEquals(3,draw())
            assertEquals(1,Gl.queries.count { it==android.opengl.GLES20.GL_FRAMEBUFFER_BINDING })
            assertTrue(android.opengl.GLES20.GL_SCISSOR_TEST in Gl.queries)
            assertEquals(2,draw())
            assertTrue(android.opengl.GLES20.GL_FRAMEBUFFER_BINDING in Gl.queries)
            assertTrue(android.opengl.GLES20.GL_SCISSOR_TEST in Gl.queries)
            assertEquals(frame,pipeline.estimatedTargetBytes())
            assertTrue(pipeline.diagnostics().contains("LAB_COMPOSITE/NATIVE_RESTORE"))
        } finally {
            Gl.failTarget=-1;Gl.failuresLeft=0;pipeline.release()
        }
        assertTrue(Gl.programs.isEmpty())
        assertTrue(Gl.textures.isEmpty())
    }

    @Test fun labCombinesNativePassesUnlessResamplingOrShiftingDither() {
        val pipeline = ImageTreatmentPipeline(context,true)
        val frame = 1280L*720*4
        fun draw(sharp: Int=0, auto: Int=0, color: Int=100, deband: Int=0, scale: Float=1f,
                 restore: Int=35, width: Int=1280, x: Int=0): Long {
            pipeline.configure(TreatmentOptions(0,deband,0,0,0,0,0),0,color,0,100,sharp)
            pipeline.configureAutomaticFilter(auto,false)
            pipeline.configureLab(true,restore,1,scale,0,3,false)
            Gl.targets.clear()
            assertTrue(pipeline.draw(ImageTreatmentPipeline.Input.OES,991,null,matrix,1280,720,
                1280,720,x,0,width,720,null,false))
            assertEquals(restore,pipeline.effectiveLab().restoration)
            return pipeline.estimatedTargetBytes()
        }
        assertEquals(frame,draw())
        assertEquals(2,Gl.targets.size)
        assertTrue(pipeline.diagnostics().contains("LAB_COMPOSITE/NATIVE_RESTORE"))
        assertEquals(2*frame,draw(sharp=100))
        assertEquals(3,Gl.targets.size)
        assertTrue(pipeline.diagnostics().contains("LAB_COMPOSITE/NATIVE_FINISH"))
        assertEquals(2*frame,draw(auto=25))
        assertEquals(2*frame,draw(color=110))
        assertEquals(3*frame,draw(deband=25))
        assertTrue(pipeline.diagnostics().contains("LAB_COMPOSITE/NATIVE_FINISH"))
        assertEquals(4*frame,draw(deband=25,x=20))
        assertTrue(pipeline.diagnostics().contains("LAB_COMPOSITE/STAGED"))
        assertEquals(2*frame+1600L*900*4,draw(scale=1.25f))
        assertEquals(1.25f,pipeline.effectiveLab().scale,0f)
        assertTrue(draw(width=1024)>2*frame)
        assertEquals(frame,draw(restore=0))
        assertEquals(2,Gl.targets.size)
        assertEquals(1,Gl.textures.size)
        pipeline.release()
        assertTrue(Gl.textures.isEmpty())
    }

    @Test fun rejectedNativeProgramsRetryTheSameFrameOnceAndKeepTheUserSettings() {
        for (sharp in listOf(0,100)) {
            val pipeline=ImageTreatmentPipeline(context,true)
            pipeline.configure(TreatmentOptions.OFF,0,100,0,100,sharp)
            pipeline.configureLab(true,35,2,1f,0,1,false)
            Gl.framebuffer=977
            Gl.failTarget=977
            Gl.failuresLeft=1
            repeat(3) { i ->
                Gl.targets.clear()
                assertTrue(pipeline.draw(ImageTreatmentPipeline.Input.OES,808,null,matrix,1280,720,
                    1280,720,0,0,1280,720,null,false))
                assertEquals(0,Gl.failuresLeft)
                assertEquals(if(i==0) 2 else 1, Gl.targets.count { it==977 })
                assertEquals(977,Gl.framebuffer)
                assertEquals(35,pipeline.effectiveLab().restoration)
                val route=if(sharp==0) "IDENTITY" else "STAGED"
                assertTrue(pipeline.diagnostics(),pipeline.diagnostics().contains("LAB_COMPOSITE/$route"))
            }
            pipeline.release()
            assertTrue(Gl.programs.isEmpty())
            assertTrue(Gl.textures.isEmpty())
        }
    }

    @Test fun combinedFinishRetainsTemporalHistoryAndUpdatesHudWithoutChangingTheGrade() {
        val pipeline=ImageTreatmentPipeline(context,true)
        val options=TreatmentOptions(0,0,0,0,0,0,0,1,100,false)
        pipeline.configure(options,0,100,0,100,100)
        pipeline.configureLab(true,35,1,1f,0,3,false)
        pipeline.configureTemporalResolve(true)
        fun draw(): String {
            Gl.writes.clear()
            nextFrame(pipeline)
            assertTrue(pipeline.draw(ImageTreatmentPipeline.Input.OES,807,null,matrix,1920,1080,
                1920,1080,0,0,1920,1080,null,false))
            assertTrue(pipeline.diagnostics().contains("LAB_COMPOSITE/NATIVE_FINISH"))
            return pipeline.diagnostics()
        }
        assertTrue(draw().contains("temporal resolve=priming"))
        assertTrue(draw().contains("temporal resolve=stabilize"))
        assertTrue("history_ready" in Gl.writes)
        assertTrue(draw().contains("temporal resolve=stabilize"))
        assertFalse("history_ready" in Gl.writes)
        pipeline.configureLab(true,35,2,1f,0,3,false)
        assertTrue(draw().contains("temporal resolve=priming"))
        assertTrue("protection" in Gl.writes)
        assertFalse("tone_amount" in Gl.writes)
        pipeline.configureComparison(2)
        draw()
        assertTrue("comparison" in Gl.writes)
        pipeline.showOriginal()
        assertEquals(0L,pipeline.estimatedTargetBytes())
        pipeline.configureComparison(0)
        assertTrue(draw().contains("temporal resolve=priming"))
        pipeline.release()
        assertTrue(Gl.programs.isEmpty())
        assertTrue(Gl.textures.isEmpty())
    }

    @Test fun restorationOnlyUploadsChangedUniformsWhileFollowingAnInPlaceCrop() {
        val drawer=ReconstructionDrawer(context,3)
        drawer.configure(35,100,0,100,false)
        fun draw(x:Int=0): Set<String> {
            Gl.writes.clear()
            drawer.drawRgb(701,matrix,1280,720,x,0,1920,1080)
            return Gl.writes.toSet()
        }
        val initial=draw()
        assertTrue(initial.containsAll(listOf("bounds_min","bounds_max","step_x","reconstruction_strength")))
        repeat(10) { assertTrue(draw().isEmpty()) }
        matrix[12]=.1f
        assertEquals(setOf("bounds_min","bounds_max"),draw())
        matrix[0]=.85f
        assertEquals(setOf("step_x","bounds_min","bounds_max"),draw())
        assertEquals(setOf("viewport_origin"),draw(40))
        drawer.configure(75,100,0,100,false)
        assertEquals(setOf("reconstruction_strength"),draw(40))
        drawer.release()
        assertTrue(Gl.programs.isEmpty())
    }

    @Test fun rawLabHistoryRotatesAfterCompositionWithoutAliasingOrRetainingUnusedScratch() {
        val pipeline = ImageTreatmentPipeline(context,true)
        val options = TreatmentOptions(0,0,0,0,0,25,0)
        val frame = 1280L*720*4
        pipeline.configureMotionHistory(false)
        pipeline.configure(options,0,100,0,100,0)
        fun draw() {
            Gl.targets.clear()
            nextFrame(pipeline)
            assertTrue(pipeline.draw(ImageTreatmentPipeline.Input.OES,991,null,matrix,1280,720,
                1280,720,0,0,1280,720,null,false))
        }
        draw()
        draw()
        pipeline.configureLab(true,0,1,1f,0,1,false)
        draw()
        assertEquals(0,pipeline.effectiveTemporal())
        val first=Gl.targets.first()
        draw()
        val second=Gl.targets.first()
        assertNotEquals(first,second)
        val live=Gl.textures.toSet()
        repeat(8) {
            draw()
            assertEquals(if(it%2==0) first else second,Gl.targets.first())
            assertEquals(3,Gl.targets.distinct().size)
            assertEquals(3*frame,pipeline.estimatedTargetBytes())
            assertEquals(25,pipeline.effectiveTemporal())
            assertEquals(live,Gl.textures)
        }
        pipeline.configure(options,0,100,0,100,100)
        draw()
        assertEquals(3*frame,pipeline.estimatedTargetBytes())
        pipeline.showOriginal()
        assertTrue(Gl.textures.isEmpty())
        draw()
        assertEquals(0,pipeline.effectiveTemporal())
        pipeline.release()
        assertTrue(Gl.textures.isEmpty())
    }
}
