package com.xcloud.tclnative

import com.xcloud.tclnative.diagnostics.*
import com.xcloud.tclnative.settings.*
import org.webrtc.FsrUpscaler
import com.xcloud.tclnative.webrtc.*
import org.junit.Assert.*
import org.junit.Test

class SessionReportTest {
    @Test fun rapidImageChangesSurviveSamplingAndKeepTheActualFilterSeparate() {
        val tracker = tracker()
        val fsr = ImageRequest.from(ImageProfiles.apply(PlaybackSettings(),ImageProfile.FSR))
        val hdr = ImageRequest.from(ImageProfiles.apply(PlaybackSettings(),ImageProfile.HDR))
        val observed = ImageFilterSample(false, ImageProfile.ORIGINAL, 0, FsrMode.OFF, 0, 0,
            1920,886,false,requested=fsr,fsrStage=FsrUpscaler.Stage.BYPASSED,sourceWidth=2112,sourceHeight=976)
        tracker.begin(100,"Ethernet")
        tracker.noteImageRequest(100,fsr)
        tracker.noteImageRequest(110,fsr)
        tracker.noteImageRequest(120,hdr)
        tracker.confirmImage(observed)
        tracker.noteImageRequest(140,fsr)
        tracker.confirmImage(observed)
        repeat(900) { tracker.add(1000+it*2000L,sample(),InputMetrics(),it*120L,imageFilter=observed) }
        val health = finish(tracker,1_800_000).shareableJson("test").getJSONObject("health")
        val saved = SessionHealth.read(health)
        assertTrue(saved.sampleStride > 1)
        assertEquals(listOf(ImageProfileChange(0,fsr),ImageProfileChange(20,hdr),
            ImageProfileChange(40,fsr,observed)),saved.profileChanges)
        assertEquals(observed,saved.points.last().imageFilter)
        health.remove("profileChanges")
        assertTrue(SessionHealth.read(health).profileChanges.isEmpty())
    }

    @Test fun boundedImageHistoryRetainsTheLatestAndIgnoresInvalidEntries() {
        val recorder = SessionHealthRecorder()
        val request = ImageRequest.from(ImageProfiles.apply(PlaybackSettings(),ImageProfile.FSR))
        repeat(SessionHealth.MAX_PROFILE_CHANGES+10) { recorder.requestImage(it.toLong(), request.copy(intensity=it%101)) }
        val history = recorder.snapshot()
        assertEquals(10L,history.profileChanges.first().ms)
        val data = history.json()
        data.getJSONArray("profileChanges").getJSONObject(0).getJSONObject("requested").put("profile","unknown")
        assertEquals(history.profileChanges.drop(1),SessionHealth.read(data).profileChanges)
    }

    @Test fun intermediateLabTextureIsOptionalAndNeverReplacesTheObservedSurface() {
        val sample = ImageFilterSample(true, com.xcloud.tclnative.settings.ImageProfile.FSR, 50,
            com.xcloud.tclnative.settings.FsrMode.FSR1, 0, 3, 1920, 1080, false,
            labStage = LabStageSample(2400, 1350, 1.25f, 35, false))
        assertEquals(sample, ImageFilterSample.read(sample.json()))
        val legacy = sample.copy(labStage = null)
        assertEquals(legacy, ImageFilterSample.read(legacy.json()))
        for ((key, invalid) in mapOf("width" to 0, "height" to 16385, "scale" to 4,
                "restoration" to -1, "neural" to "unknown")) {
            val data = sample.json()
            data.getJSONObject("labStage").put(key, invalid)
            assertEquals(legacy, ImageFilterSample.read(data))
        }
    }

