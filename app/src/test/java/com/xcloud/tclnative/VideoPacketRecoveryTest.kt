package com.xcloud.tclnative

import com.xcloud.tclnative.webrtc.*
import com.xcloud.tclnative.diagnostics.HealthPoint
import com.xcloud.tclnative.diagnostics.SessionHealth
import org.junit.Assert.*
import org.junit.Test

class VideoPacketRecoveryTest {
    private val start = 10_000L
    private val playing = StreamMetrics(fps=60.0,intervalSeconds=1.0,rttMs=40.0,jitterMs=5.0)
    private fun video(t: Long, packets: Long, nack: Int = 1, decoded: Long = 11, loss: Int = 2,
                      pli: Int = 0, ssrc: Long = 1, received: Long = 10, rtx: Long = 0) =
        RtcSample("stream","inbound-rtp",t*1000.0,mapOf("kind" to "video","ssrc" to ssrc,
            "bytesReceived" to packets*1200,"packetsReceived" to packets,"packetsLost" to loss,
            "framesDecoded" to decoded,"framesReceived" to received,"nackCount" to nack,
            "pliCount" to pli,"retransmittedPacketsReceived" to rtx))
    private fun policy(m: StreamMetrics = playing) = VideoPacketRecovery().apply {
        observe(start,start,start-10,video(start,100),m) { error("cold") }
    }

    @Test fun pacingAppliesOnlyToLowLatencyAndKeepsUserPlayoutBudget() {
        assertEquals("",VideoLatencyPolicy.receiverTrials(null,false))
        for (limit in listOf(40,100)) {
            val delay = VideoLatencyPolicy.fieldTrials(limit)
            assertEquals(delay,VideoLatencyPolicy.receiverTrials(limit,true))
            assertEquals(delay+"WebRTC-ZeroPlayoutDelay/min_pacing:5ms,max_decode_queue_size:12/",
                VideoLatencyPolicy.receiverTrials(limit,false))
        }
    }

    @Test fun twoPostGapSamplesConfirmMissingReferencesOnlyAfterNativeRetransmissionWindow() {
        val p = policy()
        val frame = start+10
        val first = p.nextProbeMs(frame,frame)
        assertEquals(frame+240,first)
        assertEquals("stream",p.beginProbe())
        p.observe(first,first,frame,video(first,140,nack=4),null) { error("too early") }
        val second = p.nextProbeMs(first,frame)
        assertEquals(frame+320,second)
        p.beginProbe()
        var sent = 0
        p.observe(second,second,frame,video(second,149,nack=5),null) { sent++; true }
        p.observe(start+1000,start+1000,frame,video(start+1000,209,nack=6),playing) { sent++; true }
        assertEquals(1,sent)
        assertEquals(Long.MAX_VALUE,p.nextProbeMs(second+1000,second+999))
        assertTrue(p.diagnostics().contains("last_gap_ms=320"))
    }

    @Test fun nearThresholdPreviewWaitsForItsSafeWindow() {
        val last = start + 20
        val p = policy(playing.copy(rttMs = 108.0, jitterMs = 0.0))
        val first = p.nextProbeMs(last, last)
        assertEquals(last + 240, first)
        p.beginProbe()
        p.observe(first, first, last, video(first, 140), null) { error("preview") }
        assertEquals(last + 336, p.nextProbeMs(first, last))
        val short = policy(playing.copy(rttMs = 102.0, jitterMs = 0.0))
        assertEquals(last + 324, short.nextProbeMs(last, last))
    }

    @Test fun finalSilentCheckExpiresWithTheGapEvenIfTheQueueIsBusy() {
        val last = start + 20
        val path = playing.copy(rttMs = 65.0)
        val p = policy(path)
        val full = last + 2020
        val sample = last + 2160
        p.observe(full, full, last, video(full, 100), path.copy(fps = 0.0)) { error("quiet") }
        p.observe(sample, sample, last, video(sample, 100), null) { error("quiet") }
        val t = p.nextProbeMs(sample, last)
        assertEquals(last + 2320, t)
        p.beginProbe()
        p.observe(t + 35, t, last, video(t, 160, nack = 4), null) { error("queue first") }
        assertTrue(p.waitingForControl)
        assertTrue(p.nextControlCheckMs <= last + 2400)
        p.controlReady(last + 2401, last, last + 2401, true) { error("expired") }
        assertFalse(p.waitingForControl)
    }

