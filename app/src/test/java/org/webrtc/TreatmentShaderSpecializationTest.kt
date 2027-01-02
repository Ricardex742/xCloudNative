package org.webrtc

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28])
class TreatmentShaderSpecializationTest {
    @Test fun onlySinglePassFiltersWithoutMeterWorkCanSkipTargetStateQueries() {
        for (tone in 1..3) {
            fun reuses(sample: Boolean = false, lab: Boolean = false, fsr: Boolean = false,
                       resolve: Boolean = false, comparison: Int = 0, temporal: Int = 0, neural: Int = 0) =
                ImageTreatmentPipeline.reuseSinglePassTarget(
                    TreatmentOptions(0,0,0,0,0,temporal,neural,tone,100,false),
                    sample,lab,fsr,resolve,comparison)
            assertTrue(reuses())
            assertFalse(reuses(sample=true))
            assertFalse(reuses(lab=true))
            assertFalse(reuses(fsr=true))
            assertFalse(reuses(resolve=true))
            assertFalse(reuses(comparison=1))
            assertFalse(reuses(comparison=2))
            assertFalse(reuses(temporal=25))
            assertFalse(reuses(neural=25))
        }
        for (mode in 1..2) {
            val light=TreatmentOptions(mode,0,0,0,0,0,0)
            for (first in listOf(true,false)) {
                assertTrue(ImageTreatmentPipeline.reuseSinglePassTarget(light,first,false,false,false,0))
                assertFalse(ImageTreatmentPipeline.reuseSinglePassTarget(light,first,true,false,false,0))
                assertFalse(ImageTreatmentPipeline.reuseSinglePassTarget(light,first,false,true,false,0))
                assertFalse(ImageTreatmentPipeline.reuseSinglePassTarget(light,first,false,false,true,0))
                assertFalse(ImageTreatmentPipeline.reuseSinglePassTarget(light,first,false,false,false,2))
            }
        }
        assertFalse(ImageTreatmentPipeline.reuseSinglePassTarget(TreatmentOptions.OFF,false,false,false,false,0))
    }

    @Test fun onlyFullStrengthCompactPresetsWithNeutralAdjustmentsAreConstant() {
        for (mode in 1..3) {
            val options=TreatmentOptions(0,0,0,0,0,0,0,mode,100,false)
            val partial=TreatmentOptions(0,0,0,0,0,0,0,mode,99,false)
            val native=TreatmentShaderDrawer.nativeMask(16,options,true,false,0,1f)
            fun peak(mask: Int=native, value: TreatmentOptions=options, sat: Float=1f,
                     light: Float=0f, contrast: Float=0f) =
                TreatmentShaderDrawer.profileMask(mask,value,sat,light,contrast) and TreatmentShaderDrawer.PEAK_PROFILE != 0
            assertTrue(peak())
            assertFalse(peak(value=partial))
            assertFalse(peak(sat=.99f))
            assertFalse(peak(light=.01f))
            assertFalse(peak(contrast=-.01f))
            val economy = TreatmentShaderDrawer.economyMask(native,true)
            assertTrue(peak(economy))
            assertEquals(TreatmentShaderDrawer.cleanupMask(TreatmentShaderDrawer.profileMask(native,options,1f,0f,0f),0f),
                TreatmentShaderDrawer.profileMask(economy,options,1f,0f,0f))
            assertFalse(peak(economy,partial))
            assertFalse(peak(economy,sat=.99f))
            assertFalse(peak(TreatmentShaderDrawer.nativeMask(16,options,true,false,0,.99f)))
            assertFalse(peak(TreatmentShaderDrawer.nativeMask(16,options,true,false,1,1f)))
            assertFalse(peak(TreatmentShaderDrawer.nativeMask(48,options,true,false,0,1f)))
            assertFalse(peak(TreatmentShaderDrawer.nativeMask(17,options,true,false,0,1f)))
        }
    }

