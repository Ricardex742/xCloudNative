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
    @Test fun emittedRuntimeVariantsCanBeValidatedAgainstTheGenericShaderOnGles() {
        val c=RuntimeEnvironment.getApplication()
        val source=TreatmentShaderDrawer.asset(c,"spatial.glsl").replace("/* ADAPTIVE_SHARPEN */",TreatmentShaderDrawer.asset(c,"adaptive.glsl"))
        val folder=File("build/reports/treatment-shaders").apply { mkdirs() }
        val tone = TreatmentOptions(0,0,0,0,0,0,0,2,75,false)
        val tvMask = TreatmentShaderDrawer.featureMask(tone,true,true,0f)
        assertEquals(80,tvMask)
        assertEquals(16,TreatmentShaderDrawer.featureMask(tone,false,true,0f))
        assertEquals(16,TreatmentShaderDrawer.featureMask(tone,true,true,.01f))
        assertEquals(16,TreatmentShaderDrawer.featureMask(tone,true,false,0f))
        val tv = TreatmentShaderDrawer.specialize(source,tvMask)
        val meter = TreatmentShaderDrawer.asset(c,"scene-meter.glsl")
        for (type in GlGenericDrawer.ShaderType.values()) {
            val fast = TreatmentShaderDrawer.fragment(tv,type,true)
            assertTrue(fast.indexOf("#extension GL_OES_standard_derivatives") < fast.indexOf("precision highp float;"))
            File(folder,"tv-${type.name.lowercase()}.frag").writeText(fast)
            val fragment = SceneLuminance.fragment(meter,type)
            assertTrue(fragment.contains("varying highp vec2 tc"))
            File(folder,"meter-${type.name.lowercase()}.frag").writeText(fragment)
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