    @Test fun longPathCanConfirmAtTheBudgetWithoutSpendingAnotherRoundTrip() {
        val frame = start+10
        for (case in 0..5) {
            val high = policy(playing.copy(rttMs=220.0,jitterMs=20.0))
            val first = high.nextProbeMs(frame,frame)
            assertTrue(first in frame+240..frame+420)
            high.beginProbe()
            high.observe(first,first,frame,video(first,140,nack=2,decoded=14),null) { error("early") }
            val due = high.nextProbeMs(first,frame)
            assertEquals(frame+640,due)
            high.beginProbe()
            val last = if (case==1) due-10 else frame
            val sample = video(due,if (case==2) 140 else 180,nack=2,
                decoded=if (case==3) 15 else 14,pli=if (case==4) 1 else 0,ssrc=if(case==5) 2 else 1)
            high.observe(due,due,last,sample,null) { error("queue not yet checked") }
            assertEquals(case==0,high.waitingForControl)
            var sent = 0
            high.controlReady(due,last,due,true) { sent++; true }
            assertEquals(if (case==0) 1 else 0,sent)
        }
    }

    @Test fun fourFramesDuringThePreviewCanProveAReferenceStallAtTheNativeBudget() {
        val frame = start + 10
        for (case in 0..6) {
            // Budget 380 ms. Recovery sees only complete frames, no explicit loss.
            val p = policy(playing.copy(rttMs = 120.0))
            val first = p.nextProbeMs(frame, frame)
            p.beginProbe()
            p.observe(first, first, frame, video(first, 140), null) { error("preview") }
            val due = p.nextProbeMs(first, frame)
            assertEquals(frame + 380, due)
            p.beginProbe()
            val sample = video(due, if (case == 2) 141 else 190, received = if (case == 1) 13 else 14,
                decoded = if (case == 3) 12 else 11, pli = if (case == 4) 1 else 0,
                ssrc = if (case == 5) 2 else 1)
            val progress = if (case == 6) due - 3 else frame
            p.observe(due, due, progress, sample, null) { error("queue check first") }
            assertEquals(case == 0, p.waitingForControl)
            var sent = 0
            p.controlReady(due, progress, due, true) { sent++; true }
            assertEquals(if (case == 0) 1 else 0, sent)
        }
    }

    @Test fun blockedControlRechecksTrafficOnlyAfterEvidenceExpiresAndPreservesTheFallback() {
        val last = start + 10
        for (case in 0..6) {
            val p = policy(playing.copy(rttMs = 120.0))
            val a = last + 240
            val b = last + 380
            p.observe(a, a, last, video(a, 140, nack = 3), null) { error("early") }
            p.observe(b, b, last, video(b, 170, nack = 3), null) { false }
            val deadline = b + 470
            assertEquals(deadline, p.nextProbeMs(b, last))
            var now = b
            while (p.nextControlCheckMs != Long.MAX_VALUE) {
                val check = p.nextControlCheckMs
                assertTrue(check in (now + 1)..(b + 320))
                now = check
                p.controlReady(check, last, check, false) { error("busy") }
            }
            val refresh = p.nextProbeMs(now, last)
            assertTrue(refresh in (b + 321)..(deadline - 80))
            p.beginProbe()
            val sample = video(refresh, if (case == 2) 170 else 230, nack = 3,
                decoded = if (case == 3) 12 else 11, pli = if (case == 4) 1 else 0,
                ssrc = if (case == 5) 2 else 1)
            val progress = if (case == 6) refresh - 1 else last
            p.observe(refresh, refresh, progress, sample, null) { error("queue check first") }
            var sent = 0
            p.controlReady(refresh, progress, refresh, case != 1) { sent++; true }
            assertEquals(if (case == 0) 1 else 0, sent)
            if (case == 1) {
                assertEquals(deadline, p.nextProbeMs(refresh, last))
                assertEquals(refresh + 16, p.nextControlCheckMs)
            }
        }
    }

    @Test fun regularLossReportNearBudgetDoesNotCostAnExtraRoundTrip() {
        val path = playing.copy(rttMs = 220.0, fps = 0.0)
        val last = start + 500
        val report = start + 1000
        for (case in 0..3) {
            val p = policy(playing.copy(rttMs = 220.0))
            p.observe(report, report, last, video(report, 160, nack = 4), path) { error("early") }
            val check = p.nextProbeMs(report, last)
            assertEquals(last + 580, check)
            p.beginProbe()
            p.observe(check, check, last, video(check, if (case == 1) 160 else 200, nack = 4,
                decoded = if (case == 2) 12 else 11, pli = if (case == 3) 1 else 0), null) {
                error("queue check first")
            }
            assertEquals(case == 0, p.waitingForControl)
            if (case != 0) assertEquals(report + 220, p.nextProbeMs(check, last))
        }
    }

