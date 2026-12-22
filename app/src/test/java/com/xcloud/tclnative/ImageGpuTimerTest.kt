package com.xcloud.tclnative

import org.junit.Assert.*
import org.junit.Test
import org.webrtc.ImageGpuTimer
import org.webrtc.ImageGpuTimer.Stage

class ImageGpuTimerTest {
    private class Driver : ImageGpuTimer.Driver, ImageGpuTimer.Sink {
        var allowed = true
        var ready = false
        var invalid = false
        var failed = false
        var starts = 0
        var deletes = 0
        var discarded = 0
        var active = false
        val samples = mutableListOf<Pair<Long, Stage>>()
        val totals = mutableListOf<Pair<Long, Long>>()
        override fun completed(atNs: Long, totalNs: Long) { totals += atNs to totalNs }
        override fun supported() = allowed
        override fun create(ids: IntArray) { ids.indices.forEach { ids[it] = it + 1 } }
        override fun delete(ids: IntArray) { assertFalse(active); deletes++ }
        override fun disjoint() = invalid.also { invalid = false }
        override fun begin(id: Int) { assertFalse(active); active = true; starts++ }
        override fun end() { assertTrue(active); active = false }
        override fun available(id: Int) = ready
        override fun result(id: Int): Long { assertTrue(ready); return 1_234_567 }
        override fun failed() = failed
        override fun result(atNs: Long, stage: Stage, durationNs: Long) {
            assertEquals(1_234_567L, durationNs)
            samples += atNs to stage
        }
        override fun rejected(atNs: Long) { discarded++ }
    }

    @Test fun pendingQueriesNeverBlockOrOverwriteEarlierSamples() {
        val driver = Driver()
        val timer = ImageGpuTimer(driver)
        timer.start(10, driver)
        timer.stage(Stage.EASU)
        timer.stage(Stage.RCAS)
        timer.end()
        repeat(31) { timer.start(20, driver); timer.end() }
        assertTrue(driver.samples.isEmpty())
        assertEquals(3, driver.starts)
        assertTrue(driver.totals.isEmpty())
        driver.ready = true
        repeat(31) { timer.start(30, driver); timer.end() }
        assertEquals(listOf(10L to Stage.IMAGE,10L to Stage.EASU,10L to Stage.RCAS), driver.samples)
        assertEquals(listOf(10L to 3_703_701L), driver.totals)
        timer.release()
        timer.release()
        assertEquals(1, driver.deletes)
    }

    @Test fun disjointInvalidatesEveryStageAndFailureDisablesTimingOnly() {
        val driver = Driver()
        val timer = ImageGpuTimer(driver)
        timer.start(1, driver)
        timer.stage(Stage.SCENE)
        timer.end()
        driver.invalid = true
        driver.ready = true
        repeat(31) { timer.start(2, driver); timer.end() }
        assertEquals(1, driver.discarded)
        assertTrue(driver.totals.isEmpty())
        assertTrue(driver.samples.isEmpty())
        driver.failed = true
        repeat(31) { timer.start(3, driver); timer.end() }
        assertEquals(ImageGpuTimer.State.ERROR, timer.state)
        assertTrue(driver.samples.isEmpty())
        timer.release()
        assertEquals(1, driver.deletes)
    }

    @Test fun noQueriesWithoutExtension() {
        val driver = Driver().apply { allowed = false }
        val timer = ImageGpuTimer(driver)
        repeat(120) { timer.start(it.toLong(), driver); timer.end() }
        assertEquals(ImageGpuTimer.State.UNSUPPORTED, timer.state)
        timer.release()
        assertEquals(0, driver.starts)
        assertEquals(0, driver.deletes)
    }
}