    @Test fun variableTvProfilesKeepLiveControlsAndExcludeManualColorAndWideDetail() {
        val options=TreatmentOptions(0,0,0,0,0,0,0,2,25,false)
        for (strength in listOf(.25f,1f)) {
            val base=TreatmentShaderDrawer.nativeMask(16,options,true,false,0,strength)
            fun mask(m: Int=base,sat: Float=1f,b: Float=0f,c: Float=0f)=
                TreatmentShaderDrawer.sliderMask(m,sat,b,c)
            val packed=mask()
            assertNotEquals(0,packed and TreatmentShaderDrawer.SLIDER_PROFILE)
            assertEquals(0,packed and TreatmentShaderDrawer.PEAK_PROFILE)
            assertEquals(TreatmentShaderDrawer.cleanupMask(packed,0f),
                mask(TreatmentShaderDrawer.economyMask(base,true)))
            assertEquals(base,mask(sat=.99f))
            assertEquals(base,mask(b=.01f))
            assertEquals(base,mask(c=.1f))
            for (other in listOf(base or 32,base or TreatmentShaderDrawer.PEAK_PROFILE,
                base and TreatmentShaderDrawer.SIMPLE.inv(),16)) assertEquals(other,mask(other))
        }
    }

    @Test fun cachedControlsAreIndependentPerProgramAndEveryLiveChangeInvalidatesThem() {
        val original=TreatmentShaderDrawer.Parameters()
        val generated=TreatmentShaderDrawer.Parameters()
        fun upload() {
            assertTrue(original.needsUpload())
            original.uploaded()
            assertFalse(original.needsUpload())
        }
        upload()
        assertTrue(generated.needsUpload())
        generated.uploaded()
        original.options=TreatmentOptions(0,0,0,0,0,0,0,2,100,false)
        upload()
        original.automatic=.2f
        upload()
        original.sceneActive=true
        upload()
        original.sharpness=1f
        upload()
        original.simpleSharpness=.5f
        upload()
        original.sharpeningMode=1
        upload()
        original.saturation=1.1f
        upload()
        original.contrast=-.1f
        upload()
        original.brightness=.1f
        upload()
        original.finish=true
        upload()
        original.dither=true
        upload()
        original.onNewShader(null)
        upload()
        assertFalse(generated.needsUpload())
    }

    @Test fun lightPackingRequiresKnownHardwareThroughput() {
        assertTrue(TreatmentShaderDrawer.supportsPackedLight("Mali-G52 MC1"))
        assertTrue(TreatmentShaderDrawer.supportsPackedLight("Mali-G57"))
        assertFalse(TreatmentShaderDrawer.supportsPackedLight("llvmpipe"))
        assertFalse(TreatmentShaderDrawer.supportsPackedLight("ANGLE (Google, Vulkan SwiftShader Device)"))
        assertFalse(TreatmentShaderDrawer.supportsPackedLight(null))
    }

    @Test fun gradeVolumeNeedsComputeAndExternalSamplingInTheCurrentContext() {
        val external = "GL_OES_EGL_image_external_essl3"
        assertTrue(TvGradeVolume.supported("OpenGL ES 3.1","Mali-G52",external))
        assertTrue(TvGradeVolume.supported("OpenGL ES 3.2 v1","Mali-G57","GL_EXT_a $external GL_EXT_b"))
        assertFalse(TvGradeVolume.supported("OpenGL ES 3.0","Mali-G52",external))
        assertFalse(TvGradeVolume.supported("OpenGL ES 3.1","Mali-G52","GL_OES_EGL_image_external"))
        assertFalse(TvGradeVolume.supported("OpenGL ES 3.1","Mali-G52",external+"_other"))
        assertFalse(TvGradeVolume.supported("OpenGL ES 3.2","Adreno",external))
        assertFalse(TvGradeVolume.supported("OpenGL ES 3.2",null,null))
    }

    @Test fun uhdTableSharesTheFullSharpnessCurveAtLowAndPeakIntensity() {
        for (tone in 1..3) {
            fun preset(intensity:Int=100, detail:Boolean=false, mode:Int=0) =
                TreatmentOptions(mode,0,0,0,0,0,0,tone,intensity,detail)
            fun eligible(options:TreatmentOptions=preset(), simple:Int=100, sat:Int=100,
                         bright:Int=0, contrast:Int=100) = TvGradeTable.eligible(options,0,simple,sat,bright,contrast)
            assertTrue(eligible())
            for (level in 1..100) assertEquals(level<=25 || level==100,eligible(preset(level)))
            assertFalse(eligible(preset(0)))
            assertTrue(eligible(preset(101))) // TreatmentOptions clamps it to 100.
            assertFalse(eligible(preset(detail=true)))
            assertFalse(eligible(preset(mode=1)))
            assertFalse(eligible(simple=99))
            assertFalse(eligible(sat=101))
            assertFalse(eligible(bright=1))
            assertFalse(eligible(contrast=99))
        }
        assertFalse(TvGradeTable.eligible(TreatmentOptions.OFF,100,100,100,0,100))
        assertEquals(TvGradeTable.features(2),TvGradeTable.features(3))
        assertNotEquals(TvGradeTable.features(1),TvGradeTable.features(2))
    }