    @Test fun lossInRegularSampleDuringRttGraceIsRememberedOnlyWhileFrozen() {
        val frame = start + 800
        for (resumed in listOf(false,true)) {
            val p = policy(playing.copy(rttMs=120.0))
            val regular = start + 1000
            p.observe(regular,regular,frame,video(regular,180,nack=8),playing.copy(rttMs=120.0)) {
                error("must wait for native retransmission")
            }
            val next = p.nextProbeMs(regular,frame)
            assertEquals(frame+380,next)
            var attempts = 0
            p.observe(next,next,if(resumed) next-5 else frame,video(next,189,nack=8),null) {
                attempts++
                true
            }
            assertEquals(if(resumed) 0 else 1,attempts)
        }
    }

    @Test fun aRegularSampleCannotBypassTheShortGapGuardOrNativePliGrace() {
        val frame = start + 5
        val p = policy()
        p.observe(frame+30,frame+30,frame,video(frame+30,105,nack=4),playing) { error("early") }
        p.observe(frame+240,frame+240,frame,video(frame+240,207,nack=5),null) { error("brief") }
        p.observe(frame+380,frame+380,frame,video(frame+380,221,nack=6,pli=1),null) { error("pli") }
        val grace = p.nextProbeMs(frame+380,frame)
        assertEquals(frame+500,grace)
        var attempts = 0
        p.observe(grace,grace,frame,video(grace,290,nack=6,pli=1),null) { attempts++; true }
        assertEquals(1,attempts)
    }

    @Test fun intermittentVideoNeverCreatesAnUnboundedStatsLoop() {
        val p = policy()
        var count = 0
        for (i in 1..6) {
            val last = start+i*350
            val now = last+240
            if (p.nextProbeMs(now,last) <= now) {
                count++
                p.beginProbe()
                p.observe(now,now,last,video(now,100L+10*i,nack=i),null) { error("fresh frame") }
            }
        }
        assertEquals(4,count)
        p.reset()
        assertEquals(Long.MAX_VALUE,p.nextProbeMs(start+6000,start+5700))
    }

    @Test fun noRepairOnBlackoutLateReportCounterResetOrNewDecoderProgress() {
        val frame = start+10
        val t = start+500
        for (case in 0..8) {
            val p = policy()
            p.observe(t,t,frame,video(t,190,nack=3),null) { error("first") }
            val end = t+250
            val sample = when(case) {
                0 -> video(end,190)
                1 -> video(end,320,ssrc=2)
                2 -> video(end,15)
                3 -> video(end,225,decoded=12)
                4 -> video(end,246,pli=1)
                5 -> null
                else -> video(end,201)
            }
            if (case==6) p.reset()
            p.observe(end,if(case==7) end-455 else end,if(case==8) end-3 else frame,sample,null) {
                error("unexpected request in case $case")
            }
        }
    }

    @Test fun noProbeOnSlowOrUnmeasuredStreamAndBoundedPollingWhenControlIsBusy() {
        for (fps in listOf(null,0.0,8.0))
            assertEquals(Long.MAX_VALUE,policy(playing.copy(fps=fps)).nextProbeMs(start+600,start))
        val p = policy()
        var attempts = 0
        for (i in 1..2) {
            val t = start+i*300
            p.beginProbe()
            p.observe(t,t,start+1,video(t,100L+10*i,nack=2),null) { attempts++;false }
        }
        assertEquals(1,attempts)
        val retry = p.nextProbeMs(start+700,start+1)
        assertEquals(start+910,retry)
        p.observe(start+800,start+800,start+1,video(start+800,130,nack=2),playing) { error("backoff") }
        p.beginProbe()
        p.observe(retry,retry,start+1,video(retry,140,nack=2),null) { attempts++;false }
        assertEquals(2,attempts)
        val final = p.nextProbeMs(retry,start+1)
        assertEquals(retry+500,final)
        p.beginProbe()
        p.observe(final,final,start+1,video(final,160,nack=2),null) { attempts++;false }
        assertEquals(3,attempts)
        p.observe(final+500,final+500,start+1,video(final+500,170,nack=3),playing) { error("exhausted") }
        assertEquals(Long.MAX_VALUE,p.nextProbeMs(final+500,start+1))
        assertTrue(p.diagnostics().contains("refused=3"))
        p.keyframeSent(start+2000)
        assertEquals(Long.MAX_VALUE,p.nextProbeMs(start+2300,start+2100))
    }