    @Test fun directSubmissionsAndPlaybackVersionAreNotReattributedOnExport() {
        val t = tracker()
        t.directOutput = true
        t.sessionVersion = "0.50.56"
        t.submittedFrames = { 125 }
        t.begin(0, "private")
        t.add(1000, sample().copy(rendererRoute = "DIRECT_SYNC_FALLBACK", processCpuMsPerSecond = 1500.0,
            h264Qp = 24.75), InputMetrics(maxSchedulerDelayMs = 2.5, polls = 243), 5, thermalStatus = 2)
        t.beginTransport()
        t.add(3000, sample().copy(rendererRoute = "DIRECT/private", processCpuMsPerSecond = Double.NaN,
            h264Qp = 60.0), InputMetrics(), 125, thermalStatus = 9)
        val report = finish(t, 3000)
        val json = report.shareableJson("0.51.0")
        assertEquals("0.50.56", json.getString("sessionVersion"))
        assertEquals("0.51.0", json.getString("exporterVersion"))
        assertFalse(json.toString().contains("private"))
        val counts = json.getJSONObject("videoFrames")
        assertFalse(counts.has("eglSubmissionsTotal"))
        assertEquals(125L, counts.getLong("directSubmissionsTotal"))
        assertEquals(report.videoDelivery, VideoDelivery.read(counts))
        val points = SessionHealth.read(json.getJSONObject("health")).points
        assertEquals(PresentationRoute.DIRECT_SYNC_FALLBACK, points.first().renderer)
        assertEquals(1500.0, points.first().cpuMsPerSecond!!, 0.0)
        assertEquals(24.75, points.first().h264Qp!!, 0.0)
        assertEquals(2, points.first().thermalStatus)
        assertEquals(2.5, points.first().inputSchedulerMaxMs!!, 0.0)
        assertEquals(1L, report.metrics.getValue(ReportMetric.INPUT_DELAY).samples)
        assertNotEquals(points.first().segment, points.last().segment)
        assertNull(points.last().displayedFps)
        assertNull(points.last().renderer)
        assertNull(points.last().cpuMsPerSecond)
        assertNull(points.last().thermalStatus)
        assertNull(points.last().h264Qp)
        assertNull(points.last().inputSchedulerMaxMs)
    }

    @Test fun thinningKeepsBothEndsAndDoesNotHideAnEventBetweenRetainedPoints() {
        for (n in listOf(239, 240, 241, 479, 480, 481, 900, 1800, 7200)) {
            val recorder = SessionHealthRecorder()
            repeat(n) { i -> recorder.sample(i * 2000L, sample(rtt = if (i == 17) 120.0 else 7.0), i * 120L) }
            val health = recorder.snapshot()
            assertTrue(health.points.size <= SessionHealth.MAX_POINTS)
            assertEquals(0L, health.points.first().ms)
            assertEquals((n-1)*2000L, health.points.last().ms)
            assertTrue(health.points.zipWithNext().all { (a,b) -> b.ms > a.ms && b.ms - a.ms < 4000L * health.sampleStride })
            assertEquals(HealthEvent(34_000L, HealthEventKind.NETWORK), health.events.single())
            assertEquals(health, SessionHealth.read(health.json()))
        }
    }

