package com.xcloud.tclnative.renderer

import android.os.PowerManager
import com.xcloud.tclnative.settings.ExperimentalFrameGeneration
import org.junit.Assert.*
import org.junit.Test

class GenerationThermalRampTest {
    private val ramp = GenerationThermalRamp()
    private fun at(second: Int, status: Int?, hz: Int = 90, enabled: Boolean = true): GenerationTarget {
        val base = GenerationTarget.select(ExperimentalFrameGeneration.AUTO, hz.toFloat(), true, false, status, enabled)
        return ramp.apply(base, hz, status, enabled, second * 1000L)
    }

    @Test fun sustainedHeatAndRecoveryOnlyChangeExtras() {
        for (hz in listOf(90,120)) {
            ramp.reset()
            val half = if (hz == 90) 75 else 90
            val quarter = if (hz == 90) 68 else 75
            for (s in 0..7) assertEquals(hz,at(s,1,hz).fps)
            assertEquals(half,at(8,1,hz).fps)
            for (s in 9..18) assertEquals(half,at(s,2,hz).fps)
            assertEquals(quarter,at(19,2,hz).fps)
            assertEquals(FrameGenerationPhase.THERMAL,at(20,3,hz).pause)
            for (s in 21..32) assertEquals(quarter,at(s,0,hz).fps)
            for (s in 33..44) assertEquals(half,at(s,0,hz).fps)
            assertEquals(hz,at(45,0,hz).fps)
        }
    }

    @Test fun noDoubleCutOrBypassOfCriticalLimit() {
        assertEquals(75,at(0,2).fps)
        assertEquals(75,at(60,2).fps)
        assertEquals(60,at(61,2,60).fps)
        assertEquals(90,at(62,null).fps)
        assertFalse(ramp.limited)
        assertEquals(90,at(63,PowerManager.THERMAL_STATUS_SEVERE,enabled=false).fps)
        assertEquals(FrameGenerationPhase.THERMAL,at(64,PowerManager.THERMAL_STATUS_CRITICAL,enabled=false).pause)
        assertFalse(ramp.limited)
    }
}