    @Test fun retryNeedsFreshTrafficAndRespectsProgressManualRequestAndNativeFeedback() {
        for (case in 0..4) {
            val p = policy()
            val last = start+10
            val a = last+250
            val b = last+390
            p.observe(a,a,last,video(a,140,nack=5),null) { error("early") }
            p.observe(b,b,last,video(b,170,nack=5),null) { false }
            val retry = p.nextProbeMs(b,last)
            if (case == 1) p.keyframeSent(b+80)
            var sent = 0
            p.observe(retry,retry,if (case == 2) retry-3 else last,
                video(retry,if (case == 3) 170 else 240,nack=5,pli=if (case == 4) 1 else 0),null) { sent++;true }
            assertEquals(if (case == 0) 1 else 0,sent)
        }
    }

    @Test fun blackoutWaitsForLivePacketsAndLeavesRoomForARecoveryProbe() {
        val p = policy()
        val last = start+10
        var now = last
        var sent = 0
        repeat(4) {
            val next = p.nextProbeMs(now,last)
            assertTrue(next-now in 65..550)
            now=next
            p.beginProbe()
            p.observe(now,now,last,video(now,if (it<3) 100 else 150,nack=4),null) { sent++;true }
            assertEquals(if (it<3) 0 else 1,sent)
        }
        assertEquals(Long.MAX_VALUE,p.nextProbeMs(now,last))
    }

    @Test fun earlierReferenceCheckRequiresFreshProgressOnTheNetworkOnly() {
        val last=start+10
        for (case in 0..6) {
            val p=policy()
            val a=p.nextProbeMs(last,last)
            p.beginProbe()
            p.observe(a,a,last,video(a,150),null) { error("early") }
            val b=p.nextProbeMs(a,last)
            assertEquals(last+320,b)
            p.beginProbe()
            val sample=video(b,if(case==1) 150 else 180, decoded=if(case==2) 12 else 11,
                pli=if(case==3) 1 else 0, received=if(case==4) 13 else 14)
            val progress=if(case==5) b-4 else last
            if (case==6) p.keyframeSent(b-10)
            p.observe(b,b,progress,sample,null) { error("check queue first") }
            assertEquals(case==0,p.waitingForControl)
            if (case==4) assertEquals(last+420,p.nextProbeMs(b,last))
            var sent=0
            p.controlReady(b,progress,b,true) { sent++;true }
            assertEquals(if(case==0) 1 else 0,sent)
        }
    }

    @Test fun recoveryInsideSilentBackoffPreservesTheNormalDeadline() {
        val last=start+10
        val path=playing.copy(rttMs=88.0,jitterMs=12.0)
        for (recovered in listOf(true,false)) {
            val p=policy(path)
            val t=last+790
            p.observe(t,t,last,video(t,100),path.copy(fps=0.0)) { error("silent") }
            val first=p.nextProbeMs(t,last)
            p.beginProbe()
            p.observe(first,first,last,video(first,100),null) { error("silent") }
            val check=p.nextProbeMs(first,last)
            assertTrue(check in first+80 until t+484)
            p.beginProbe()
            val sample=if(recovered) video(check,180,nack=4) else video(check,100)
            p.observe(check,check,last,sample,null) { error("queue first") }
            assertEquals(recovered,p.waitingForControl)
            if (!recovered) assertEquals(t+484,p.nextProbeMs(check,last))
            var sends=0
            p.controlReady(check,last,check,true) { sends++;true }
            assertEquals(if (recovered) 1 else 0,sends)
        }
    }

    @Test fun noLossNeedsSeveralCompleteFramesToShortenTheGracePeriod() {
        for (count in 0..4) {
            val p = policy()
            val frame=start+10
            p.observe(frame+225,frame+225,frame,video(frame+225,150),null) { error("early") }
            var sent=0
            p.observe(frame+430,frame+430,frame,video(frame+430,190,received=10L+count),null) { sent++;true }
            assertEquals(if(count<3) 0 else 1,sent)
        }
    }

    private fun refused(): VideoPacketRecovery = policy().apply {
        val last=start+10
        observe(last+240,last+240,last,video(last+240,140,nack=3),null) { error("early") }
        observe(last+320,last+320,last,video(last+320,180,nack=3),null) { false }
        assertTrue(waitingForControl)
    }