    @Test fun firstTransportInputSnapshotSurvivesReplacementAndChannelNamesAreRestricted() {
        val t=tracker();t.begin(0,"Wi-Fi")
        val error=java.io.IOException("CHANNELS: input fechado")
        t.recordInterruption(error,"Toque: 1920x1080; enviados 185")
        t.recordInterruption(java.io.IOException("SDP: replacement failed"),"Toque: aguardando metadata; enviados 0")
        val r=finish(t,11000)
        assertEquals("input",r.interruption!!.channel)
        assertEquals("Toque: 1920x1080; enviados 185",r.interruptionDetails)
        assertTrue(r.text().contains("Estado anterior da transmissão:"));assertFalse(r.text().contains("replacement failed"))
        val forged=SessionFailure(FailureStage.CHANNELS,FailureKind.CHANNEL_CLOSED,channel="private-url")
        assertFalse(forged.json().toString().contains("private-url"));assertFalse(forged.description.contains("private-url"))
    }
    @Test fun endingAfterAnInterruptionPreservesItsOriginWithoutMislabelingTheUserAction() {
        val t=tracker();t.begin(0,"Ethernet")
        t.recordInterruption(java.io.IOException("ICE: FAILED"))
        t.recordInterruption(java.io.IOException("private text must not be copied"))
        val r=finish(t,5000)
        assertEquals(SessionEnd.USER,r.end);assertNull(r.failure)
        assertEquals(FailureKind.ICE_FAILED,r.interruption!!.kind)
        assertTrue(r.text().contains("Primeira interrupção observada"))
        assertFalse(r.text().contains("private text"))
        assertEquals(FailureStage.KEEPALIVE,SessionFailure.from(com.xcloud.tclnative.net.CloudHttpException("RECONNECT_KEEPALIVE",410,"SessionNotActive",null)).stage)
        assertEquals(FailureKind.NO_VIDEO,SessionFailure.from(java.io.IOException("RECONNECT_FRAME_TIMEOUT: private")).kind)
        assertEquals(FailureKind.TIMEOUT,SessionFailure.from(java.io.IOException("RECONNECT_TIMEOUT: private")).kind)
    }
    @Test fun lowRttAndFastDecodeDoNotHideADeepVideoBufferOrMislabelSchedulerTiming() {
        val t=tracker();t.begin(0,"Ethernet")
        t.add(1000,sample(rtt=12.0).copy(decodeMs=3.0,jitterBufferMs=60.0,jitterBufferTargetMs=40.0),InputMetrics())
        val report=finish(t,1000)
        assertTrue(report.findings().any { it.contains("mesmo com RTT e decode baixos") })
        assertTrue(report.text().contains("Agendador de input"))
        assertTrue(report.text().contains("não inclui todo o trajeto Bluetooth/USB"))
        assertFalse(report.findings().any { it.contains("RTT elevado") || it.contains("Tempo de decodificação acima") })
    }
    @Test fun reportCapturesFinalTouchFallbackAndInputDimensionsAndFreezesThem() {
        val t=tracker(); t.begin(0,"Wi-Fi")
        var details="xCLOUD 0.24 • Toque nativo: ativo; espaço de input: 1280×720"
        t.inputDetails={ details }
        t.add(1000,sample(),InputMetrics(pointerEventsSent=27))
        details="xCLOUD 0.24 • Toque nativo: desativado para HUD; espaço de input: 1280×720"
        val r=finish(t,2000)
        assertEquals(details,r.inputDetails); assertTrue(r.text().contains("desativado para HUD"))
        details="outro modo"
        assertSame(r,t.finish(3000,SessionEnd.USER)); assertTrue(r.inputDetails!!.contains("1280×720"))
    }
    @Test fun filterSampleRoundTripsWithMeasuredSurfaceAndIgnoresUnknownProfiles() {
        val tracker = tracker()
        tracker.begin(0, "Ethernet")
        val live = ImageFilterSample(true, com.xcloud.tclnative.settings.ImageProfile.CINEMA_DARK, 100,
            com.xcloud.tclnative.settings.FsrMode.OFF, 75, 0, 1920, 1080, false, true, true, 0, 24)
        assertEquals(live, ImageFilterSample.read(live.json()))
        assertNull(ImageFilterSample.read(live.json().put("autoStrength", 101))?.autoStrength)
        val sample = ImageFilterSample(true, com.xcloud.tclnative.settings.ImageProfile.FSR, 50,
            com.xcloud.tclnative.settings.FsrMode.FSR1, 20, 0, 1600, 900, true)
        tracker.add(1000, sample(), InputMetrics(), 60)
        tracker.add(3000, sample(), InputMetrics(), 177, imageFilter = sample)
        val health = finish(tracker, 3000).shareableJson("test").getJSONObject("health")
        val points = SessionHealth.read(health).points
        assertNull(points.first().imageFilter)
        assertEquals(sample, points.last().imageFilter)
        assertEquals(58.5, points.last().displayedFps!!, 0.01)
        val saved = health.getJSONArray("samples").getJSONObject(1).getJSONObject("imageFilter")
        saved.remove("fixed1080p")
        assertEquals(sample,SessionHealth.read(health).points.last().imageFilter)
        val native = sample.copy(width=1920,height=1080,reduced=false,fixed1080p=true)
        assertEquals(native,ImageFilterSample.read(native.json()))
        saved.put("profile","unknown")
        assertNull(SessionHealth.read(health).points.last().imageFilter)
    }