    @Test fun interpolatedFramesReuseExposureUntilTheNextSourceSample() {
        assertTrue(SceneLuminance.needsSample(0, 1, true, true))
        assertFalse(SceneLuminance.needsSample(1, 125_000_000, false, true))
        assertTrue(SceneLuminance.needsSample(1, 125_000_001, false, true))
        assertFalse(SceneLuminance.needsSample(1, 150_000_001, true, true))
        assertTrue(SceneLuminance.needsSample(0, 1, true, false))
        assertFalse(SceneLuminance.needsSample(1, 80_000_000, false, false))
        assertTrue(SceneLuminance.needsSample(1, 80_000_001, false, false))
        assertFalse(SceneLuminance.needsSample(1, 90_000_001, true, false))
    }

    @Test fun emittedRuntimeVariantsCanBeValidatedAgainstTheGenericShaderOnGles() {
        val c=RuntimeEnvironment.getApplication()
        val source=LabDetailShader.expand(TreatmentShaderDrawer.asset(c,"spatial.glsl").replace("/* ADAPTIVE_SHARPEN */",TreatmentShaderDrawer.asset(c,"adaptive.glsl")))
        val folder=File("build/reports/treatment-shaders").apply { mkdirs() }
        for (mask in listOf(1,2,4,8,15,31,63)) {
            val generic=TreatmentShaderDrawer.specialize(source,mask)
            val keys=mutableSetOf<Int>()
            for (mode in -1..2) for (blend in 0..1) {
                if (mode<=0 && blend==1) continue
                val key=TreatmentShaderDrawer.advancedMask(mask,mode>=0,mode.coerceAtLeast(0),blend.toFloat())
                assertTrue(keys.add(key))
                assertEquals(key,TreatmentShaderDrawer.advancedMask(mask,mode>=0,mode.coerceAtLeast(0),blend*.2f))
                val shader=TreatmentShaderDrawer.advancedShader(generic,key)
                assertTrue(shader.startsWith("\n#define ADV_SHARPEN"))
                File(folder,"advanced-$mask-$mode-$blend.glsl").writeText(shader)
            }
        }
        val tone = TreatmentOptions(0,0,0,0,0,0,0,2,75,false)
        val tvMask = TreatmentShaderDrawer.featureMask(tone,true,true,0f)
        assertEquals(80,tvMask)
        assertEquals(16,TreatmentShaderDrawer.featureMask(tone,false,true,0f))
        assertEquals(16,TreatmentShaderDrawer.featureMask(tone,true,true,.01f))
        assertEquals(16,TreatmentShaderDrawer.featureMask(tone,true,false,0f))
        assertTrue(TvNativeShader.eligible(true,1920,1080,0,0,1920,1080))
        assertFalse(TvNativeShader.eligible(false,1920,1080,0,0,1920,1080))
        assertFalse(TvNativeShader.eligible(true,1920,1080,1,0,1920,1080))
        assertFalse(TvNativeShader.eligible(true,1920,1080,0,0,1600,900))
        assertFalse(TvNativeShader.eligible(true,1280,720,0,0,1920,1080))
        assertEquals(16,TreatmentShaderDrawer.nativeMask(16,tone,false,false,0,1f))
        assertEquals(16,TreatmentShaderDrawer.nativeMask(16,tone,true,true,0,1f))
        assertEquals(17,TreatmentShaderDrawer.nativeMask(17,tone,true,false,0,1f))
        assertEquals(80 or (tone.tone shl TreatmentShaderDrawer.TONE_SHIFT),TreatmentShaderDrawer.nativeMask(80,tone,true,false,0,0f))
        for (kind in listOf(GlGenericDrawer.ShaderType.RGB,GlGenericDrawer.ShaderType.OES)) {
            for (mode in 1..3) {
                val grade = 16 or TreatmentShaderDrawer.GRADE_ONLY or (mode shl TreatmentShaderDrawer.TONE_SHIFT)
                val beforeRcas = TreatmentShaderDrawer.nativeFragment(TreatmentShaderDrawer.specialize(source,grade),kind,grade)
                assertTrue(beforeRcas.contains("#define TV_GRADE_ONLY"))
                assertTrue(beforeRcas.contains("#define TV_VERTEX_SCENE"))
                assertTrue(beforeRcas.contains("#define TV_CINEMA ${mode-1}.0"))
                File(folder,"grade-${kind.name.lowercase()}-$mode.frag").writeText(beforeRcas)
                File(folder,"grade-$mode.vert").writeText(TreatmentShaderDrawer.nativeVertex(grade))
                val options=TreatmentOptions(0,0,0,0,0,0,0,mode,100,false)
                val native=TreatmentShaderDrawer.nativeMask(16,options,true,false,0,1f)
                val peak=TreatmentShaderDrawer.tvMask(TreatmentShaderDrawer.profileMask(native,options,1f,0f,0f))
                val fragment=TreatmentShaderDrawer.nativeFragment(TreatmentShaderDrawer.specialize(source,peak),kind,peak)
                assertTrue(fragment.contains("#define TV_PEAK_PROFILE"))
                assertFalse(fragment.contains("#define TV_FLAT_SKIP"))
                assertTrue(fragment.contains("#define TV_FIXED_FINISH"))
                assertEquals(peak,TreatmentShaderDrawer.cleanupMask(peak,.01f))
                val paused = TreatmentShaderDrawer.cleanupMask(peak,0f)
                val noAuto = TreatmentShaderDrawer.nativeFragment(TreatmentShaderDrawer.specialize(source,paused),kind,paused)
                assertTrue(noAuto.contains("#define TV_NO_AUTO"))
                File(folder,"paused-${kind.name.lowercase()}-$mode.frag").writeText(noAuto)
                val axis = peak or TreatmentShaderDrawer.AXIS_PEAK
                assertEquals(axis,TvGradeTable.features(mode))
                val read = axis or TreatmentShaderDrawer.TABLE_READ
                assertEquals(read,TreatmentShaderDrawer.advancedMask(read,true,0,0f))
                File(folder,"table-$mode.vert").writeText(TreatmentShaderDrawer.nativeVertex(axis,true))
                File(folder,"table-$mode.frag").writeText(TvGradeTable.fragment(source,axis))
                File(folder,"lookup-${kind.name.lowercase()}-$mode.frag").writeText(
                    TreatmentShaderDrawer.nativeFragment(TreatmentShaderDrawer.specialize(source,read),kind,read))
                val volume = read or TreatmentShaderDrawer.VOLUME_READ
                File(folder,"volume-$mode.comp").writeText(TvGradeVolume.writer(source,mode))
                File(folder,"volume-$mode.vert").writeText(TreatmentShaderDrawer.nativeVertex(volume))
                File(folder,"volume-${kind.name.lowercase()}-$mode.frag").writeText(
                    TreatmentShaderDrawer.nativeFragment(TreatmentShaderDrawer.specialize(source,volume),kind,volume))
                val aligned = TreatmentShaderDrawer.nativeFragment(TreatmentShaderDrawer.specialize(source,axis),kind,axis)
                assertTrue(aligned.contains("#define TV_AXIS_PEAK"))
                assertTrue(TreatmentShaderDrawer.nativeVertex(axis).contains("varying highp vec4 cross_uv"))
                assertFalse(TreatmentShaderDrawer.nativeVertex(peak).contains("cross_uv"))
                assertTrue(aligned.contains("#define TV_PACKED_GRADE"))
                assertTrue(aligned.contains("#define LUMA_PRECISION highp"))
                assertTrue(aligned.contains("uniform highp vec2 step_x,step_y"))
                assertEquals(mode!=1, TreatmentShaderDrawer.nativeVertex(axis).contains("film_params"))
                assertFalse(fragment.contains("#define TV_AXIS_PEAK"))
                File(folder,"axis-$mode.vert").writeText(TreatmentShaderDrawer.nativeVertex(axis))
                File(folder,"axis-${kind.name.lowercase()}-$mode.frag").writeText(aligned)
                assertEquals(mode!=1,fragment.contains("#define TV_SHARED_CINEMA"))
                File(folder,"combo-${kind.name.lowercase()}-$mode.frag").writeText(fragment)
            }
            for (mode in 0..3) for (level in listOf(0,50,100)) for (detail in listOf(false,true)) {
                if (mode==0 && (detail || level==0) || detail && level==0) continue
                val options=TreatmentOptions(0,0,0,0,0,0,0,mode,99,detail)
                val base=TreatmentShaderDrawer.featureMask(options,true,true,level/100f)
                val mask=TreatmentShaderDrawer.nativeMask(base,options,true,false,0,level/100f)
                assertEquals(level!=0,mask and TreatmentShaderDrawer.NATIVE != 0)
                File(folder,"native-$mode.vert").writeText(TreatmentShaderDrawer.nativeVertex(mask))
                assertEquals(mode!=0 && level==100 && !detail,mask and TreatmentShaderDrawer.FULL_SHARPNESS != 0)
                val nativeKey=TreatmentShaderDrawer.tvMask(mask)
                val fragment=TreatmentShaderDrawer.nativeFragment(TreatmentShaderDrawer.specialize(source,nativeKey),kind,nativeKey)
                File(folder,"native-${kind.name.lowercase()}-$mode-$level-$base.frag").writeText(fragment)
                val compact = TreatmentShaderDrawer.economyMask(mask, true)
                assertEquals(mask,TreatmentShaderDrawer.economyMask(mask,false))
                if (base==16 && level>0) {
                    val slider=TreatmentShaderDrawer.tvMask(TreatmentShaderDrawer.sliderMask(mask,1f,0f,0f))
                    for (axisAligned in listOf(false,true)) {
                        val key=if (axisAligned) slider or TreatmentShaderDrawer.AXIS_PEAK else slider
                        val shader=TreatmentShaderDrawer.nativeFragment(TreatmentShaderDrawer.specialize(source,key),kind,key)
                        val suffix=if (axisAligned) "axis" else "rotated"
                        File(folder,"slider-${kind.name.lowercase()}-$mode-$level-$suffix.frag").writeText(shader)
                        for (volume in listOf(false,true)) {
                            val reader=TreatmentShaderDrawer.tableMask(key,volume)
                            if (!axisAligned || level!=100) {
                                assertEquals(key,reader)
                                continue
                            }
                            val format=if (volume) "volume" else "lookup"
                            val lookup=TreatmentShaderDrawer.nativeFragment(TreatmentShaderDrawer.specialize(source,reader),kind,reader)
                            assertTrue(lookup.contains("#define TV_TABLE_READ 1"))
                            assertTrue(lookup.contains("#define TV_SLIDER_PROFILE 1"))
                            File(folder,"$format-slider-${kind.name.lowercase()}-$mode.frag").writeText(lookup)
                        }
                    }
                    assertNotEquals(compact,mask)
                    assertEquals(compact,TreatmentShaderDrawer.cleanupMask(compact,0f))
                    val fast=TreatmentShaderDrawer.nativeFragment(TreatmentShaderDrawer.specialize(source,compact),kind,TreatmentShaderDrawer.tvMask(compact))
                    assertTrue(fast.contains("#define TV_ECONOMY"))
                    assertFalse(fast.contains("#define TV_QUAD"))
                    assertTrue(fast.contains("#define SPATIAL_PRECISION mediump"))
                    assertTrue(fast.contains("uniform highp vec2 step_x,step_y"))
                    assertFalse(fragment.contains("#define SPATIAL_PRECISION mediump"))
                    File(folder,"economy-${kind.name.lowercase()}-$mode-$level.frag").writeText(fast)
                } else assertEquals(mask,compact)
                if (level>0 && mode!=0) {
                    val mobile=TreatmentShaderDrawer.specializedFragment(
                        TreatmentShaderDrawer.specialize(source,mask),kind,mask,false)
                    assertFalse(mobile.contains("#define TV_QUAD"))
                    assertFalse(mobile.contains("#define TV_FIXED_FINISH"))
                    assertTrue(mobile.contains("#define TV_VERTEX_SCENE"))
                    File(folder,"mobile-${kind.name.lowercase()}-$mode-$level-$base.frag").writeText(mobile)
                }
            }
            val mask=TreatmentShaderDrawer.nativeMask(0,TreatmentOptions.OFF,true,false,1,.6f)
            assertEquals(TreatmentShaderDrawer.NATIVE,mask)
            val lightMask = mask or TreatmentShaderDrawer.LIGHT_RCAS
            val light = TreatmentShaderDrawer.nativeFragment(TreatmentShaderDrawer.specialize(source,lightMask),kind,lightMask)
            assertFalse(light.contains("#define TV_QUAD"))
            assertTrue(light.contains("#define TV_FIXED_FINISH"))
            File(folder,"light-${kind.name.lowercase()}.frag").writeText(light)
            val full = TreatmentShaderDrawer.lightMask(lightMask,1f,1f,1f,0f,0f)
            assertEquals(lightMask or TreatmentShaderDrawer.LIGHT_PEAK,full)
            assertEquals(lightMask,TreatmentShaderDrawer.lightMask(lightMask,1f,.9f,1f,0f,0f))
            assertEquals(lightMask,TreatmentShaderDrawer.lightMask(lightMask,1f,1f,.99f,0f,0f))
            if (kind == GlGenericDrawer.ShaderType.OES) {
                val axis = full or TreatmentShaderDrawer.AXIS_PEAK
                val vertex = TreatmentShaderDrawer.nativeVertex(axis)
                assertTrue(vertex.contains("varying highp vec4 cross_uv"))
                assertFalse(vertex.contains("scene_key"))
                File(folder,"light-axis.vert").writeText(vertex)
                File(folder,"light-axis.frag").writeText(
                    TreatmentShaderDrawer.nativeFragment(TreatmentShaderDrawer.specialize(source,axis),kind,axis))
            }
            File(folder,"light-full-${kind.name.lowercase()}.frag").writeText(
                TreatmentShaderDrawer.nativeFragment(TreatmentShaderDrawer.specialize(source,full),kind,full))
            val pausedLight=TreatmentShaderDrawer.cleanupMask(lightMask,0f)
            assertEquals(lightMask,TreatmentShaderDrawer.cleanupMask(lightMask,.01f))
            val noCleanup=TreatmentShaderDrawer.nativeFragment(TreatmentShaderDrawer.specialize(source,pausedLight),kind,pausedLight)
            assertTrue(noCleanup.contains("#define TV_NO_AUTO"))
            File(folder,"light-paused-${kind.name.lowercase()}.frag").writeText(noCleanup)
            File(folder,"native-${kind.name.lowercase()}-adaptive.frag").writeText(
                TreatmentShaderDrawer.nativeFragment(TreatmentShaderDrawer.specialize(source,mask),kind,mask))
        }
        val tv = TreatmentShaderDrawer.specialize(source,tvMask)
        val meter = TreatmentShaderDrawer.asset(c,"scene-meter.glsl")
        for (type in GlGenericDrawer.ShaderType.values()) {
            val fast = TreatmentShaderDrawer.fragment(tv,type,true)
            assertTrue(fast.indexOf("#extension GL_OES_standard_derivatives") < fast.indexOf("precision highp float;"))
            File(folder,"tv-${type.name.lowercase()}.frag").writeText(fast)
            val fragment = SceneLuminance.fragment(meter,type)
            assertTrue(fragment.contains("varying highp vec2 tc"))
            File(folder,"meter-${type.name.lowercase()}.frag").writeText(fragment)
            val grouped = SceneLuminance.groupedFragment(meter, type)
            assertTrue(grouped.contains("#define METER_GROUPED 1"))
            File(folder,"meter-grouped-${type.name.lowercase()}.frag").writeText(grouped)
            val compact = SceneLuminance.compactFragment(meter, type)
            assertTrue(compact.contains("#define METER_COMPACT 1"))
            File(folder,"meter-compact-${type.name.lowercase()}.frag").writeText(compact)
        }
        for(mask in (0..31) + (48..63)) {
            val options=TreatmentOptions(1,if(mask and 2!=0)25 else 0,if(mask and 1!=0)25 else 0,if(mask and 4!=0)25 else 0,if(mask and 8!=0)25 else 0,0,0,
                if(mask and 16!=0)1 else 0,75,mask and 32!=0)
            assertEquals(mask,TreatmentShaderDrawer.featureMask(options))
            if (mask!=16) assertEquals(mask,TreatmentShaderDrawer.featureMask(options,true,true,0f))
            File(folder,"spatial-$mask.glsl").writeText(TreatmentShaderDrawer.specialize(source,mask))
        }
        // Sharpening/history do not silently compile the optional spatial restoration filters.
        assertEquals(0,TreatmentShaderDrawer.featureMask(TreatmentOptions(2,0,0,0,0,50,100)))
    }
}
