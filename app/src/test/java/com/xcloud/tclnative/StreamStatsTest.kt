package com.xcloud.tclnative

import com.xcloud.tclnative.webrtc.*
import org.junit.Assert.*
import org.junit.Test

class StreamStatsTest {
    @Test fun networkQualityConfirmsChangesAndIgnoresLowBitrateAlone() {
        val monitor = NetworkQualityMonitor()
        val healthy = StreamMetrics(rttMs = 44.0, jitterMs = 3.0, packetLossPercent = 0.0, bitrateMbps = 0.01)
        val moderate = healthy.copy(jitterMs = 13.0)
        val poor = healthy.copy(packetLossPercent = 3.0)
        repeat(2) { monitor.observe(healthy) }
        assertEquals(NetworkQuality.UNKNOWN, monitor.quality)
        monitor.observe(healthy)
        assertEquals(NetworkQuality.STABLE, monitor.quality)
        repeat(2) { monitor.observe(poor) }
        monitor.observe(healthy)
        assertEquals(NetworkQuality.STABLE, monitor.quality)
        listOf(moderate, poor, moderate).forEach(monitor::observe)
        assertEquals(NetworkQuality.MODERATE, monitor.quality)
        repeat(3) { monitor.observe(poor) }
        assertEquals(NetworkQuality.POOR, monitor.quality)
        repeat(2) { monitor.observe(healthy) }
        assertEquals(NetworkQuality.POOR, monitor.quality)
        monitor.observe(healthy)
        assertEquals(NetworkQuality.STABLE, monitor.quality)
        repeat(3) { monitor.observe(healthy.copy(rttMs = 130.0)) }
        assertEquals(NetworkQuality.POOR, monitor.quality)
        monitor.observe(StreamMetrics(rttMs = Double.NaN))
        assertEquals(NetworkQuality.UNKNOWN, monitor.quality)
    }
    @Test fun codecLabelUsesTheInboundCodecStatsAndItsRtpProfileRatherThanTheRequestedPreference() {
        fun receive(mime: String,fmtp: String)=StreamStatsCollector().collect(samples(video(1_000_000.0)).map {
            if(it.id=="h264") it.copy(values=mapOf("mimeType" to mime,"sdpFmtpLine" to fmtp)) else it
        })
        assertEquals("H264 High (640c1f)",receive("video/H264","profile-level-id=640c1f;packetization-mode=1").codec)
        assertEquals("H264 Baseline (42e01f)",receive("video/H264","profile-level-id=42e01f").codec)
        assertEquals("H265/HEVC Main",receive("video/H265","profile-id=1;tier-flag=0;level-id=93").codec)
        assertEquals("H265/HEVC",receive("video/H265","").codec)
    }
    @Test fun diagnosticsUseActualTransportCountersAndTheDecodedVideoSource() {
        val collector=StreamStatsCollector()
        fun measured(time: Double,bytes: Long,packets: Long)=samples(video(time,bytes=bytes,packets=packets)).map { s ->
            if(s.type=="transport") s.copy(values=s.values+mapOf("bytesReceived" to bytes+100,"bytesSent" to 900L)) else s
        }
        collector.collect(measured(1_000_000.0,1000,100))
        val r=collector.collect(measured(2_000_000.0,2000,150))
        assertEquals("video",r.videoStreamId); assertEquals(2000L,r.totalReceivedVideoBytes)
        assertEquals(50L,r.receivedPackets); assertEquals(2100L,r.transportReceivedBytes)
        assertEquals(900L,r.transportSentBytes); assertEquals("transport",r.transportId)
        val missing=StreamStatsCollector().collect(samples(video(1_000_000.0)))
        assertNull(missing.transportReceivedBytes); assertNull(missing.transportSentBytes)
    }
    private fun video(time: Double, bytes: Long = 1_000_000, packets: Long = 1000, lost: Long = 10,
                      frames: Long = 600, dropped: Long = 30, decode: Double = 1.0,
                      buffer: Double = 6.0, emitted: Long = 600, id: String = "video") =
        RtcSample(id, "inbound-rtp", time, mapOf("kind" to "video", "codecId" to "h264", "transportId" to "transport",
            "frameWidth" to 1920, "frameHeight" to 1080, "bytesReceived" to java.math.BigInteger.valueOf(bytes),
            "packetsReceived" to packets, "packetsLost" to lost, "framesDecoded" to frames, "framesDropped" to dropped,
            "totalDecodeTime" to decode, "jitterBufferDelay" to buffer, "jitterBufferEmittedCount" to emitted,
            "jitter" to 0.004, "decoderImplementation" to "MediaCodec", "powerEfficientDecoder" to true))
    private fun samples(video: RtcSample, selected: String = "pair1") = listOf(video,
        RtcSample("h264", "codec", video.timestampUs, mapOf("mimeType" to "video/H264")),
        RtcSample("transport", "transport", video.timestampUs, mapOf("selectedCandidatePairId" to selected)),
        RtcSample("pair1", "candidate-pair", video.timestampUs, mapOf("state" to "succeeded", "currentRoundTripTime" to 0.042)),
        RtcSample("pair2", "candidate-pair", video.timestampUs, mapOf("state" to "succeeded", "currentRoundTripTime" to 0.120)))