    @Test fun generationCountersSurviveHealthExportSeparatelyFromDecodedAndSubmittedFrames() {
        val tracker = tracker()
        val generation = GenerationSample(89.96, 90, com.xcloud.tclnative.renderer.FrameGenerationPhase.ACTIVE, 50, 2, 1, 4, 3, 1, 8.25)
        tracker.begin(0, "Ethernet")
        tracker.add(1000, sample(), InputMetrics(), 60)
        tracker.add(3000, sample(), InputMetrics(), 240, generation)
        val health = finish(tracker, 3000).shareableJson("test").getJSONObject("health")
        val points = SessionHealth.read(health).points
        assertNull(points.first().generation)
        assertEquals(generation, points.last().generation)
        assertNull(points.last().generation?.late)
        val detailed = generation.copy(missed = 6, late = 4, unavailable = 2, lateDuringPrepare = 3,
            gpuQueued = 9, gpuDrawn = 8, gpuDiscarded = 1, syncFailures = 0,
            originalSubmitP95Ms = 10.1, workloadRecoveries = 1, inputFrames = 144,
            queueP95Ms = 1.25, backlogSkips = 3, backlogDiscards = 1)
        assertEquals(detailed, GenerationSample.read(detailed.json()))
        assertNull(GenerationSample.read(detailed.json().put("queueP95Ms", -1))?.queueP95Ms)
        assertNull(GenerationSample.read(detailed.json().put("backlogSkips", -1))?.backlogSkips)
        assertNull(GenerationSample.read(detailed.json().put("late", -1))?.late)
        assertNull(GenerationSample.read(detailed.json().put("workloadRecoveries", -1))?.workloadRecoveries)
        assertNull(GenerationSample.read(detailed.json().put("originalSubmitP95Ms", -1))?.originalSubmitP95Ms)
        val paused = generation.copy(phase = com.xcloud.tclnative.renderer.FrameGenerationPhase.THERMAL,
            sourceFps = 30, targetFps = 30, thermalStatus = 2)
        assertEquals(paused, GenerationSample.read(paused.json()))
        val fractional = generation.copy(sourceFps=30,targetFps=45)
        assertEquals(fractional, GenerationSample.read(fractional.json()))
        assertNull(GenerationSample.read(fractional.json().put("sourceFps",60)))
        assertNull(GenerationSample.read(paused.json().put("thermalStatus",99))?.thermalStatus)
        assertEquals(90.0, points.last().displayedFps!!, 0.01)
    }

    @Test fun videoFlowUsesObservedRtcDeltasAndReportsEglSubmissionsSeparately() {
        val tracker = tracker()
        tracker.timeline = PlaybackTimeline(1, PlaybackOrigin.CATALOG) { 0 }
        tracker.submittedFrames = { 150 }
        tracker.begin(0, "Ethernet")
        tracker.add(1000, sample().copy(receivedFrames = 62, decodedFrames = 59, droppedFrames = 3), InputMetrics())
        tracker.setVisible(false)
        tracker.add(2000, sample().copy(receivedFrames = 62, decodedFrames = 60, droppedFrames = 2), InputMetrics())
        tracker.setVisible(true)
        tracker.add(3000, sample().copy(receivedFrames = 62, decodedFrames = 60, droppedFrames = 2), InputMetrics())
        tracker.add(4000, sample().copy(receivedFrames = 56, decodedFrames = 54, droppedFrames = 2), InputMetrics())
        val report = finish(tracker, 4000)

        assertEquals(VideoDelivery(118, 113, 150), report.videoDelivery)
        assertEquals(5L, report.droppedFrames)
        val json = report.shareableJson("test").getJSONObject("videoFrames")
        assertEquals(118L, json.getLong("rtpReceivedObserved"))
        assertEquals(113L, json.getLong("decodedObserved"))
        assertEquals(150L, json.getLong("eglSubmissionsTotal"))
        assertEquals(5L, json.getLong("droppedObserved"))
        assertTrue(report.text().contains("EGL_SUBMISSIONS_TOTAL=150"))
    }

