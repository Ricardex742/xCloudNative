package org.webrtc

import android.opengl.GLES20
import com.xcloud.tclnative.renderer.TvScalePass
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], shadows = [FsrUniformTest.RecordingGl::class])
class FsrUniformTest {
    private val matrix = FloatArray(16) { if (it % 5 == 0) 1f else 0f }
    private fun draw(drawer: Fsr1Drawer, oes: Boolean = false, x: Int = 0, y: Int = 0, texture: Int = 1,
                     width: Int = 1920, height: Int = 1080): Set<String> {
        RecordingGl.writes.clear()
        RecordingGl.bound.clear()
        val ok = if (oes) drawer.drawOes(texture, matrix, 1920, 1080, x, y, width, height)
                 else drawer.drawRgb(texture, matrix, 1920, 1080, x, y, width, height)
        assertTrue(drawer.diagnostics(), ok)
        assertTrue(texture in RecordingGl.bound)
        return RecordingGl.writes.toSet()
    }

    @Test fun switchingTexturesRebindsTheSourceAndRecreatingTheProgramReloadsEveryValue() {
        repeat(2) {
            val fsr = Fsr1Drawer(RuntimeEnvironment.getApplication())
            fsr.configure(1920, 1080, 80, 100)
            val first = draw(fsr)
            assertEquals(17, first.size)
            assertTrue(first.containsAll(listOf("source_tex", "source_origin", "brightness", "finish_dither", "lab_residual")))
            assertTrue(draw(fsr, texture = 2).isEmpty())
            assertEquals(first, draw(fsr, oes = true, texture = 3))
            assertTrue(draw(fsr, texture = 4).isEmpty())
            fsr.setColorAdjustments(15, 100)
            assertEquals(setOf("brightness"), draw(fsr))
            assertEquals(setOf("brightness"), draw(fsr, oes = true))
            fsr.release()
        }
    }

    @Test fun matrixAndViewportAreIndependentOfImageSettings() {
        val fsr = Fsr1Drawer(RuntimeEnvironment.getApplication(), true)
        fsr.configure(1920, 1080, 100, 100)
        fsr.setTreatmentFinishing(1, false)
        fsr.setSimpleSharpness(100)
        assertTrue("manual_weight" in draw(fsr))
        matrix[0] = -1f
        matrix[12] = 1f
        assertEquals(setOf("source_origin", "source_step_x"), draw(fsr))
        assertTrue(draw(fsr).isEmpty())
        fsr.setSimpleSharpness(25)
        assertEquals(setOf("manual_weight", "simple_sharpness"), draw(fsr))
        // An offset selects the regular program on TV. Its uniforms have their own history.
        assertTrue("sharpening_mode" in draw(fsr, x = 4))
        assertEquals(setOf("viewport_origin"), draw(fsr, x = 4, y = 8))
        assertTrue(draw(fsr).isEmpty())
        fsr.release()
    }

