package com.xcloud.tclnative.renderer

import com.xcloud.tclnative.renderer.ToneLabController.Tier
import com.xcloud.tclnative.settings.*
import com.xcloud.tclnative.webrtc.StreamMetrics
import org.junit.Assert.*
import org.junit.Test

class ToneLabControllerTest {
    private val controller = ToneLabController()
    private val hdr = ImageTreatmentSettings(tone=SdrTone.HDR)
    private val cinema = hdr.copy(tone=SdrTone.CINEMA_BRIGHT)
    private val clean = StreamMetrics(intervalSeconds=1.0, receivedVideoBytes=500000,
        receivedFrames=30, decodedFrames=30, packetLossPercent=0.0, decodeMs=12.0)
    private var now = 0L
    private var submitted = 0L

    private fun tick(seconds: Int, frames: Int=30, metrics: StreamMetrics=clean,
                     eligible: Boolean=true, cap: Int=60) {
        repeat(seconds) {
            now += 1000
            submitted += frames
            controller.observe(now,submitted,metrics,eligible,cap)
        }
    }

    @Test fun promotesAfterStableCadenceAndRollsBackBeforeDroppingTheGrade() {
        controller.constrain(Tier.SUPERSAMPLE)
        tick(6)
        assertEquals(Tier.COMPACT,controller.tier)
        tick(1)
        assertEquals(Tier.DETAIL,controller.tier)
        tick(10)
        assertEquals(Tier.RESTORE,controller.tier)
        tick(17)
        assertEquals(Tier.SUPERSAMPLE,controller.tier)
        assertEquals(ImageSupersampling.X125,controller.plan(hdr,ImageLabSettings()).supersampling)
        tick(5,21)
        assertEquals(Tier.RESTORE,controller.tier)
        tick(5,21)
        assertEquals(Tier.DETAIL,controller.tier)
        tick(5,21)
        assertEquals(Tier.COMPACT,controller.tier)
        controller.constrain(Tier.SUPERSAMPLE)
        tick(60)
        assertEquals(Tier.COMPACT,controller.tier)
        controller.reset()
        controller.constrain(Tier.RESTORE)
        tick(17,60,clean.copy(receivedFrames=60))
        assertEquals(Tier.RESTORE,controller.tier)
    }

    @Test fun limitsCostByHardwareResolutionFiltersAndAvailableMemory() {
        fun ceiling(image: ImageTreatmentSettings=hdr, ram: Long=600, gles3: Boolean=true,
                    source: Long=1920L*1080, output: Long=source, scaling: Boolean=false,
                    compact: Boolean=false, generating: Boolean=false, limited: Boolean=false) =
            ToneLabController.Capacity(ram,gles3).ceiling(image,source,output,scaling,compact,generating,limited)
        assertEquals(Tier.SUPERSAMPLE,ceiling())
        assertEquals(Tier.RESTORE,ceiling(ram=220))
        assertEquals(Tier.RESTORE,ceiling(cinema.copy(simpleSharpness=100)))
        assertEquals(Tier.DETAIL,ceiling(ram=-1))
        assertEquals(Tier.DETAIL,ceiling(gles3=false))
        assertEquals(Tier.DETAIL,ceiling(source=2560L*1440))
        assertEquals(Tier.DETAIL,ceiling(output=3840L*2160))
        assertEquals(Tier.DETAIL,ceiling(scaling=true))
        assertEquals(Tier.COMPACT,ceiling(hdr.copy(temporal=20)))
        assertEquals(Tier.COMPACT,ceiling(hdr.copy(toneIntensity=0)))
        assertEquals(Tier.COMPACT,ceiling(hdr.copy(neural=25)))
        assertEquals(Tier.COMPACT,ceiling(hdr.copy(deband=25),scaling=true))
        assertEquals(Tier.COMPACT,ceiling(compact=true))
        assertEquals(Tier.COMPACT,ceiling(generating=true))
        assertEquals(Tier.COMPACT,ceiling(ram=32))
        assertEquals(Tier.COMPACT,ceiling(limited=true))
    }

    @Test fun preservesManualPreferencesAndIndependentGeneration() {
        val saved=ImageLabSettings(enabled=false,restoration=100,neural=true,protection=HudProtection.OFF,
            supersampling=ImageSupersampling.X200,frameGeneration=ExperimentalFrameGeneration.AUTO_30_TO_60)
        assertFalse(controller.plan(hdr,saved).hasImageEffects)
        controller.constrain(Tier.RESTORE)
        tick(17)
        val plan = controller.plan(hdr,saved)
        assertEquals(HudProtection.AUTO,plan.protection)
        assertEquals(36,plan.restoration)
        assertEquals(27,controller.plan(cinema,saved).restoration)
        assertEquals(32,controller.plan(hdr.copy(simpleSharpness=100,toneIntensity=100),saved).restoration)
        assertEquals(24,controller.plan(cinema.copy(simpleSharpness=100,toneIntensity=100),saved).restoration)
        assertTrue(controller.plan(hdr.copy(simpleSharpness=100),saved).restoration < plan.restoration)
        assertEquals(ImageSupersampling.OFF,plan.supersampling)
        assertFalse(plan.neural)
        assertEquals(saved.frameGeneration,plan.frameGeneration)
        assertEquals(ExperimentalFrameGeneration.OFF,controller.plan(hdr,saved.copy(frameGeneration=ExperimentalFrameGeneration.OFF)).frameGeneration)
        assertEquals(saved.frameGeneration,controller.plan(cinema,saved.copy(enabled=true)).frameGeneration)
        assertFalse(saved.enabled)
        assertEquals(100,saved.restoration)
    }

    @Test fun ignoresMissingLossyOrBackgroundSamplesAndRequiresStableRecoveryAfterThermalLimits() {
        controller.constrain(Tier.RESTORE)
        tick(30,metrics=clean.copy(receivedFrames=null,decodedFrames=null))
        tick(30,metrics=clean.copy(packetLossPercent=1.5))
        tick(30,metrics=clean.copy(decodeMs=31.0))
        tick(30,eligible=false)
        assertEquals(Tier.COMPACT,controller.tier)
        tick(17,metrics=clean.copy(receivedFrames=60),cap=30)
        assertEquals(Tier.RESTORE,controller.tier)
        tick(10,frames=12,metrics=clean.copy(packetLossPercent=3.0))
        assertEquals(Tier.RESTORE,controller.tier)
        assertTrue(controller.constrain(Tier.COMPACT))
        assertEquals(Tier.COMPACT,controller.tier)
        controller.constrain(Tier.RESTORE)
        tick(6)
        assertEquals(Tier.COMPACT,controller.tier)
        tick(1)
        assertEquals(Tier.DETAIL,controller.tier)
    }
}
