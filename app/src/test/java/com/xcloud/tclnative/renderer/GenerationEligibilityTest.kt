package com.xcloud.tclnative.renderer

import com.xcloud.tclnative.settings.ExperimentalFrameGeneration
import com.xcloud.tclnative.settings.ImageComparison
import com.xcloud.tclnative.settings.ImageLabSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GenerationEligibilityTest {
    private val auto = ImageLabSettings(frameGeneration = ExperimentalFrameGeneration.AUTO)

    private fun blocker(lab: ImageLabSettings = auto, comparison: ImageComparison = ImageComparison.PROCESSED,
                        fps: Int = 0, direct: Boolean = false, compatibility: Boolean = false,
                        limited: Boolean = false, pressure: Boolean = false, gles: Int = 0x30000) =
        generationBlocker(lab, comparison, fps, direct, compatibility, limited, pressure, gles)

    @Test fun memoryAlertIsDistinctFromUnsupportedHardwareAndNeverOverridesDisabledOrDirect() {
        assertEquals(FrameGenerationPhase.OFF, blocker(ImageLabSettings(), pressure = true))
        assertEquals(FrameGenerationPhase.UNSUPPORTED, blocker(direct = true, pressure = true))
        assertEquals(FrameGenerationPhase.UNSUPPORTED, blocker(compatibility = true, pressure = true))
        assertEquals(FrameGenerationPhase.MEMORY, blocker(pressure = true, limited = true))
        assertEquals(FrameGenerationPhase.UNSUPPORTED, blocker(limited = true))
        assertEquals(FrameGenerationPhase.UNSUPPORTED, blocker(gles = 0x20000))
        assertNull(blocker())
    }

    @Test fun comparisonUsesTheSameLegacyFallbackAsTheSettingsMenu() {
        for (global in ImageComparison.entries) for (legacy in ImageComparison.entries) for (enabled in listOf(false, true)) {
            val lab = auto.copy(enabled = enabled, comparison = legacy)
            val expected = if (global == ImageComparison.PROCESSED && enabled) legacy else global
            assertEquals(expected, lab.effectiveComparison(global))
            assertEquals(if (expected == ImageComparison.PROCESSED) null else FrameGenerationPhase.COMPARISON,
                blocker(lab, global))
        }
    }

    @Test fun presentationCapAllowsDetectionButDoesNotStartForcedSixtyToHighRefresh() {
        for (mode in ExperimentalFrameGeneration.entries.filterNot { it == ExperimentalFrameGeneration.OFF }) {
            val lab = auto.selectGeneration(mode)
            assertNull(blocker(lab))
            assertEquals(FrameGenerationPhase.UNSUPPORTED, blocker(lab, fps = 30))
            val fixedHighRate = mode == ExperimentalFrameGeneration.AUTO_60_TO_DISPLAY ||
                mode == ExperimentalFrameGeneration.TRIAL_60_TO_120
            assertEquals(if (fixedHighRate) FrameGenerationPhase.UNSUPPORTED else null, blocker(lab, fps = 60))
        }
    }
}