    @Test fun fullStrengthTvPresetKeepsCleanupLiveAndRejectsNonAxisTransformsAndAdjustments() {
        val fsr = Fsr1Drawer(RuntimeEnvironment.getApplication(), true)
        val initial = RecordingGl.programs.toSet()
        fsr.configure(1920, 1080, 100, 100)
        fsr.setSimpleSharpness(100)
        fsr.setProfileContrast(true)
        fsr.setTreatmentFinishing(1, false)
        fsr.setAutomaticFilter(20)
        val first = draw(fsr, oes = true)
        val peak = RecordingGl.currentProgram
        assertEquals(setOf("source_tex","source_origin","source_step_x","source_step_y","auto_filter","lab_residual"),first)
        assertTrue(fsr.diagnostics().contains("RCAS_TV_CROSS_PEAK_GRID"))
        fsr.setAutomaticFilter(0)
        assertEquals(setOf("source_tex","source_origin","source_step_x","source_step_y","lab_residual"),draw(fsr,oes=true))
        val paused = RecordingGl.currentProgram
        assertTrue(fsr.diagnostics().contains("RCAS_TV_CROSS_PEAK_GRID"))
        assertNotEquals(peak,paused)
        fsr.setLabResidual(12)
        assertEquals(setOf("lab_residual"),draw(fsr,oes=true))
        assertTrue(draw(fsr,oes=true).isEmpty())
        fsr.setLabResidual(0)
        assertEquals(setOf("lab_residual"),draw(fsr,oes=true))
        fsr.setAutomaticFilter(20)
        assertTrue(draw(fsr,oes=true).isEmpty())
        assertEquals(peak,RecordingGl.currentProgram)
        fsr.setAutomaticFilter(0)
        assertTrue(draw(fsr,oes=true).isEmpty())
        assertEquals(paused,RecordingGl.currentProgram)
        fsr.setAutomaticFilter(20)
        fun checkPeak(expected: Boolean) {
            draw(fsr,oes=true)
            assertEquals(expected,peak == RecordingGl.currentProgram)
        }
        for (x in listOf(1f,-1f)) for (y in listOf(1f,-1f)) {
            matrix[0]=x
            matrix[12]=(1f-x)/2
            matrix[5]=y
            matrix[13]=(1f-y)/2
            checkPeak(true)
        }
        matrix[0]=1f
        matrix[12]=0f
        matrix[5] = -.9f
        matrix[13] = .95f
        checkPeak(false)
        assertTrue(fsr.diagnostics().contains("RCAS_TV_CROSS_PEAK |"))
        val cropped = RecordingGl.currentProgram
        matrix[5]=1f
        matrix[13]=0f
        matrix[12]=.001f
        checkPeak(false)
        assertEquals(cropped, RecordingGl.currentProgram)
        matrix[12]=0f
        checkPeak(true)
        matrix[1] = .1f
        checkPeak(false)
        matrix[1] = 0f
        matrix[4] = -.01f
        checkPeak(false)
        matrix[4] = 0f
        fsr.configure(1920,1080,99,100)
        checkPeak(false)
        fsr.configure(1920,1080,100,101)
        checkPeak(false)
        fsr.configure(1920,1080,100,100)
        fsr.setColorAdjustments(1,100)
        checkPeak(false)
        fsr.setColorAdjustments(0,99)
        checkPeak(false)
        fsr.setColorAdjustments(0,100)
        fsr.setTreatmentFinishing(1,true)
        checkPeak(false)
        fsr.setTreatmentFinishing(1,false)
        fsr.setProfileContrast(false)
        checkPeak(false)
        fsr.setProfileContrast(true)
        fsr.setSimpleSharpness(99)
        checkPeak(false)
        fsr.setSimpleSharpness(100)
        checkPeak(true)
        assertEquals(1,fsr.lastPassCount())
        fsr.release()
        assertEquals(initial,RecordingGl.programs)
    }

    @Test fun easuTracksOutputResizingAndResendsTheEffectiveFilter() {
        val fsr = Fsr1Drawer(RuntimeEnvironment.getApplication())
        fsr.configure(1920, 1080, 0, 100)
        val first = draw(fsr, width = 2560, height = 1440)
        assertEquals(8, first.size)
        assertTrue(draw(fsr, width = 2560, height = 1440).isEmpty())
        assertEquals(setOf("output_size"), draw(fsr, width = 3840, height = 2160))
        fsr.setAutomaticFilter(40)
        assertEquals(setOf("auto_filter"), draw(fsr, width = 3840, height = 2160))
        fsr.release()
    }

    @Test fun combinedFinishUpdatesOnlyTheProgramsThatUseTheEditedSetting() {
        val fsr = Fsr1Drawer(RuntimeEnvironment.getApplication())
        fsr.configure(1920, 1080, 100, 100)
        fsr.setSimpleSharpness(100)
        fsr.setTreatmentFinishing(1, false)
        fun enlarged() = draw(fsr, width = 2560, height = 1440)
        assertTrue("manual_weight" in enlarged())
        assertEquals(2, fsr.lastPassCount())
        assertTrue(enlarged().isEmpty())
        fsr.setAutomaticFilter(65)
        assertEquals(setOf("auto_filter"), enlarged())
        assertEquals(2, RecordingGl.writes.size)
        fsr.configure(1920, 1080, 100, 125)
        assertEquals(setOf("saturation"), enlarged())
        fsr.showOriginal()
        assertTrue(enlarged().isEmpty())
        fsr.release()
    }