    @Test fun drainWakesOnlyThePendingRequestWithNoExtraStatsCall() {
        val p=refused()
        val t=start+330
        assertEquals(t+16,p.nextControlCheckMs)
        p.controlReady(t+1,start+10,t-1,true) { error("old signal") }
        assertEquals(t+16,p.nextControlCheckMs)
        p.controlReady(t+16,start+10,t+16,false) { error("still full") }
        assertEquals(t+20,p.nextControlCheckMs)
        p.controlReady(t+20,start+10,t+20,false) { error("busy at confirmation") }
        assertEquals(t+32,p.nextControlCheckMs)
        p.controlReady(t+50,start+10,t+50,false) { error("still queued") }
        assertEquals(t+66,p.nextControlCheckMs)
        p.controlReady(t+70,start+10,t+70,false) { error("late check") }
        assertEquals(t+82,p.nextControlCheckMs)
        var calls=0
        p.controlReady(t+90,start+10,t+85,true) { calls++;true }
        p.controlReady(t+92,start+10,t+92,true) { error("duplicate") }
        assertEquals(1,calls)
        assertFalse(p.waitingForControl)
        assertEquals(Long.MAX_VALUE,p.nextControlCheckMs)
        assertTrue(p.diagnostics().contains("drain_requests=1"))
        assertTrue(p.diagnostics().contains("probes=0"))
    }

    @Test fun missedDrainUsesTheConfirmationDeadlineWithoutMovingThePeriodicCheck() {
        val last=start+10
        val p=policy(playing.copy(rttMs=50.0,jitterMs=15.0))
        p.observe(last+280,last+280,last,video(last+280,140,nack=3),null) { error("early") }
        p.observe(last+360,last+360,last,video(last+360,180,nack=3),null) { false }
        assertEquals(last+376,p.nextControlCheckMs)
        p.controlReady(last+380,last,last+380,false) { error("late check") }
        assertEquals(last+392,p.nextControlCheckMs)
        p.controlReady(last+392,last,last+392,false) { error("full") }
        assertEquals(last+400,p.nextControlCheckMs)
        p.controlReady(last+400,last,last+400,false) { error("full") }
        assertEquals(last+408,p.nextControlCheckMs)
        p.controlReady(last+408,last,last+408,false) { error("full") }
        assertEquals(last+424,p.nextControlCheckMs)
        p.controlReady(last+424,last,last+424,true) { true }
        assertFalse(p.waitingForControl)
        assertTrue(p.diagnostics().contains("probes=0"))
    }

    @Test fun lastDrainBeforeStatsCanAvoidAnExtraCollectionWithoutMovingTheRetry() {
        val last = start + 10
        for (available in listOf(true, false)) {
            val p = refused()
            val initial = last + 320
            val retry = initial + 310
            var now = initial
            while (true) {
                assertEquals(retry, p.nextProbeMs(now, last))
                val check = p.nextControlCheckMs
                assertTrue(check in (now + 1) until retry)
                if (check == retry - 1) break
                p.controlReady(check, last, check, false) { error("busy") }
                now = check
            }
            var sent = 0
            p.controlReady(retry - 1, last, retry - 1, available) { sent++; true }
            assertEquals(if (available) 1 else 0, sent)
            assertEquals(if (available) Long.MAX_VALUE else retry, p.nextProbeMs(retry - 1, last))
            assertTrue(p.diagnostics().contains("probes=0"))
        }
    }

    @Test fun regularReportCanIntersectTheBackoffWithoutLosingTheNextCheck() {
        val p=refused()
        val last=start+10
        val report=last+560
        p.observe(report+4,report,last,video(report,215,nack=4),playing) { error("backoff") }
        assertTrue(p.nextControlCheckMs<=report+4)
        var sent=0
        p.controlReady(report+4,last,report+4,true) { sent++; true }
        p.controlReady(report+5,last,report+5,true) { error("duplicate") }
        assertEquals(1,sent)
    }

    @Test fun drainCannotOutliveVideoProgressManualRequestsOrMissingRtp() {
        for (event in 0..6) {
            val p=refused()
            val t=start+485
            val last=start+10
            when(event) {
                0 -> p.keyframeSent(t-15)
                1 -> p.reset()
                2 -> p.observe(t,t,last,video(t,180,nack=3),null) { error("silent") }
                3 -> p.observe(t,t,last,video(t,200,nack=3,pli=1),null) { error("native") }
                4 -> p.observe(t,t,last,video(t,200,nack=3,ssrc=2),null) { error("new stream") }
            }
            val now=if (event==5) t+300 else t+10
            p.controlReady(now,if(event==6) t else last,now,true) { error("invalid retry $event") }
            assertFalse(p.waitingForControl)
        }
    }