    @Test fun longInputAndRendererDetailsKeepTheAudioLineAndBoundTheReport() {
        val tracker = tracker()
        val audio = "Audio RTP: Opus | buffer 100 ms | target 90 ms"
        tracker.inputDetails = { "input data ".repeat(1000) }
        tracker.mediaDetails = { audio + "\n" + "renderer diagnostic line\n".repeat(1000) }
        tracker.begin(0, "Ethernet")
        val report = finish(tracker, 1000)

        assertEquals(SessionReport.MAX_INPUT_DETAILS, report.inputDetails?.length)
        val media = checkNotNull(report.mediaDetails)
        assertTrue(media.length <= SessionReport.MAX_MEDIA_DETAILS)
        assertTrue(media.endsWith("renderer diagnostic line\n…"))
        assertTrue(report.text().contains(audio))
        val export = report.shareableJson("test")
        assertFalse(export.has("timeline"))
        assertFalse(export.toString().contains(audio))
    }

    private fun tracker()=SessionReportTracker("Jogo","Dispositivo","720p",60) { 123456L }
    private fun sample(rtt: Double=30.0,seconds: Double=1.0)=StreamMetrics(
        rttMs=rtt,jitterMs=2.0,packetLossPercent=0.0,fps=60.0,bitrateMbps=8.0,decodeMs=4.0,
        intervalSeconds=seconds,decodedFrames=60,width=1280,height=720,codec="H264")
    private fun finish(t: SessionReportTracker,now: Long)=t.finish(now,SessionEnd.USER)!!

    @Test fun reportCoversTheEntireSessionBeyondTheLiveHistoryWindow() {
        val t=tracker(); t.begin(0,"Ethernet")
        repeat(10_000) { i -> t.add((i+1)*1000L,sample(if(i<5000) 10.0 else 100.0),InputMetrics()) }
        val r=finish(t,10_000_000)
        assertEquals(55.0,r.metrics.getValue(ReportMetric.RTT).average,0.0001)
        assertEquals(10.0,r.metrics.getValue(ReportMetric.RTT).minimum,0.0)
        assertEquals(100.0,r.metrics.getValue(ReportMetric.RTT).peak,0.0)
        assertEquals(10000L,r.samples); assertEquals(10_000_000L,r.observedMs)
    }
    @Test fun averagesUseElapsedTimeFramesAndPacketCountsForTheirRespectiveMetrics() {
        val t=tracker(); t.begin(0,"Wi-Fi")
        t.add(1000,sample(10.0).copy(decodeMs=2.0,decodedFrames=10,receivedPackets=90,lostPackets=10,packetLossPercent=10.0),InputMetrics())
        t.add(4000,sample(30.0,3.0).copy(decodeMs=6.0,decodedFrames=30,receivedPackets=900,lostPackets=0),InputMetrics())
        val r=finish(t,4000)
        assertEquals(25.0,r.metrics.getValue(ReportMetric.RTT).average,0.0001)
        assertEquals(5.0,r.metrics.getValue(ReportMetric.DECODE).average,0.0001)
        assertEquals(1.0,r.metrics.getValue(ReportMetric.LOSS).average,0.0001)
        assertEquals(4000L,r.observedMs)
    }
    @Test fun firstFrameStartsDurationAndClampsAnIntervalThatStraddlesStartup() {
        val t=tracker()
        t.add(1000,sample(),InputMetrics())
        t.begin(5000,"Ethernet")
        t.add(5200,sample(seconds=1.0),InputMetrics())
        val r=finish(t,6000)
        assertEquals(1000L,r.durationMs); assertEquals(200L,r.observedMs); assertEquals(1L,r.samples)
        assertNull(r.score)
    }
    @Test fun cumulativeTrafficHandlesResetAndSourceChangeWithoutCountingTheSameBytesTwice() {
        val t=tracker(); t.begin(0,"Ethernet")
        fun add(now: Long,v: Long,transport: Long,source: String="one")=t.add(now,sample().copy(
            totalReceivedVideoBytes=v,videoStreamId=source,transportId="dtls",transportReceivedBytes=transport,transportSentBytes=transport/10),InputMetrics(sentBytes=38))
        add(1000,100,200); add(2000,150,300); add(3000,10,20); add(4000,20,40,"two")
        val r=finish(t,4000)
        assertEquals(180L,r.videoBytes); assertEquals(340L,r.receivedBytes); assertEquals(34L,r.uploadedBytes)
        assertEquals(38L,r.inputBytes)
    }
    @Test fun absentOrInvalidDataCannotProduceHealthyZerosOrACompleteScore() {
        val t=tracker(); t.begin(0,"Rede não informada")
        repeat(8) { t.add((it+1)*1000L,StreamMetrics(rttMs=Double.NaN,jitterMs=-2.0,fps=Double.POSITIVE_INFINITY),InputMetrics()) }
        val r=finish(t,8000)
        assertNull(r.score); assertNull(r.videoBytes); assertNull(r.uploadedBytes); assertNull(r.droppedFrames)
        assertFalse(r.metrics.containsKey(ReportMetric.RTT)); assertFalse(r.metrics.containsKey(ReportMetric.FPS))
        assertTrue(r.text().contains("Enviado WebRTC: n/d")); assertTrue(r.text().contains("média n/d"))
    }

