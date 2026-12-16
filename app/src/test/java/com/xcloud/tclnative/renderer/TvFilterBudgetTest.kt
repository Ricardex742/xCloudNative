package com.xcloud.tclnative.renderer

import com.xcloud.tclnative.webrtc.StreamMetrics
import org.junit.Assert.*
import org.junit.Test

class TvFilterBudgetTest {
    private val budget = TvFilterBudget()
    private val input = StreamMetrics(receivedVideoBytes=500000,packetLossPercent=0.0,intervalSeconds=1.0,
        receivedFrames=60,decodedFrames=43)
    private var frames = 0L
    private var now = 0L

    private fun sample(count: Int, rate: Int = 43, metrics: StreamMetrics = input, target: Int = 60, active: Boolean = true) {
        repeat(count) {
            now += 1000
            frames += rate
            val height = budget.shortEdge ?: 1080
            budget.observe(now, frames, metrics, target, active, height*16/9, height)
        }
    }

    @Test fun localDropsCanHideBehindIdenticalReceiveAndDecodeCounts() {
        val stalled = input.copy(receivedFrames=42, decodedFrames=42, droppedFrames=18, jitterMs=2.0, decodeMs=8.5)
        sample(12,42,stalled.copy(droppedFrames=0))
        sample(12,42,stalled.copy(droppedFrames=4))
        sample(12,42,stalled.copy(jitterMs=24.0))
        sample(12,42,stalled.copy(decodeMs=22.0))
        sample(12,42,stalled.copy(packetLossPercent=2.0))
        sample(12,30,stalled,target=30)
        sample(12,42,stalled,active=false)
        sample(4,42,stalled)
        assertNull(budget.shortEdge)
        sample(1,42,stalled)
        assertEquals(900,budget.shortEdge)
        sample(12,60,input.copy(decodedFrames=60,droppedFrames=0))
        assertEquals(900,budget.shortEdge)
    }

    @Test fun limitsOnlyAfterSustainedLossAndNeverOscillatesOrGoesBelowHd() {
        sample(4)
        assertNull(budget.shortEdge)
        sample(1)
        assertEquals(VideoViewport(1600,900),budget.cap(VideoViewport(1920,1080)))
        assertEquals(VideoViewport(900,1600),budget.cap(VideoViewport(1080,1920)))
        assertEquals(VideoViewport(640,360),budget.cap(VideoViewport(640,360)))
        sample(50,60)
        assertEquals(900,budget.shortEdge)
        sample(4)
        assertEquals(810,budget.shortEdge)
        sample(60)
        assertEquals(720,budget.shortEdge)
        budget.reset()
        assertNull(budget.shortEdge)
    }

    @Test fun avoidsFalseReductionsAndDoesNotRetryARejectedSize() {
        sample(12,30,input.copy(receivedFrames=30))
        sample(12,30,target=30)
        sample(12,metrics=input.copy(packetLossPercent=4.0))
        sample(12,active=false)
        sample(4)
        sample(1,60)
        assertNull(budget.shortEdge)
        sample(6)
        assertEquals(900,budget.shortEdge)
        budget.rejectSize()
        sample(30)
        assertNull(budget.shortEdge)
    }
}
