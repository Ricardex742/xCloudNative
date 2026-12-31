package com.xcloud.tclnative

import com.xcloud.tclnative.diagnostics.HealthPoint
import com.xcloud.tclnative.diagnostics.SessionHealth
import com.xcloud.tclnative.settings.StreamNetworkMode
import com.xcloud.tclnative.webrtc.*
import com.xcloud.tclnative.webrtc.VideoBitrateStats.State
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AdaptiveVideoBitrateTest {
    private val hq = StreamResolution.HD_1080_HQ
    private fun controller(mode: StreamNetworkMode = StreamNetworkMode.DEFAULT, cap: Int = 0,
                           restart: Int? = null) = AdaptiveVideoBitrate(hq,false,cap,mode,restart)
    private val ok = StreamMetrics(bitrateMbps=18.0, intervalSeconds=1.0, receivedPackets=1540,
        packetLossPercent=0.0, rttMs=40.0, jitterMs=3.0, selectedPairId="current", videoStreamId="stream")
    private val stressed = ok.copy(rttMs=80.0,jitterMs=16.0,bitrateMbps=12.0,incomingKbps=10000)
    private val audio = "v=0\r\nm=audio 9 RTP/AVPF 111\r\na=rtpmap:111 opus/48000/2\r\n"
    private val sdp = audio + "m=video 9 RTP/AVPF 96 97\r\na=rtpmap:96 H264/90000\r\n" +
        "a=fmtp:96 profile-level-id=4d001f;packetization-mode=1\r\na=rtpmap:97 rtx/90000\r\na=fmtp:97 apt=96\r\n"

    @Test fun alternatingPeaksWithOverheadUseCorroboratedCapacityOnly() {
        fun hint(loss: Double, ceiling: Int): Int {
            val policy = controller()
            repeat(5) { policy.observe(it * 1000L, ok.copy(incomingKbps = 30000)) }
            val peak = stressed.copy(packetLossPercent = loss, bitrateMbps = 7.5, incomingKbps = ceiling)
            val quiet = ok.copy(bitrateMbps = 5.6)
            return (5..9).map { policy.observe(it * 1000L, if (it % 2 == 1) peak else quiet)!! }
                .last().nextStartKbps
        }
        assertTrue(hint(2.6, 8100) in 7500..8100)
        assertTrue(hint(0.0, 8100) > 8100)
        assertTrue(hint(2.6, 30000) > 8100)
    }

    @Test fun liveControlUsesTheActualAdaptiveEnvelopeOnlyWhenEnabled() {
        for (enabled in listOf(false, true)) {
            val policy = AdaptiveVideoBitrate(hq, false, 22000, StreamNetworkMode.DEFAULT, enabled = enabled)
            val live = LiveVideoBitrate(StreamNetworkMode.DEFAULT)
            val sent = mutableListOf<Int>()
            for (i in 0..48) {
                val media = (if (i in 6..13) stressed.copy(packetLossPercent = 2.6,
                    bitrateMbps = 18.0) else ok.copy(incomingKbps = 30000)).copy(decodedFrames = 60)
                val t = i * 1000L
                live.observe(t, media, policy.observe(t, media)) { payload ->
                    sent.add(JSONObject(String(payload, Charsets.UTF_8)).getInt("bitratebps") / 1000)
                    true
                }
            }
            if (enabled) {
                assertTrue(sent.first() in policy.offer.minKbps until 18000)
                assertTrue(sent.zipWithNext().all { (a, b) -> b > a })
                assertEquals(22000, sent.last())
            } else assertTrue(sent.isEmpty())
        }
    }

    @Test fun noUnrequestedChangesToAudioRtxResolutionOrCaps() {
        for (profile in StreamResolution.entries) for (mode in StreamNetworkMode.entries)
            for (cap in listOf(0,1,1000,1500,5000,10000,20000,37000,60000)) {
                val policy = AdaptiveVideoBitrate(profile,false,cap,mode)
                val offer = policy.offer
                val old = StreamProfile.budget(profile,false,cap,mode)
                assertEquals(old.maxKbps,offer.maxKbps)
                assertEquals(old.startKbps,offer.startKbps)
                assertTrue(offer.minKbps in 1000..offer.startKbps)
                assertTrue(offer.minKbps<=old.minKbps)
                if (mode == StreamNetworkMode.NONE) assertEquals(old,offer)
                val result = StreamProfile.receiveSdp(sdp,offer)
                assertTrue(result.startsWith(audio))
                assertTrue(result.contains("b=TIAS:${old.maxKbps * 1000}\r\n"))
                assertTrue(result.contains("a=fmtp:97 apt=96\r\n"))
                assertTrue(result.contains("profile-level-id=4d001f;packetization-mode=1;x-google-min-bitrate=${offer.minKbps}"))
                assertEquals(result,StreamProfile.receiveSdp(result,offer))
            }
        assertEquals(5000,controller().offer.minKbps)
        assertEquals(1000,controller(cap=2500,restart=300).offer.startKbps)
        assertEquals(2500,controller(cap=2500,restart=8000).offer.startKbps)
    }

    @Test fun noFactoryOverrideForVoiceCompatibilityQualityOrOptOut() {
        val compatible = AdaptiveVideoBitrate(hq,true,0,StreamNetworkMode.DEFAULT,1200)
        assertEquals(StreamProfile.budget(hq,true,0),compatible.offer)
        for (p in listOf(compatible, controller(StreamNetworkMode.NONE),
            AdaptiveVideoBitrate(hq,false,0,StreamNetworkMode.LATENCY,1200,false))) {
            assertNull(p.observe(1000,ok))
            assertEquals("",p.receiverTrial(false))
        }
        assertEquals("",controller().receiverTrial(true))
        assertEquals("",controller(StreamNetworkMode.QUALITY).receiverTrial(false))
        assertTrue(controller().receiverTrial(false).endsWith("Enabled-0.80/"))
        assertTrue(controller(StreamNetworkMode.LATENCY).receiverTrial(false).endsWith("Enabled-0.78/"))
    }

    @Test fun congestionLowersOnlyANewOfferAndRecoversAfterCleanIntervals() {
        val p = controller()
        p.observe(1000,ok)
        assertEquals(State.WATCH,p.observe(2000,stressed)!!.state)
        assertNull(p.restart(2300,hq,0))
        assertEquals(State.CONGESTED,p.observe(3000,stressed)!!.state)
        assertEquals(15000,p.restart(3500,hq,0))
        p.observe(4000,stressed)
        p.observe(5000,stressed)
        assertEquals(15000,p.restart(5500,hq,0))
        val next = p.observe(6000,stressed)!!.nextStartKbps
        assertEquals(11250,next)
        val second = controller(restart=p.restart(6200,hq,0))
        assertTrue(StreamProfile.receiveSdp(sdp,second.offer).contains("x-google-start-bitrate=11250;x-google-max-bitrate=30000"))
        assertEquals(20000,p.offer.startKbps)
        for (i in 1..3) assertEquals(next,second.observe(7000L+i*1000,ok)!!.nextStartKbps)
        var rate = next
        for (i in 4..15) {
            val step = second.observe(7000L+i*1000,ok)!!
            assertTrue(step.nextStartKbps in rate..20000)
            rate = step.nextStartKbps
        }
        assertEquals(20000,rate)
        assertNull(second.restart(23000,hq,0))
    }

    @Test fun staticScenesDecodeDropsAndIsolatedBurstsDoNotReduceQuality() {
        val p = controller()
        val quiet = ok.copy(fps=12.0,bitrateMbps=0.65,droppedFrames=24,decodeMs=45.0,
            repair=VideoRepairStats(8,18,0,0,1,12))
        repeat(60) {
            val s = when(it%5) {
                1 -> stressed.copy(packetLossPercent=6.0)
                2 -> quiet
                3 -> ok.copy(rttMs=95.0)
                4 -> ok.copy(incomingKbps=4500)
                else -> ok
            }
            assertEquals(20000,p.observe(1000L*it,s)!!.nextStartKbps)
        }
    }

    @Test fun absentReportsDuringDisconnectionDoNotRefreshTheLastHint() {
        val p=controller()
        p.observe(1000,ok)
        p.observe(2000,stressed)
        p.observe(3000,stressed)
        p.observe(12000,StreamMetrics())
        assertEquals(15000,p.restart(12500,hq,0))
        assertNull(p.restart(18001,hq,0))
    }

    @Test fun staleOrDifferentConnectionsCannotInheritCuts() {
        for (m in listOf(ok.copy(selectedPairId="other"),ok.copy(videoStreamId="new"),
            ok.copy(intervalSeconds=null),ok)) {
            val p=controller()
            p.observe(1000,ok)
            p.observe(2000,stressed)
            p.observe(3000,stressed)
            assertNull(p.restart(4000,hq,12000))
            assertNull(p.restart(4000,StreamResolution.HD_720,0))
            assertNull(p.restart(1000,hq,0))
            assertNull(p.restart(18001,hq,0))
            assertEquals(20000,p.observe(if (m==ok) 7500 else 4000,m)!!.nextStartKbps)
        }
    }

    @Test fun sustainedLossHasABoundedFloorAndMissingStatisticsCannotConfirmLoss() {
        val p = controller(StreamNetworkMode.QUALITY)
        val loss = ok.copy(packetLossPercent=8.0,bitrateMbps=1.0)
        p.observe(1000,loss)
        p.observe(2000,loss)
        assertNull(p.restart(2100,hq,0))
        for (bad in listOf(loss.copy(rttMs=Double.NaN),loss.copy(receivedPackets=5),
            loss.copy(bitrateMbps=null),loss.copy(intervalSeconds=4.5))) {
            assertEquals(State.LEARNING,p.observe(3000,bad)!!.state)
            assertNull(p.restart(3000,hq,0))
        }
        repeat(42) { p.observe(4000L+1000L*it,loss) }
        assertEquals(1000,p.restart(46000,hq,0))
    }

    @Test fun sustainedPressureCannotDriveTheHintBelowTheSupportedRate() {
        val p=controller()
        p.observe(0,ok)
        val m=stressed.copy(bitrateMbps=10.0,packetLossPercent=3.0)
        assertEquals(20000,p.observe(1000,m)!!.nextStartKbps)
        assertEquals(12000,p.observe(2000,m)!!.nextStartKbps)
        for (i in 3..60) {
            val hint=p.observe(i*1000L,m)!!.nextStartKbps
            if(i>=5) assertEquals(9000,hint)
        }
        assertEquals(9000,p.restart(60500,hq,0))
        assertEquals(30000,p.offer.maxKbps)
    }

    @Test fun singleLowVbrIntervalDoesNotDefineCapacityDuringPressure() {
        val p=controller()
        p.observe(1000,ok)
        val warm=stressed.copy(bitrateMbps=18.0,incomingKbps=null)
        p.observe(2000,warm)
        val dip=p.observe(3000,warm.copy(bitrateMbps=1.0))!!
        assertEquals(16200,dip.nextStartKbps)
    }

    @Test fun cleanButConstrainedLinkDoesNotImmediatelyOvershootOnReconnect() {
        val p=controller(restart=6500)
        val limited=ok.copy(incomingKbps=10000,bitrateMbps=8.5)
        repeat(25) { p.observe(1000L*it,limited) }
        assertEquals(9500,p.restart(25000,hq,0))
        assertEquals(9500,p.observe(25000,ok.copy(incomingKbps=30000))!!.nextStartKbps)
        repeat(5) { p.observe(26000L+1000L*it,ok.copy(incomingKbps=30000)) }
        assertNull(p.restart(31000,hq,0))
    }

    @Test fun spareCapacityAcceleratesRecoveryOnlyAfterRepeatedEvidence() {
        val p=controller(restart=8000)
        repeat(3) { p.observe(it*1000L,ok.copy(bitrateMbps=5.0)) }
        assertEquals(9000,p.observe(3000,ok)!!.nextStartKbps)
        assertEquals(11250,p.observe(4000,ok)!!.nextStartKbps)
    }

    @Test fun intermittentQueueGrowthNeedsCorroborationAcrossSeveralBursts() {
        for (mode in listOf(StreamNetworkMode.DEFAULT,StreamNetworkMode.QUALITY)) {
            val p=controller(mode)
            val plain=controller(mode)
            val count=if(mode==StreamNetworkMode.QUALITY) 4 else 3
            repeat(count) { i ->
                val t=2000L*i
                p.observe(t,ok)
                plain.observe(t,ok)
                assertNull(p.restart(t,hq,0))
                val m=p.observe(t+1000,stressed)!!
                if (i+1==count) {
                    assertEquals(State.CONGESTED,m.state)
                    assertTrue(m.nextStartKbps < 20000)
                } else assertEquals(20000,m.nextStartKbps)
                assertEquals(20000,plain.observe(t+1000,ok.copy(packetLossPercent=2.1))!!.nextStartKbps)
            }
        }
    }

    @Test fun missingCapacityCannotEraseTheLimitOrExtendItForever() {
        val p=controller(restart=8000)
        val low=ok.copy(bitrateMbps=8.0,incomingKbps=10000)
        repeat(15) { i ->
            val rate=p.observe(i*1000L,if (i%3==0) low else low.copy(incomingKbps=null))!!
            assertTrue(rate.nextStartKbps<=9500)
        }
        assertEquals(9500,p.observe(15000,ok.copy(incomingKbps=35000))!!.nextStartKbps)
        assertTrue(p.observe(16000,ok)!!.nextStartKbps>9500)
        repeat(6) { p.observe(17000L+it*1000,ok) }
        assertNull(p.restart(23000,hq,0))
    }

    @Test fun oneHighEstimateCannotSpeedRecoveryAcrossGapsOrRouteChanges() {
        val p=controller(restart=7000)
        val low=ok.copy(bitrateMbps=7.0,incomingKbps=8000)
        repeat(15) { i ->
            val capacity=when(i%4) { 2 -> 30000; 3 -> null; else -> 8000 }
            val rate=p.observe(i*1000L,low.copy(incomingKbps=capacity))!!
            assertTrue(rate.nextStartKbps<=7600)
        }
        assertEquals(20000,p.observe(15000,ok.copy(selectedPairId="next"))!!.nextStartKbps)
        val fast=controller(restart=8000)
        repeat(3) { i ->
            assertEquals(8000,fast.observe(i*1000L,ok.copy(incomingKbps=30000))!!.nextStartKbps)
        }
        assertEquals(12000,fast.observe(3000,ok.copy(incomingKbps=30000))!!.nextStartKbps)
        assertEquals(8000,fast.offer.startKbps)
    }

    @Test fun threeCorroboratedIntervalsCanBringTheNextStartBelowTheBottleneck() {
        val p=controller()
        val m=stressed.copy(bitrateMbps=11.5,incomingKbps=11500,packetLossPercent=3.0)
        p.observe(0,ok)
        assertEquals(20000,p.observe(1000,m)!!.nextStartKbps)
        assertEquals(12000,p.observe(2000,m)!!.nextStartKbps)
        assertEquals(10350,p.observe(3000,m)!!.nextStartKbps)
        assertEquals(20000,p.offer.startKbps)
        assertEquals(10350,p.restart(3001,hq,0))
        val quality=controller(StreamNetworkMode.QUALITY)
        quality.observe(0,ok)
        repeat(2) { quality.observe(1000L+1000*it,m) }
        assertNull(quality.restart(2001,hq,0))
    }

    @Test fun variableScenesAndOneSpikeDoNotEraseTheLearnedBound() {
        val p=controller()
        p.observe(0,ok)
        repeat(5) { i ->
            p.observe(1000L+i*1000,stressed.copy(bitrateMbps=10.0,incomingKbps=null,packetLossPercent=2.8))
        }
        repeat(12) { i ->
            val sample=if (i==6) ok.copy(incomingKbps=40000) else ok.copy(bitrateMbps=7.0)
            val rate=p.observe(6000L+1000*i,sample)!!.nextStartKbps
            assertTrue(rate in 9000..9500)
        }
        assertEquals(20000,p.observe(18000,ok.copy(selectedPairId="new"))!!.nextStartKbps)
    }

    @Test fun aSmallLossCanPauseButCannotAdvanceTheRampWithoutRepeatedHeadroom() {
        for (estimate in listOf(28000,null)) {
            val p=controller(restart=8000)
            val m=ok.copy(incomingKbps=estimate)
            repeat(3) { p.observe(it*1000L,m) }
            assertEquals(8000,p.observe(3000,m.copy(packetLossPercent=0.4))!!.nextStartKbps)
            val next=p.observe(4000,m)!!.nextStartKbps
            if (estimate==null) assertEquals(8000,next) else assertTrue(next>8000)
            assertEquals(next,p.observe(5000,m.copy(packetLossPercent=0.4))!!.nextStartKbps)
            assertEquals(next,p.observe(6000,m)!!.nextStartKbps)
        }
    }

    @Test fun aQuietSceneBetweenBurstsDoesNotHideTheBottleneck() {
        val peak = stressed.copy(bitrateMbps = 7.0, incomingKbps = 7000, packetLossPercent = 2.6)
        val quiet = ok.copy(bitrateMbps = 5.0)
        fun afterThirdBurst(gap: StreamMetrics, evidence: StreamMetrics = peak,
                            mode: StreamNetworkMode = StreamNetworkMode.DEFAULT): Int {
            val p = controller(mode)
            p.observe(0, ok)
            listOf(evidence, gap, evidence, gap).forEachIndexed { i, m ->
                assertEquals(20000, p.observe(1000L * (i + 1), m)!!.nextStartKbps)
            }
            val rate = p.observe(5000L, peak)!!.nextStartKbps
            assertEquals(20000, p.offer.startKbps)
            return rate
        }
        assertEquals(7000, afterThirdBurst(quiet))
        assertEquals(10000, afterThirdBurst(quiet, peak.copy(incomingKbps = null)))
        assertEquals(12000, afterThirdBurst(ok))
        assertEquals(12000, afterThirdBurst(quiet.copy(incomingKbps = 30000)))
        assertEquals(20000, afterThirdBurst(quiet, mode = StreamNetworkMode.QUALITY))
    }

    @Test fun restoringTheOriginalStartRequiresRepeatedHeadroom() {
        for (estimate in listOf(30000, null)) {
            val p = controller(restart = 5000)
            val fast = ok.copy(incomingKbps = estimate)
            repeat(3) { p.observe(it * 1000L, fast) }
            assertEquals(7500, p.observe(3000L, fast)!!.nextStartKbps)
            val last = p.observe(4000L, fast.copy(incomingKbps = 30000))!!
            assertEquals(if (estimate == null) 11250 else 20000, last.nextStartKbps)
            assertEquals(5000, p.offer.startKbps)
        }
    }

    @Test fun capacityOnlyComesFromTheActiveIncomingPair() {
        val c = StreamStatsCollector()
        fun read(incoming: Double?): StreamMetrics = c.collect(listOf(
            RtcSample("v","inbound-rtp",1.0,mapOf("kind" to "video","transportId" to "t")),
            RtcSample("t","transport",1.0,mapOf("selectedCandidatePairId" to "live")),
            RtcSample("live","candidate-pair",1.0,buildMap {
                put("transportId","t")
                put("availableOutgoingBitrate",42000000)
                if (incoming != null) put("availableIncomingBitrate",incoming)
            }),
            RtcSample("old","candidate-pair",1.0,mapOf("availableIncomingBitrate" to 1234567))))
        assertEquals(10001,read(10001000.0).incomingKbps)
        for (v in listOf(null,0.0,Double.NaN,Double.POSITIVE_INFINITY,-50.0)) assertNull(read(v).incomingKbps)
    }

    @Test fun onlyAdvertisedVideoFeedbackAndTypedRatesSurviveExport() {
        val p = controller()
        p.answer(sdp+"a=rtcp-fb:97 goog-remb\r\na=rtcp-fb:96 transport-cc\r\n")
        assertEquals(VideoBitrateStats.Feedback.UNKNOWN,p.observe(1000,ok)!!.feedback)
        p.answer(sdp+"a=rtcp-fb:* goog-remb\r\na=rtcp-fb:96 transport-cc\r\n"+
            "a=extmap:5 http://www.ietf.org/id/draft-holmer-rmcat-transport-wide-cc-extensions-01\r\n")
        val stats = p.observe(2000,stressed)!!
        assertEquals(VideoBitrateStats.Feedback.BOTH,stats.feedback)
        val health = SessionHealth(points=listOf(HealthPoint(1000,null,null,null,null,null,videoBitrate=stats)))
        assertEquals(stats,SessionHealth.read(health.json()).points.single().videoBitrate)
        val current = StreamDiagnosticHistory()
        current.add(1000,ok.copy(videoBitrate=stats),InputMetrics())
        val sample = current.videoSamples().getJSONObject(0)
        assertEquals(stats,VideoBitrateStats.read(sample.getJSONObject("videoBitrate")))
        assertFalse(sample.toString().contains("current"))
        assertNull(VideoBitrateStats.read(JSONObject()))
        assertNull(VideoBitrateStats.read(stats.json().put("nextStartKbps",70000)))
    }
}
