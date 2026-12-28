package com.xcloud.tclnative

import com.xcloud.tclnative.renderer.MotionGuide
import org.junit.Assert.*
import org.junit.Test

class MotionGuideTest {
    @Test fun reuseIsPerCopyAndNeverSurvivesOverwriteOrFailedDraw() {
        val first = MotionGuide()
        val second = MotionGuide()
        var draws = 0
        first.ensure { draws++ }
        second.ensure { draws++ }
        second.ensure { fail("Shared endpoint was computed twice") }
        first.invalidate()
        first.ensure { draws++ }
        assertEquals(3, draws)
        second.invalidate()
        assertTrue(runCatching { second.ensure { error("draw failed") } }.isFailure)
        second.ensure { draws++ }
        assertEquals(4, draws)
        first.release()
        first.ensure { draws++ }
        assertEquals(5, draws)
    }

    @Test fun descriptorsStayWithinTheExistingTextureBudget() {
        for ((w, h) in listOf(1920 to 1080, 1280 to 720, 960 to 540, 2000 to 1250,
            1250 to 2000, 4096 to 610, 64 to 36, 1 to 1)) {
            val columns = MotionGuide.side(w, 64)
            val rows = MotionGuide.side(h, 48)
            assertTrue(columns in 1..w && rows in 1..h)
            val bytes = 4L * (4 * w * h + 2 * columns * rows + 9 * 64 * 36 + 2 * 32 * 18 + 1)
            assertTrue(bytes < 48L * 1024 * 1024)
        }
        assertEquals(480, MotionGuide.side(1920, 64))
        assertEquals(270, MotionGuide.side(1080, 48))
    }
}