    @Test fun repeatedRefusalsHaveOneLastOpportunityOnlyWhenTheQueueIsEmpty() {
        val p=refused()
        val last=start+10
        repeat(2) { i ->
            val t=p.nextProbeMs(last+320,last)
            p.beginProbe()
            p.observe(t,t,last,video(t,200L+i*20,nack=4),null) { false }
        }
        assertEquals(Long.MAX_VALUE,p.nextProbeMs(start+1160,last))
        var attempted=0
        for (t in listOf(start+1180,start+1210,start+1300))
            p.controlReady(t,last,t,true) { attempted++;false }
        assertEquals(1,attempted)
        assertFalse(p.waitingForControl)
    }

    @Test fun lateDrainAfterThreeRefusalsNeedsANewFullReportWithFreshRtp() {
        val last=start+10
        for (flowing in listOf(true,false)) {
            val p=refused()
            repeat(2) { i ->
                val t=p.nextProbeMs(last+320,last)
                p.beginProbe()
                p.observe(t,t,last,video(t,200L+i*20,nack=4),null) { false }
            }
            val late=last+1500
            p.controlReady(late,last,late,true) { error("stale evidence") }
            assertEquals(Long.MAX_VALUE,p.nextControlCheckMs)
            assertEquals(Long.MAX_VALUE,p.nextProbeMs(late,last))
            val t=last+1700
            p.observe(t,t,last,video(t,if (flowing) 260 else 220,nack=4),playing) { error("queue first") }
            var sent=0
            p.controlReady(t,last,t,true) { sent++;true }
            assertEquals(if(flowing) 1 else 0,sent)
            assertFalse(p.waitingForControl)
        }
    }

    @Test fun silentNetworkHasBoundedChecksAndNoKeyframes() {
        val p=policy()
        val last=start+10
        var now=last
        var checks=0
        while(true) {
            val next=p.nextProbeMs(now,last)
            if (next==Long.MAX_VALUE) break
            assertTrue(next-now >= 65)
            now=next
            p.beginProbe()
            p.observe(now,now,last,video(now,100),null) { error("no packets") }
            assertTrue(++checks<=7)
        }
        assertTrue(checks>=4)
    }

    @Test fun preemptedPreviewCannotDisableTheSilenceLimit() {
        val high=playing.copy(rttMs=145.0,jitterMs=18.0)
        val p=policy(high)
        val last=start+850
        assertTrue(p.nextProbeMs(last,last)>start+1000)
        p.observe(start+1000,start+1000,last,video(start+1000,100),high.copy(fps=0.0)) { error("quiet") }
        var now=start+1000
        var count=0
        while (true) {
            val t=p.nextProbeMs(now,last)
            if (t==Long.MAX_VALUE) break
            assertTrue(t>now)
            p.beginProbe()
            p.observe(t,t,last,video(t,100),null) { error("quiet") }
            now=t
            assertTrue(++count<=7)
        }
        assertTrue(count>0)
        assertTrue(p.diagnostics().contains("silence_probes=$count"))
    }

    @Test fun lastBlackoutCheckLeavesTimeForDeliveryBeforeExpiry() {
        val p=policy()
        val last=start+20
        val m=playing.copy(fps=0.0)
        p.observe(last+300,last+300,last,video(last+300,100),m) { error("quiet") }
        p.observe(last+1340,last+1340,last,video(last+1340,100),m) { error("quiet") }
        p.observe(last+1820,last+1820,last,video(last+1820,100),null) { error("quiet") }
        val t=p.nextProbeMs(last+1860,last)
        assertEquals(last+2050,t)
        p.beginProbe()
        var sent=0
        p.observe(t+40,t,last,video(t,180,nack=4),null) { sent++; true }
        assertEquals(1,sent)
    }

    @Test fun anExtraLossCheckFitsOnlyIfThePreviousCallbackLeftRoom() {
        val path = playing.copy(rttMs = 170.0)
        val report = start + 1000
        val last = report - 400
        for (cost in listOf(20L, 65L)) {
            val p = policy(path)
            p.observe(report + cost, report, last, video(report, 160, nack = 3), path.copy(fps = 0.0)) {
                error("first post-gap observation")
            }
            val due = p.nextProbeMs(report + cost, last)
            val fallback = report + 170
            if (cost == 20L) {
                assertEquals(report + 80, due)
                p.beginProbe()
                p.observe(due + cost, due, last, video(due, 160, nack = 3), null) { error("no packets") }
                assertFalse(p.waitingForControl)
                assertEquals(fallback, p.nextProbeMs(due + cost, last))
            } else {
                assertEquals(fallback, due)
            }
        }
    }