    @Test fun quantizerUsesOnlyComparableH264Intervals() {
        fun interval(sum: Long?, frames: Long = 660, mime: String = "video/H264",
                     id: String = "h264", ssrc: Long = 5): Double? {
            val collector = StreamStatsCollector()
            val first = video(1_000_000.0)
            val base = first.copy(values = first.values + mapOf("ssrc" to 5L, "qpSum" to 9000L))
            assertNull(collector.collect(samples(base)).h264Qp)
            val next = video(2_000_000.0, frames = frames)
            val values = next.values + mapOf("ssrc" to ssrc, "codecId" to id) +
                (sum?.let { mapOf("qpSum" to java.math.BigInteger.valueOf(it)) } ?: emptyMap())
            return collector.collect(samples(next.copy(values = values)).map {
                if (it.type == "codec") it.copy(id = id, values = mapOf("mimeType" to mime)) else it
            }).h264Qp
        }
        assertEquals(25.5, interval(10530, mime = "video/h264")!!, 0.001)
        assertEquals(51.0, interval(12060)!!, 0.001)
        assertNull(interval(null))
        assertNull(interval(10530, frames = 600))
        assertNull(interval(10530, frames = 3))
        assertNull(interval(15))
        assertNull(interval(12061))
        assertNull(interval(10530, mime = "video/VP9"))
        assertNull(interval(10530, id = "other"))
        assertNull(interval(10530, ssrc = 6))
    }

    @Test fun historyOmitsMissingQuantizerInsteadOfReportingPerfectQuality() {
        val history = StreamDiagnosticHistory()
        history.add(1000, StreamMetrics(), InputMetrics())
        history.add(2000, StreamMetrics(h264Qp = 27.5), InputMetrics())
        val samples = history.videoSamples()
        assertFalse(samples.getJSONObject(0).has("h264Qp"))
        assertEquals(27.5, samples.getJSONObject(1).getDouble("h264Qp"), 0.001)
    }

    @Test fun firstSampleProvidesRealTotalsButDoesNotInventRates() {
        val result = StreamStatsCollector().collect(samples(video(1_000_000.0)))
        assertEquals(1920, result.width); assertEquals(1080, result.height)
        assertEquals(10L, result.totalLostPackets); assertEquals(30L, result.totalDroppedFrames)
        assertNull(result.bitrateMbps); assertNull(result.decodeMs); assertNull(result.packetLossPercent)
        assertEquals(42.0, result.rttMs!!, 0.001)
    }
    @Test fun computesMbpsRttJitterDecodeBufferAndLossWithCorrectUnitsAndIntervals() {
        val collector = StreamStatsCollector()
        collector.collect(samples(video(1_000_000.0)))
        val result = collector.collect(samples(video(2_000_000.0, bytes = 3_500_000, packets = 1990, lost = 20,
            frames = 660, dropped = 33, decode = 1.12, buffer = 6.6, emitted = 660)))
        assertEquals(20.0, result.bitrateMbps!!, 0.001)
        assertEquals(60.0, result.fps!!, 0.001)
        assertEquals(42.0, result.rttMs!!, 0.001)
        assertEquals(4.0, result.jitterMs!!, 0.001)
        assertEquals(10.0, result.jitterBufferMs!!, 0.001)
        assertEquals(2.0, result.decodeMs!!, 0.001)
        assertEquals(1.0, result.packetLossPercent!!, 0.001)
        assertEquals(10L, result.lostPackets); assertEquals(3L, result.droppedFrames)
        assertEquals("H264", result.codec); assertEquals("MediaCodec", result.decoder)
        assertEquals(true, result.powerEfficient)
    }
    @Test fun retainsTheRawDecodeSpikeWithoutShowingItAsCodecLatencyAtSixtyFps() {
        val collector = StreamStatsCollector()
        collector.collect(samples(video(1_000_000.0)))
        val result = collector.collect(samples(video(2_000_000.0, frames = 660, decode = 550.4596)))
        assertEquals(60.0, result.fps!!, 0.001)
        assertEquals(9157.66, result.rawRtcDecodeMs!!, 0.001)
        assertNull(result.decodeMs)
        assertEquals(10.0, collector.collect(samples(video(3_000_000.0, frames = 720,
            decode = 551.0596))).decodeMs!!, 0.001)
    }