    @Test fun revisitingAVideoStreamCountsOnlyNewBytesUntilThePeerIsReplaced() {
        val t = tracker()
        t.begin(0,"Ethernet")
        fun add(time: Long, id: String, bytes: Long) =
            t.add(time, sample().copy(videoStreamId = id, totalReceivedVideoBytes = bytes), InputMetrics())
        add(1000,"one",100)
        add(2000,"one",150)
        add(3000,"two",40)
        add(4000,"one",180)
        t.beginTransport()
        add(5000,"one",200)
        assertEquals(420L,finish(t,5000).videoBytes)
    }
    @Test fun queueCancellationAndRepeatedFinalizationDoNotCreateOrOverwriteAReport() {
        assertNull(tracker().finish(20000,SessionEnd.USER))
        val t=tracker(); assertNull(t.takeReport()); t.begin(1000,"Ethernet")
        t.add(2000,sample(),InputMetrics(sentBytes=76,pointerEventsSent=2))
        val original=t.finish(5000,SessionEnd.FAILURE)!!
        t.add(6000,sample(1000.0),InputMetrics())
        assertSame(original,t.finish(10000,SessionEnd.USER,InputMetrics()))
        assertSame(original,t.takeReport()); assertNull(t.takeReport())
        assertEquals(4000L,original.durationMs); assertEquals(SessionEnd.FAILURE,original.end)
        assertEquals(2L,original.pointerEvents); assertEquals(123456L,original.endedAtMs)
    }
    @Test fun backgroundAndResumeDeltasDoNotPolluteQualityOrStallMeasurements() {
        val t=tracker(); t.begin(0,"Ethernet")
        t.add(1000,sample(10.0).copy(totalReceivedVideoBytes=100),InputMetrics())
        t.observe(1000,1,true,VideoRecoveryAction.NONE)
        t.setVisible(false)
        t.add(2000,sample(999.0).copy(totalReceivedVideoBytes=200),InputMetrics())
        t.observe(2000,1,false,VideoRecoveryAction.RESET_DECODER)
        t.setVisible(true)
        t.add(3000,sample(999.0).copy(totalReceivedVideoBytes=300),InputMetrics())
        t.add(4000,sample(20.0).copy(totalReceivedVideoBytes=400),InputMetrics())
        t.observe(4000,1,true,VideoRecoveryAction.NONE)
        val r=finish(t,4000)
        assertEquals(15.0,r.metrics.getValue(ReportMetric.RTT).average,0.0)
        assertEquals(2000L,r.observedMs); assertEquals(400L,r.videoBytes)
        assertEquals(0L,r.stalledMs); assertTrue(r.recovery.isEmpty())
    }
    @Test fun watchdogSeparatesPausesWithVideoDataWithoutDataAndUnknownAndCountsEpisodes() {
        val t=tracker(); t.begin(0,"Ethernet")
        t.observe(1000,1,true,VideoRecoveryAction.NONE)
        t.observe(2000,1,true,VideoRecoveryAction.REQUEST_KEYFRAME)
        t.observe(3000,1,false,VideoRecoveryAction.NONE)
        t.observe(4000,1,null,VideoRecoveryAction.RESET_DECODER)
        t.observe(5000,2,true,VideoRecoveryAction.NONE)
        t.observe(6000,2,false,VideoRecoveryAction.NONE)
        val r=finish(t,6000)
        assertEquals(4000L,r.stalledMs); assertEquals(2L,r.stalledEvents)
        assertEquals(1000L,r.stalledWithDataMs); assertEquals(2000L,r.stalledWithoutDataMs)
        assertEquals(1,r.recovery[VideoRecoveryAction.REQUEST_KEYFRAME]); assertEquals(1,r.recovery[VideoRecoveryAction.RESET_DECODER])
        assertTrue(r.findings().any { it.contains("sem progresso") })
    }
    @Test fun sufficientRealSamplesEnableTheEstimateAndMissingDecodeKeepsItPartial() {
        val healthy=tracker(); val partial=tracker(); healthy.begin(0,"Ethernet"); partial.begin(0,"Ethernet")
        repeat(6) { i -> healthy.add((i+1)*1000L,sample(),InputMetrics()); partial.add((i+1)*1000L,sample().copy(decodeMs=null),InputMetrics()) }
        assertEquals(100,finish(healthy,6000).score); assertNull(finish(partial,6000).score)
    }
    @Test fun presentationPausesReduceTheEstimateEvenWhenTheDecoderKeepsReportingHealthyFps() {
        val t=tracker(); t.begin(0,"Ethernet")
        repeat(10) { i ->
            val now=(i+1)*1000L
            t.add(now,sample(),InputMetrics())
            t.observe(now,1,true,VideoRecoveryAction.NONE)
        }
        val r=finish(t,10000)
        assertEquals(9000L,r.stalledMs); assertEquals(60,r.score)
        assertTrue(r.findings().any { it.contains("sem progresso da imagem") })
    }
    @Test fun bufferAveragesAreWeightedByEmittedFramesInsteadOfElapsedTime() {
        val t = tracker(); t.begin(0, "Wi-Fi")
        t.add(1000, sample().copy(jitterBufferMs = 80.0, jitterBufferTargetMs = 60.0,
            jitterBufferMinimumMs = 20.0, jitterBufferEmittedFrames = 10), InputMetrics())
        t.add(2000, sample().copy(jitterBufferMs = 40.0, jitterBufferTargetMs = 30.0,
            jitterBufferMinimumMs = 10.0, jitterBufferEmittedFrames = 90), InputMetrics())
        val r = finish(t, 2000)
        assertEquals(44.0, r.metrics.getValue(ReportMetric.BUFFER).average, 0.001)
        assertEquals(33.0, r.metrics.getValue(ReportMetric.BUFFER_TARGET).average, 0.001)
        assertEquals(11.0, r.metrics.getValue(ReportMetric.BUFFER_MINIMUM).average, 0.001)
        assertTrue(r.text().contains("Alvo do buffer WebRTC: média 33.00"))
        assertTrue(r.text().contains("Mínimo de rede do buffer WebRTC: média 11.00"))
    }
    @Test fun decodeFindingsFollowThePresentationTargetAndExplainPipelineOverlap() {
        fun report(fps: Int) = SessionReportTracker("Jogo", "Aparelho", "720p", fps).let { t ->
            t.begin(0, "Wi-Fi"); t.add(1000, sample().copy(decodeMs = 20.0), InputMetrics()); finish(t, 1000)
        }
        assertTrue(report(60).findings().any { it.contains("sozinho não prova sobrecarga") })
        assertFalse(report(30).findings().any { it.contains("Tempo de decodificação acima") })
        assertTrue(report(60).text().contains("Não some essas medidas para estimar input-to-photon"))
        assertTrue(report(60).text().contains("Alvo do buffer WebRTC: média n/d"))
    }

    @Test fun unavailableDiagnosticsCannotAbortShutdownOrRetainTheReleasedSession() {
        val t = tracker()
        t.begin(0, "network")
        t.submittedFrames = { throw IllegalStateException("retired surface") }
        t.inputDetails = { "still available" }
        t.mediaDetails = { throw SecurityException("permission revoked") }
        t.add(1_000, sample().copy(receivedFrames = 60), InputMetrics())
        val report = finish(t, 1_000)
        assertNull(report.videoDelivery?.eglSubmissions)
        assertEquals("still available", report.inputDetails)
        assertNull(report.mediaDetails)
        assertNull(t.inputDetails)
        assertNull(t.mediaDetails)
        assertNull(t.submittedFrames)
        assertSame(report, t.finish(2_000, SessionEnd.REPLACED))
    }
}