    @Test fun opaqueUhdReusesTriangleAndRetriesFailedDrawOnTheSameTexture() {
        val pass = TvScalePass().apply { enabled = true }
        fun present(w: Int = 3840, h: Int = 2160): List<Int> {
            assertTrue(pass.begin(1920, 1080, 0, 0, w, h))
            pass.restore()
            RecordingGl.drawSizes.clear()
            RecordingGl.bound.clear()
            RecordingGl.writes.clear()
            assertTrue(pass.present(w, h))
            assertTrue(pass.active)
            assertEquals(0, RecordingGl.framebuffer)
            return RecordingGl.drawSizes.toList()
        }
        val before = RecordingGl.programs.toSet()
        RecordingGl.version = "OpenGL ES 3.1"
        try {
            assertEquals(listOf(3), present())
            assertEquals("triangle", pass.presentation)
            assertEquals(listOf("tex"), RecordingGl.writes)
            assertEquals(listOf(3), present())
            assertTrue(RecordingGl.writes.isEmpty())
            assertEquals(listOf(4), present(2560, 1440))
            assertEquals("quad", pass.presentation)
            RecordingGl.failTarget = 0
            RecordingGl.failuresLeft = 1
            assertEquals(listOf(3, 4), present())
            assertEquals(1, RecordingGl.bound.toSet().size)
            assertEquals("quad", pass.presentation)
            assertEquals(listOf(4), present())
        } finally {
            pass.release()
            RecordingGl.version = null
            RecordingGl.failTarget = -1
            RecordingGl.failuresLeft = 0
        }
        assertEquals(before, RecordingGl.programs)
        assertEquals("idle", pass.presentation)
        assertFalse(pass.active)
    }

    @Test fun es2NeverReadsWindowCoordinatesForTheTwoPhaseCopy() {
        val pass = TvScalePass().apply { enabled = true }
        RecordingGl.version = "OpenGL ES 2.0"
        try {
            assertTrue(pass.begin(1920, 1080, 0, 0, 3840, 2160))
            pass.restore()
            RecordingGl.drawSizes.clear()
            assertTrue(pass.present(3840, 2160))
            assertEquals(listOf(4), RecordingGl.drawSizes)
        } finally {
            pass.release()
            RecordingGl.version = null
        }
    }