    @Test fun inGameResolutionNeedsNewFramesAtTheRequestedSizeAndCanLaterDropBack() {
        val original = StreamMetrics(width = 1280, height = 720, decodedFrames = 60)
        val attempt = LiveResolutionAttempt(StreamResolution.HD_1080, 1000, 1280 to 720)
        attempt.observe(original)
        assertEquals(LiveResolutionAttempt.Result.WAITING, attempt.result(15_999, original))
        assertEquals(LiveResolutionAttempt.Result.DIFFERENT_SIZE, attempt.result(16_000, original))
        val hd = original.copy(width = 1920, height = 1080)
        attempt.observe(hd.copy(decodedFrames = 0))
        assertEquals(LiveResolutionAttempt.Result.WAITING, attempt.result(4000, hd))
        attempt.observe(hd)
        assertEquals(LiveResolutionAttempt.Result.RECEIVED, attempt.result(4100, hd))
        assertEquals(LiveResolutionAttempt.Result.DIFFERENT_SIZE, attempt.result(4200, original))
        val hq = LiveResolutionAttempt(StreamResolution.HD_1080_HQ, 5000, 1920 to 1080)
        hq.observe(hd)
        assertEquals(LiveResolutionAttempt.Result.SIZE_ALREADY_MATCHED, hq.result(6000, hd))
    }

    @Test fun ratesUseActualIntervalInsteadOfAssumingOneSecondTicks() {
        val collector = StreamStatsCollector()
        collector.collect(samples(video(1_000_000.0)))
        val result = collector.collect(samples(video(3_000_000.0, bytes = 6_000_000, frames = 720, decode = 1.24)))
        assertEquals(20.0, result.bitrateMbps!!, 0.001)
        assertEquals(60.0, result.fps!!, 0.001)
        assertEquals(2.0, result.intervalSeconds!!, 0.001)
    }
    @Test fun selectedIcePairIsReevaluatedAfterConnectionMigration() {
        val collector = StreamStatsCollector()
        collector.collect(samples(video(1_000_000.0)))
        val result = collector.collect(samples(video(2_000_000.0), selected = "pair2"))
        assertEquals(120.0, result.rttMs!!, 0.001)
    }
    @Test fun counterResetAndSsrcChangeDoNotProduceNegativeOrHugeBitrates() {
        val collector = StreamStatsCollector()
        collector.collect(samples(video(1_000_000.0, bytes = 5_000_000)))
        assertNull(collector.collect(samples(video(2_000_000.0, bytes = 100))).bitrateMbps)
        assertEquals(20.0, collector.collect(samples(video(3_000_000.0, bytes = 2_500_100))).bitrateMbps!!, 0.001)
        assertNull(collector.collect(samples(video(4_000_000.0, id = "new-stream"))).bitrateMbps)
    }
    @Test fun aNewVideoStreamTakesOverWhenThePreviousOneStopsDecoding() {
        val collector = StreamStatsCollector()
        fun report(second: Int, oldBytes: Long, oldFrames: Long, nextBytes: Long, nextFrames: Long) =
            samples(video(second * 1_000_000.0, bytes = oldBytes, frames = oldFrames, id = "old")) +
                video(second * 1_000_000.0, bytes = nextBytes, frames = nextFrames, id = "next").let {
                    it.copy(values = it.values + ("frameWidth" to 1280) + ("frameHeight" to 720))
                }
        collector.collect(samples(video(1_000_000.0, bytes = 200_000_000, frames = 10_000, id = "old")))
        assertEquals("old", collector.collect(report(2, 200_000_000, 10_000, 500_000, 60)).videoStreamId)
        val switched = collector.collect(report(3, 200_000_500, 10_000, 1_000_000, 120))
        assertEquals("next", switched.videoStreamId)
        assertEquals(1280, switched.width)
        assertEquals(500_000L, switched.receivedVideoBytes)
        assertEquals(4.0, checkNotNull(switched.bitrateMbps), 0.001)
        assertEquals(60.0, checkNotNull(switched.fps), 0.001)
        val bothActive = collector.collect(report(4, 201_000_500, 10_060, 1_500_000, 180))
        assertEquals("next", bothActive.videoStreamId)
        val back = collector.collect(report(5, 201_500_500, 10_120, 1_500_000, 180))
        assertEquals("old", back.videoStreamId)
        assertEquals(4.0, checkNotNull(back.bitrateMbps), 0.001)
    }