    @Test fun fourCompleteFramesAlsoConfirmAStallBetweenOrdinaryReports() {
        val last = start + 10
        for (case in 0..5) {
            val p = policy()
            val first = last + 240
            val second = last + 340
            p.observe(first, first, last, video(first, 160), null) { error("too early") }
            val sample = video(second, if (case == 1) 161 else 220, received = if (case == 2) 13 else 14,
                decoded = if (case == 3) 12 else 11, pli = if (case == 4) 1 else 0)
            p.observe(second, second, last, sample, null) { error("check queue first") }
            assertEquals(case == 0 || case == 5, p.waitingForControl)
            var sent = 0
            p.controlReady(second, last, second, case != 5) { sent++; true }
            assertEquals(if (case == 0) 1 else 0, sent)
            if (case == 5) assertEquals(second + 16, p.nextControlCheckMs)
        }
    }

    @Test fun lastBlackoutIntervalCanDetectLivePacketsWithoutLosingItsFinalCheck() {
        val last = start + 10
        val path = playing.copy(rttMs = 90.0, jitterMs = 12.0)
        for (flowing in listOf(false, true)) {
            val p = policy(path)
            val t = last + 1660
            val final = last + 2050
            p.observe(last + 1340, last + 1340, last, video(last + 1340, 100), path.copy(fps = 0.0)) { error("silent") }
            p.observe(t, t, last, video(t, 100), null) { error("silent") }
            val middle = p.nextProbeMs(t, last)
            assertEquals((t + final) / 2, middle)
            p.beginProbe()
            p.observe(middle, middle, last, if (flowing) video(middle, 150, nack = 3) else video(middle, 100),
                null) { error("check queue first") }
            assertEquals(flowing, p.waitingForControl)
            if (!flowing) {
                assertEquals(final, p.nextProbeMs(middle, last))
                p.beginProbe()
                p.observe(final, final, last, video(final, 170, nack = 3), null) { true }
            } else {
                p.controlReady(middle, last, middle, true) { true }
            }
            assertTrue(p.diagnostics().contains("early_requests=1"))
        }
    }

    @Test fun expiredThirdRefusalRequiresNewTrafficAndAnEmptyQueue() {
        val last = start + 10
        for (case in 0..3) {
            val p = refused()
            val second = last + 630
            val third = last + 1130
            p.observe(second, second, last, video(second, 210, nack = 3), null) { false }
            p.observe(third, third, last, video(third, 260, nack = 3), playing.copy(fps = 0.0)) { false }
            assertTrue(p.diagnostics().contains("refused=3 "))
            while (p.nextControlCheckMs != Long.MAX_VALUE) {
                val check = p.nextControlCheckMs
                p.controlReady(check, last, check, false) { error("busy") }
            }
            val check = p.nextProbeMs(third + 320, last)
            assertEquals(third + 321, check)
            p.beginProbe()
            val sample = video(check, if (case == 1) 260 else 300, nack = 3, decoded = if (case == 2) 12 else 11)
            p.observe(check, check, last, sample, null) { error("check queue first") }
            var attempts = 0
            p.controlReady(check, last, check, case != 3) { attempts++; false }
            p.controlReady(check + 1, last, check + 1, false) { error("busy") }
            assertEquals(if (case == 0) 1 else 0, attempts)
            assertEquals(Long.MAX_VALUE, p.nextProbeMs(check + 2, last))
        }
    }

    @Test fun longBlockedQueueCanDrainBetweenChecksWithoutShiftingTheFallback() {
        val p = refused()
        val last = start + 10
        val first = last + 320
        val retry = p.nextProbeMs(first, last)
        for (offset in listOf(16L, 20L, 32L, 48L, 64L, 72L)) {
            val now = first + offset
            assertEquals(now, p.nextControlCheckMs)
            p.controlReady(now, last, now, false) { error("still queued") }
        }
        assertEquals(first + 80, p.nextControlCheckMs)
        assertEquals(retry, p.nextProbeMs(first + 72, last))
        var sent = 0
        p.controlReady(first + 80, last, first + 80, true) { sent++; true }
        assertEquals(1, sent)
        assertTrue(p.diagnostics().contains("probes=0"))
    }

    @Test fun lastCheckUsesTheExactEvidenceDeadlineOnlyOnce() {
        val last = start + 10
        val expiry = last + 640
        for (delay in 0L..1L) {
            val p = refused()
            p.controlReady(expiry - 7, last, expiry - 7, false) { error("busy") }
            assertEquals(expiry, p.nextControlCheckMs)
            var sent = 0
            p.controlReady(expiry + delay, last, expiry + delay, true) { sent++; true }
            assertEquals(if (delay == 0L) 1 else 0, sent)
            assertEquals(Long.MAX_VALUE, p.nextControlCheckMs)
        }
    }