    /** Records transfers only. Pixel output is covered by verify_fsr1.py. */
    @Suppress("UNUSED_PARAMETER") // Signatures must match the Android GLES methods.
    @Implements(GLES20::class)
    class RecordingGl {
        companion object {
            val writes = mutableListOf<String>()
            private val locations = mutableMapOf<Int, String>()
            private var id = 0
            val programs = mutableSetOf<Int>()
            val textures = mutableSetOf<Int>()
            var currentProgram = 0
            var halfLinear = false
            var version: String? = null
            val drawSizes = mutableListOf<Int>()
            @JvmStatic @Implementation fun glGetString(name: Int): String? =
                if (name == GLES20.GL_VERSION) version
                else if (halfLinear && name == GLES20.GL_EXTENSIONS) "GL_OES_texture_half_float GL_OES_texture_half_float_linear" else null
            val floats = mutableMapOf<Pair<Int,String>,Float>()
            @JvmStatic @Implementation fun glUseProgram(program: Int) {
                check(program == 0 || program in programs)
                currentProgram = program
            }
            @JvmStatic @Implementation fun glDeleteProgram(program: Int) {
                check(programs.remove(program))
            }
            @JvmStatic @Implementation fun glDeleteTextures(n: Int, names: IntArray, offset: Int) {
                repeat(n) { check(textures.remove(names[offset + it])) }
            }
            val bound = mutableListOf<Int>()
            val queries = mutableListOf<Int>()
            val filters = mutableListOf<Pair<Int, Int>>()
            val targets = mutableListOf<Int>()
            var framebuffer = 0
            private var texture = 0
            @JvmStatic @Implementation fun glGenTextures(n: Int, names: IntArray, offset: Int) {
                repeat(n) { names[offset + it] = ++id; textures.add(id) }
            }
            @JvmStatic @Implementation fun glGenFramebuffers(n: Int, names: IntArray, offset: Int) {
                repeat(n) { names[offset + it] = ++id }
            }
            @JvmStatic @Implementation fun glBindFramebuffer(target: Int, name: Int) { framebuffer = name }
            var failTarget = -1
            var failuresLeft = 0
            @JvmStatic @Implementation fun glDrawArrays(mode: Int, first: Int, count: Int) {
                drawSizes += count
                targets += framebuffer
                if (framebuffer == failTarget && failuresLeft > 0) {
                    failuresLeft--
                    throw IllegalStateException("Rejected draw")
                }
            }
            @JvmStatic @Implementation fun glTexParameteri(target: Int, key: Int, value: Int) {
                if (key == GLES20.GL_TEXTURE_MIN_FILTER || key == GLES20.GL_TEXTURE_MAG_FILTER) filters += texture to value
            }
            @JvmStatic @Implementation fun glCreateShader(type: Int) = ++id
            @JvmStatic @Implementation fun glCheckFramebufferStatus(target: Int) = GLES20.GL_FRAMEBUFFER_COMPLETE
            @JvmStatic @Implementation fun glCreateProgram(): Int {
                programs.add(++id)
                return id
            }
            @JvmStatic @Implementation fun glGetShaderiv(shader: Int, pname: Int, result: IntArray, offset: Int) {
                result[offset] = GLES20.GL_TRUE
            }
            @JvmStatic @Implementation fun glGetProgramiv(program: Int, pname: Int, result: IntArray, offset: Int) {
                result[offset] = GLES20.GL_TRUE
            }
            @JvmStatic @Implementation fun glGetShaderPrecisionFormat(type: Int, format: Int, range: IntArray,
                rangeOffset: Int, precision: IntArray, offset: Int) { precision[offset] = 23 }
            @JvmStatic @Implementation fun glIsEnabled(key: Int): Boolean {
                queries += key
                return false
            }
            @JvmStatic @Implementation fun glGetIntegerv(key: Int, result: IntArray, offset: Int) {
                queries += key
                if (key == GLES20.GL_FRAMEBUFFER_BINDING) result[offset] = framebuffer
                if (key == GLES20.GL_ACTIVE_TEXTURE) result[offset] = GLES20.GL_TEXTURE0
                if (key == GLES20.GL_MAX_TEXTURE_SIZE || key == GLES20.GL_MAX_RENDERBUFFER_SIZE) result[offset] = 4096
            }
            @JvmStatic @Implementation fun glGetUniformLocation(program: Int, name: String): Int {
                locations[++id] = name
                return id
            }
            @JvmStatic @Implementation fun glBindTexture(target: Int, name: Int) {
                if (target == GLES20.GL_TEXTURE_2D) texture = name
                if (name != 0) bound += name
            }
            @JvmStatic @Implementation fun glUniform1f(location: Int, value: Float) {
                val name = locations.getValue(location)
                writes += name
                floats[currentProgram to name] = value
            }
            @JvmStatic @Implementation fun glUniform1i(location: Int, value: Int) { writes += locations.getValue(location) }
            var lightParams: Pair<Float, Float>? = null
            @JvmStatic @Implementation fun glUniform2f(location: Int, x: Float, y: Float) {
                val name = locations.getValue(location)
                writes += name
                if (name == "light_params") lightParams = x to y
            }
        }
    }
}