    @Test fun activeMetadataCanSelectAnUnseenStreamButItsFirstSampleHasNoBitrate() {
        val collector = StreamStatsCollector()
        collector.collect(samples(video(1_000_000.0)))
        val fresh = video(2_000_000.0, bytes = 25_000, id = "next").let {
            it.copy(values = it.values + ("framesPerSecond" to 30.0))
        }
        val result = collector.collect(samples(video(2_000_000.0)) + fresh)
        assertEquals("next", result.videoStreamId)
        assertEquals(30.0, checkNotNull(result.fps), 0.001)
        assertNull(result.bitrateMbps)
        assertNull(result.decodedFrames)
    }
    @Test fun signedPacketLossCorrectionsNeverAppearAsNegativeLoss() {
        val collector = StreamStatsCollector()
        collector.collect(samples(video(1_000_000.0)))
        val result = collector.collect(samples(video(2_000_000.0, lost = 8, packets = 2000)))
        assertEquals(0.0, result.packetLossPercent!!, 0.001)
        assertEquals(0L, result.lostPackets)
    }
    @Test fun unknownMetricsRemainUnknownInsteadOfBecomingHealthyZerosOrHardwareClaims() {
        val sample = RtcSample("video", "inbound-rtp", 1_000_000.0, mapOf("kind" to "video"))
        val result = StreamStatsCollector().collect(listOf(sample))
        assertNull(result.rttMs); assertNull(result.jitterMs); assertNull(result.decoder); assertNull(result.powerEfficient)
        val overlay = result.overlay(InputMetrics(), "AiPQ: não verificável")
        assertTrue(overlay.contains("Ping (RTT ICE): n/d"))
        assertTrue(overlay.contains("Decode: n/d"))
        assertTrue(overlay.contains("HW/SW: n/d"))
        assertFalse(overlay.contains("RX 20.0"))
    }
    @Test fun rtxAndAudioCannotBeMistakenForTheDecodedVideoStream() {
        val extra = listOf(RtcSample("rtx-codec", "codec", 0.0, mapOf("mimeType" to "video/rtx")),
            RtcSample("rtx", "inbound-rtp", 1_000_000.0, mapOf("kind" to "video", "codecId" to "rtx-codec", "bytesReceived" to Long.MAX_VALUE)),
            RtcSample("audio", "inbound-rtp", 1_000_000.0, mapOf("kind" to "audio", "bytesReceived" to Long.MAX_VALUE)))
        assertEquals(1920, StreamStatsCollector().collect(samples(video(1_000_000.0)) + extra).width)
    }
    @Test fun repeatedTimestampDoesNotDivideByZeroAndPausedDecodeDoesNotInventAFrameTime() {
        val collector = StreamStatsCollector()
        collector.collect(samples(video(1_000_000.0)))
        assertNull(collector.collect(samples(video(1_000_000.0))).bitrateMbps)
        assertNull(collector.collect(samples(video(2_000_000.0))).decodeMs)
    }
    @Test fun bufferTargetAndNetworkMinimumUseTheirOwnCounterDeltasAndEmittedFrames() {
        val collector = StreamStatsCollector()
        fun measured(time: Double, frames: Long, buffer: Double, target: Double, minimum: Double) =
            samples(video(time, emitted = frames, buffer = buffer).let {
                it.copy(values = it.values + mapOf("jitterBufferTargetDelay" to target, "jitterBufferMinimumDelay" to minimum))
            })
        val first = collector.collect(measured(1_000_000.0, 600, 30.0, 20.0, 10.0))
        assertNull(first.jitterBufferTargetMs); assertNull(first.jitterBufferMinimumMs)
        val result = collector.collect(measured(2_000_000.0, 660, 34.8, 23.6, 11.2))
        assertEquals(80.0, result.jitterBufferMs!!, 0.001)
        assertEquals(60.0, result.jitterBufferTargetMs!!, 0.001)
        assertEquals(20.0, result.jitterBufferMinimumMs!!, 0.001)
        assertEquals(60L, result.jitterBufferEmittedFrames)
        val paused = collector.collect(measured(3_000_000.0, 660, 34.8, 23.6, 11.2))
        assertNull(paused.jitterBufferTargetMs); assertNull(paused.jitterBufferMinimumMs)
        val reset = collector.collect(measured(4_000_000.0, 2, 0.1, 0.1, 0.1))
        assertNull(reset.jitterBufferTargetMs); assertNull(reset.jitterBufferMinimumMs)
        val changed = collector.collect(samples(video(5_000_000.0, id = "other")))
        assertNull(changed.jitterBufferMs); assertNull(changed.jitterBufferTargetMs)
    }
    @Test fun absentBufferTargetAndMinimumStayUnknownAndDoNotReplaceTheObservedBuffer() {
        val collector = StreamStatsCollector()
        collector.collect(samples(video(1_000_000.0)))
        val result = collector.collect(samples(video(2_000_000.0, buffer = 9.6, emitted = 660)))
        assertEquals(60.0, result.jitterBufferMs!!, 0.001)
        assertNull(result.jitterBufferTargetMs); assertNull(result.jitterBufferMinimumMs)
        assertTrue(result.overlay(InputMetrics(), "renderer").contains("alvo n/d ms | mínimo de rede n/d ms"))
    }
}