    @Test fun slowStatsNeverRemoveTheReservedLastCheck() {
        val p = refused()
        val last = start + 10
        val second = last + 630
        val report = last + 800
        val third = report + 479
        p.observe(second, second, last, video(second, 210, nack = 3), null) { false }
        p.observe(report, report, last, video(report, 235, nack = 3), playing.copy(fps = 0.0)) { false }
        p.observe(third + 220, third, last, video(third, 260, nack = 3), null) { false }
        assertTrue(p.diagnostics().contains("refused=3 "))
        while (p.nextControlCheckMs != Long.MAX_VALUE) {
            val at = p.nextControlCheckMs
            p.controlReady(at, last, at, false) { error("busy") }
        }
        // Exactly 200 ms remain before the regular report.
        assertEquals(report + 800, p.nextProbeMs(third + 320, last))
    }

    @Test fun repeatedRefreshNeedsTrafficSinceTheMostRecentConfirmation() {
        val last = start + 10
        for (case in 0..4) {
            val p = refused()
            val second = last + 630
            val third = last + 1130
            p.observe(second, second, last, video(second, 210, nack = 3), null) { false }
            p.observe(third, third, last, video(third, 260, nack = 3), playing.copy(fps = 0.0)) { false }
            fun refresh(previous: Long, sample: (Long) -> RtcSample): Long {
                while (p.nextControlCheckMs != Long.MAX_VALUE) {
                    val at = p.nextControlCheckMs
                    p.controlReady(at, last, at, false) { error("busy") }
                }
                val next = p.nextProbeMs(previous + 320, last)
                assertEquals(previous + 321, next)
                p.beginProbe()
                p.observe(next, next, last, sample(next), null) { error("queue must drain first") }
                return next
            }
            val first = refresh(third) { video(it, 300, nack = 3) }
            val next = refresh(first) {
                when (case) {
                    1 -> video(it, 300, nack = 3)
                    2 -> video(it, 301, nack = 3)
                    3 -> video(it, 350, nack = 3, pli = 1)
                    4 -> video(first, 350, nack = 3)
                    else -> video(it, 350, nack = 3)
                }
            }
            var sent = 0
            p.controlReady(next, last, next, true) { sent++; true }
            assertEquals(if (case == 0) 1 else 0, sent)
            assertEquals(Long.MAX_VALUE, p.nextControlCheckMs)
        }
    }

    @Test fun highRttKeepsTheNativeFeedbackGracePeriod() {
        val p=policy(playing.copy(rttMs=150.0,jitterMs=18.0))
        val last=start+10
        val t=last+550
        p.observe(t,t,last,video(t,180,nack=3,pli=1),null) { error("native") }
        assertEquals(t+270,p.nextProbeMs(t,last))
    }

    @Test fun regularCountersDoNotCountNacksAsRecoveredPacketsAndSurvivePostGameExport() {
        val c = StreamStatsCollector()
        assertNull(c.collect(listOf(video(1,50,loss=12))).repair)
        val sample = c.collect(listOf(video(1001,150,loss=7,nack=5,pli=1,rtx=3)))
        val stats = sample.repair!!
        assertEquals(0L,sample.lostPackets)
        assertEquals(5L,stats.lossCorrections)
        assertEquals(4L,stats.nacks)
        assertEquals(3L,stats.retransmitted)
        assertEquals(1L,stats.pli)
        assertNull(stats.fir)
        val point = HealthPoint(4000,null,null,null,null,null,repair=stats)
        val report = SessionHealth(points=listOf(point))
        assertEquals(stats,SessionHealth.read(report.json()).points.single().repair)
        assertNull(c.collect(listOf(video(2001,350,ssrc=2))).repair)
        assertNull(c.collect(listOf(video(3001,390,ssrc=2,nack=0))).repair?.nacks)
    }

    @Test fun pressureAndLocalPresentationAreReportedSeparatelyFromPacketLoss() {
        val p = policy()
        val stats = VideoRepairStats(0,0,0,0,0,0)
        val spike = playing.copy(repair=stats,rttMs=95.0,receivedPackets=10,decodedFrames=58)
        p.observe(start+1000,start+1000,start+998,video(start+1000,140),spike) { error("active") }
        assertEquals(VideoRepairStats.State.PRESSURE,p.describe(spike)?.state)
        val meter = LocalVideoPerformanceMeter()
        meter.enrich(spike,1000,5,100,"DIRECT")
        assertEquals(VideoRepairStats.State.NO_SUBMISSION,
            meter.enrich(spike,2000,5,200,"DIRECT").repair?.state)
    }
}
