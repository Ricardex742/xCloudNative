package com.xcloud.tclnative

import com.xcloud.tclnative.webrtc.*
import org.junit.Test
import org.junit.Assert.*

class AudioStreamStatsTest {
    private fun sample(at: Double,bytes: Long,delay: Double,emitted: Long,target: Double=delay,lost: Long=0,id: String="audio") =
        RtcSample(id,"inbound-rtp",at,mapOf("kind" to "audio","bytesReceived" to bytes,"jitter" to .005,"codecId" to "codec-audio",
            "jitterBufferDelay" to delay,"jitterBufferTargetDelay" to target,"jitterBufferEmittedCount" to emitted,"packetsLost" to lost))
    private val codec=RtcSample("codec-audio","codec",0.0,mapOf("mimeType" to "audio/opus"))
    @Test fun audioBufferUsesAudioSampleDeltasAndDoesNotReuseTheVideoBuffer() {
        val collector=AudioStreamStatsCollector()
        val video=RtcSample("video","inbound-rtp",1e6,mapOf("kind" to "video","bytesReceived" to 9_000_000L,"jitter" to .9))
        assertNull(collector.collect(listOf(sample(1e6,100,480.0,48000,960.0,3),codec,video)).bufferMs)
        val result=collector.collect(listOf(sample(2e6,200,1440.0,96000,2400.0,5),codec,video))
        assertEquals("opus",result.codec);assertEquals(5.0,result.jitterMs!!,.001)
        assertEquals(20.0,result.bufferMs!!,.001);assertEquals(30.0,result.targetMs!!,.001);assertEquals(2L,result.lostPackets)
        assertTrue(result.diagnostics().contains("última amostra"));assertTrue(result.diagnostics().contains("não mede o atraso dos alto-falantes"))
    }
    @Test fun noProgressResetAndLatePacketCorrectionsDoNotCreateFalseAudioDelay() {
        val collector=AudioStreamStatsCollector()
        collector.collect(listOf(sample(1e6,100,480.0,48000,lost=4)))
        val paused=collector.collect(listOf(sample(2e6,200,480.0,48000,lost=2)))
        assertNull(paused.bufferMs);assertEquals(0L,paused.lostPackets)
        assertNull(collector.collect(listOf(sample(3e6,10,1.0,1,id="new-audio"))).bufferMs)
        assertNull(collector.collect(listOf(sample(4e6,0,0.0,0,id="new-audio"))).bufferMs)
        assertEquals(AudioStreamMetrics(),collector.collect(emptyList()))
        assertNull(collector.collect(listOf(sample(5e6,200,1440.0,96000))).bufferMs)
    }
    @Test fun netEqCountersAreSampleDeltasAndStayUnavailableAcrossResets() {
        val collector=AudioStreamStatsCollector()
        fun counters(at: Double, bytes: Long, concealed: Long, discarded: Long): RtcSample {
            val frame = sample(at,bytes,0.0,0)
            return frame.copy(values = frame.values + ("concealedSamples" to concealed) + ("packetsDiscarded" to discarded))
        }
        assertNull(collector.collect(listOf(counters(1e6,100,80,3))).concealedSamples)
        val ongoing = collector.collect(listOf(counters(2e6,200,125,5)))
        assertEquals(45L,ongoing.concealedSamples)
        assertEquals(2L,ongoing.discardedPackets)
        assertTrue(ongoing.diagnostics().contains("AUDIO_RTP_DELTA/concealed_samples=45 discarded_packets=2"))
        val reset = collector.collect(listOf(counters(3e6,300,0,0)))
        assertNull(reset.concealedSamples)
        assertNull(reset.discardedPackets)
        assertNull(collector.collect(listOf(sample(4e6,400,0.0,0))).concealedSamples)
    }
    @Test fun netEqChangesUseTheSameAudioStreamAndOnlyNewCounters() {
        val collector = AudioStreamStatsCollector()
        fun row(i: Int, source: Long, format: String = "opus", emitted: Long = i * 48000L): AudioStreamMetrics {
            val audio = sample(i * 1e6, 100L * i, 480.0 * i, emitted)
            val values = audio.values + mapOf("ssrc" to source, "codecId" to format,
                "removedSamplesForAcceleration" to i * 91L, "insertedSamplesForDeceleration" to i * 41L)
            return collector.collect(listOf(audio.copy(values = values)))
        }
        assertNull(row(1, 1).removedForAcceleration)
        val normal = row(2, 1)
        assertEquals(91L, normal.removedForAcceleration)
        assertEquals(41L, normal.insertedForDeceleration)
        assertTrue(normal.diagnostics().contains("removed_for_acceleration=91 inserted_for_deceleration=41"))
        val next = row(3, 2)
        assertNull(next.bufferMs)
        assertNull(next.removedForAcceleration)
        assertNull(row(4, 2, "other").insertedForDeceleration)
        assertNull(row(5, 2, "other", 500).removedForAcceleration)
        assertEquals(91L, row(6, 2, "other", 48500).removedForAcceleration)
    }
    @Test fun absentOrInvalidAudioMetricsRemainUnavailableInsteadOfBeingReportedAsZero() {
        val collector=AudioStreamStatsCollector()
        val invalid=sample(1e6,100,Double.NaN,0).copy(values=mapOf("mediaType" to "audio","jitter" to -.5))
        val result=collector.collect(listOf(invalid))
        assertNull(result.codec);assertNull(result.jitterMs);assertNull(result.bufferMs);assertNull(result.lostPackets)
        assertEquals(AudioStreamMetrics(),collector.collect(listOf(invalid.copy(type="outbound-rtp"))))
    }
}
