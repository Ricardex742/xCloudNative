package org.webrtc

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class FsrCopyShaderTest {
    @Test fun actualWebRtcOesRgbYuvAdaptersUseHighPrecisionAndAreExportedForPixelTests() {
        val directory=File("build/reports/dashboard").apply { mkdirs() }
        val vertex=Fsr1Drawer.copyVertexShader()
        assertTrue(vertex.contains("varying highp vec2 tc"))
        assertTrue(vertex.contains("tex_mat*in_tc"))
        File(directory,"fsr1-copy.vert").writeText(vertex)
        assertTrue(TvUhdPresenter.VERTEX.startsWith("#version 300 es"))
        assertTrue(TvUhdPresenter.FRAGMENT.startsWith("#version 300 es"))
        assertEquals(1, Regex("texture\\(").findAll(TvUhdPresenter.FRAGMENT).count())
        assertTrue(TvUhdPresenter.VERTEX.contains("out highp vec2 grid;"))
        assertTrue(TvUhdPresenter.FRAGMENT.contains("in highp vec2 grid;"))
        File(directory,"fsr1-triangle.vert").writeText(TvUhdPresenter.VERTEX)
        File(directory,"fsr1-triangle.frag").writeText(TvUhdPresenter.FRAGMENT)
        val doubled = Fsr1Drawer.tvDoubleShader()
        assertTrue(doubled.contains("precision highp float"))
        assertEquals(1, Regex("texture2D").findAll(doubled).count())
        val doubleVertex = Fsr1Drawer.tvDoubleVertex()
        assertTrue(doubleVertex.contains("varying highp vec2 grid"))
        assertTrue(doubled.contains("floor(grid)"))
        File(directory,"fsr1-double-hd.vert").writeText(doubleVertex)
        File(directory,"fsr1-double-hd.frag").writeText(doubled)
        File(directory,"fsr1-double-fallback.frag").writeText(Fsr1Drawer.tvDoubleFallback())
        for(type in GlGenericDrawer.ShaderType.values()) {
            val source=Fsr1Drawer.copyFragmentShader(type)
            assertTrue(source,source.contains("precision highp float"))
            assertTrue(source.contains("varying highp vec2 tc"))
            assertFalse(source.contains("precision mediump"))
            if(type==GlGenericDrawer.ShaderType.YUV) {
                assertTrue(source.contains("uniform sampler2D y_tex"));assertTrue(source.contains("sample(tc)"))
            } else assertFalse(source.contains("sample(tc)"))
            File(directory,"fsr1-copy-${type.name.lowercase()}.frag").writeText(source)
        }
    }
    @Test fun manualWeightMatchesTheDirectShaderAtFullAndPartialStrength() {
        assertEquals(0f,Fsr1Drawer.manualWeight(.3f,0f,.3f),0f)
        assertEquals(.26f,Fsr1Drawer.manualWeight(1f,1f,1f),.000001f)
        assertEquals(.57f,Fsr1Drawer.manualWeight(.25f,.75f,.5f),.000001f)
        assertEquals(.75f,Fsr1Drawer.manualWeight(.25f,.75f,0f),.000001f)
    }
    @Test fun actualDirectVariantsAreExportedForOesAndRgbPixelTests() {
        val directory=File("build/reports/dashboard").apply { mkdirs() }
        for(kind in listOf(Fsr1Drawer.Input.OES,Fsr1Drawer.Input.RGB)) for(stage in listOf("easu","rcas")) {
            val asset=LabDetailShader.expand(File("src/main/assets/fsr1/$stage.frag").readText())
            val source=Fsr1Drawer.directShader(asset,kind)
            assertTrue(source.startsWith("#define FSR_DIRECT_INPUT 1"))
            assertEquals(kind==Fsr1Drawer.Input.OES,source.contains("#define FSR_SOURCE_OES 1"))
            File(directory,"fsr1-direct-${kind.name.lowercase()}-$stage.frag").writeText(source)
            if (stage=="rcas") {
                File(directory,"fsr1-tv-${kind.name.lowercase()}.frag").writeText(TvNativeShader.fragment(source))
                File(directory,"fsr1-paused-${kind.name.lowercase()}.frag").writeText(Fsr1Drawer.pausedRcasShader(source))
                if (kind==Fsr1Drawer.Input.OES) {
                    File(directory,"fsr1-grid.vert").writeText(Fsr1Drawer.gridVertex())
                    File(directory,"fsr1-grid-oes.frag").writeText(Fsr1Drawer.gridRcasShader(source,false))
                    File(directory,"fsr1-grid-paused-oes.frag").writeText(Fsr1Drawer.gridRcasShader(source,true))
                }
                val peak=Fsr1Drawer.peakRcasShader(source)
                File(directory,"fsr1-peak-${kind.name.lowercase()}.frag").writeText(peak)
                val compact=Fsr1Drawer.tvRcasShader(source)
                assertFalse(compact.contains("#define TV_QUAD"))
                File(directory,"fsr1-compact-${kind.name.lowercase()}.frag").writeText(compact)
                File(directory,"fsr1-quad-${kind.name.lowercase()}.frag").writeText("#define TV_RCAS 1\n"+TvNativeShader.fragment(source))
                val mobile=TvNativeShader.fragment(source,false)
                assertFalse(mobile.contains("#define TV_QUAD"))
                File(directory,"fsr1-mobile-${kind.name.lowercase()}.frag").writeText(mobile)
            }
        }
    }
    @Test fun combinedRcasUsesOnlyTheEnlargedGridWithBothSharpenersActive() {
        for (direct in listOf(false,true)) {
            val enlarged=Fsr1Plan.create(1920,1080,3840,2160,4096,4096,23,direct,false)
            val native=Fsr1Plan.create(1920,1080,1920,1080,4096,4096,23,direct,true)
            val plain=Fsr1Plan.create(1920,1080,2560,1440,4096,4096,23,direct,false,true)
            assertFalse(Fsr1Drawer.combinedFinish(native,1,1f,1f))
            assertFalse(Fsr1Drawer.combinedFinish(plain,1,1f,1f))
            for (mode in 0..2) for (sharp in listOf(0f,.25f,.5f,.75f,1f)) for (simple in listOf(0f,.25f,.5f,.75f,1f))
                assertEquals(mode==1 && sharp>0 && simple>0, Fsr1Drawer.combinedFinish(enlarged,mode,sharp,simple))
        }
        val asset=LabDetailShader.expand(File("src/main/assets/fsr1/rcas.frag").readText())
        val source=TvNativeShader.fragment(asset,false)
        for (flag in listOf("TV_QUAD","TV_RCAS","FSR_DIRECT_INPUT")) assertFalse(source.contains("#define $flag"))
        val directory=File("build/reports/dashboard").apply { mkdirs() }
        File(directory,"fsr1-combined.frag").writeText(source)
        File(directory,"fsr1-window-rcas.frag").writeText(Fsr1Drawer.windowRcasShader(asset,true))
        File(directory,"fsr1-window-combined.frag").writeText(Fsr1Drawer.windowRcasShader(source,true))
    }
}
