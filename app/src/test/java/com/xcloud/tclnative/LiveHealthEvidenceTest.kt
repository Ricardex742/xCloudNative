package com.xcloud.tclnative

import com.xcloud.tclnative.diagnostics.HealthEventKind
import com.xcloud.tclnative.diagnostics.SessionHealth
import com.xcloud.tclnative.diagnostics.SessionHealthRecorder
import com.xcloud.tclnative.webrtc.StreamMetrics
import org.junit.Assert.assertEquals
import org.junit.Test

class LiveHealthEvidenceTest {
    @Test fun separatesIncomingFramesDecodePresentationAndLoss() {
        val health = SessionHealthRecorder()
        val healthy = StreamMetrics(intervalSeconds = 2.0, receivedFrames = 120, decodedFrames = 120)
        health.sample(0, healthy, 0)
        health.sample(2000, healthy.copy(decodedFrames = 0), 0)
        health.sample(4000, healthy, 2)
        health.sample(6000, healthy.copy(packetLossPercent = 3.0), 122)
        health.sample(8000, StreamMetrics(), null)
        val stored = SessionHealth.read(health.snapshot().json())
        assertEquals(listOf(HealthEventKind.DECODER_STALL, HealthEventKind.PRESENTATION_SLOW, HealthEventKind.NETWORK),
            stored.events.map { it.kind })
        assertEquals(60.0, stored.points[1].receivedRate!!, 0.0)
        assertEquals(0.0, stored.points[1].decodedRate!!, 0.0)
    }
}
