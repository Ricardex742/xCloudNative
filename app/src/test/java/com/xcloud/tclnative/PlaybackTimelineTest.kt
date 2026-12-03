package com.xcloud.tclnative

import com.xcloud.tclnative.diagnostics.PlaybackOrigin
import com.xcloud.tclnative.diagnostics.PlaybackStage
import com.xcloud.tclnative.diagnostics.PlaybackTimeline
import com.xcloud.tclnative.diagnostics.FailureKind
import com.xcloud.tclnative.diagnostics.FailureStage
import com.xcloud.tclnative.diagnostics.ReportMetric
import com.xcloud.tclnative.diagnostics.SessionEnd
import com.xcloud.tclnative.diagnostics.SessionFailure
import com.xcloud.tclnative.diagnostics.SessionReportTracker
import com.xcloud.tclnative.settings.VideoCodecMode
import com.xcloud.tclnative.settings.VideoMode
import com.xcloud.tclnative.webrtc.InputMetrics
import com.xcloud.tclnative.webrtc.StreamMetrics
import com.xcloud.tclnative.webrtc.StreamResolution
import org.junit.Assert.*
import org.junit.Test

class PlaybackTimelineTest {
    @Test fun startupConfigurationSurvivesStorageAndSeparatesTheRequestFromObservedVideo() {
        val timeline = PlaybackTimeline(5, PlaybackOrigin.SHORTCUT) { 1_000L }
        val requested = PlaybackTimeline.StartupConfiguration(34, television = true, directTouch = false,
            fixedNetworkOnly = true, resolution = StreamResolution.QHD_1440, codec = VideoCodecMode.H265,
            videoMode = VideoMode.ADAPTIVE, presentationTargetFps = 60)
        timeline.configureStartup(requested)
        timeline.observe(0, "H264", 1920, 1080)
        val localFailure = SessionFailure(FailureStage.SESSION_STATE, FailureKind.HTTP, 503,
            "example-account-code", "RemoteExceptionName")
        timeline.recordIssue(0, PlaybackTimeline.IncidentKind.INTERRUPTION, localFailure)

        val snapshot = timeline.snapshot()
        assertEquals(snapshot, PlaybackTimeline.read(snapshot.json()))
        val shared = snapshot.shareableJson()
        val transport = shared.getJSONArray("transports").getJSONObject(0)
        assertEquals("H265", shared.getJSONObject("startupConfiguration").getString("requestedCodec"))
        assertEquals("H264", transport.getString("codec"))
        assertEquals(1920, transport.getInt("width"))
        val failure = transport.getJSONArray("incidents").getJSONObject(0).getJSONObject("failure")
        assertEquals(503, failure.getInt("status"))
        assertFalse(failure.has("serviceCode"))
        assertFalse(failure.has("type"))

        val legacy = snapshot.json().apply { remove("startupConfiguration") }
        assertEquals(snapshot.copy(startupConfiguration = null), PlaybackTimeline.read(legacy))
        val invalid = snapshot.json().apply { getJSONObject("startupConfiguration").put("requestedCodec", "arbitrary") }
        assertEquals(snapshot.copy(startupConfiguration = null), PlaybackTimeline.read(invalid))
    }

    @Test fun imageFilterTimingIsOptionalAndStopsAtTheFirstConfirmedSubmission() {
        val timeline = PlaybackTimeline(4, PlaybackOrigin.CATALOG) { 1_000L }
        timeline.enableFilterTiming()
        assertNull(timeline.snapshot().transports.single().filterPreparation)
        timeline.recordFilterCompile(900_000_000, 1_001_000_000, true)
        timeline.recordFilterCompile(1_015_000_000, 1_018_500_000, true)
        timeline.recordFilterCompile(1_019_000_000, 1_020_000_000, false)
        // Main may handle the submission callback after EGL has already drawn another frame.
        timeline.recordFilterCompile(1_030_200_000, 1_030_900_000, true)
        timeline.markFirstSubmission(0, 1_030_100_000)
        timeline.recordFilterCompile(1_040_000_000, 1_045_000_000, true)
        val snapshot = timeline.snapshot()
        assertEquals(30L, snapshot.transports.single().stages[PlaybackStage.FIRST_EGL_SUBMISSION])
        assertEquals(PlaybackTimeline.FilterPreparation(2, 1, 4_500), snapshot.transports.single().filterPreparation)
        assertEquals(snapshot, PlaybackTimeline.read(snapshot.json()))

        val noFilters = PlaybackTimeline(5, PlaybackOrigin.CATALOG) { 1_000L }
        noFilters.enableFilterTiming()
        noFilters.markFirstSubmission(0, 1_010_000_000)
        assertEquals(PlaybackTimeline.FilterPreparation(0, 0, 0), noFilters.snapshot().transports.single().filterPreparation)
    }

    @Test fun epochsKeepIndependentObservedCodecsAndRejectCallbacksFromObsoleteTransports() {
        var now = 10_000L
        val timeline = PlaybackTimeline(7, PlaybackOrigin.SHORTCUT) { now }
        timeline.mark(0, PlaybackStage.PLAY_REQUEST, 10_120)
        timeline.mark(0, PlaybackStage.OFFER_POSTED, 10_200)
        timeline.mark(0, PlaybackStage.FIRST_TRACK_FRAME, 10_500)
        timeline.mark(0, PlaybackStage.FIRST_EGL_SUBMISSION, 10_520)
        timeline.mark(0, PlaybackStage.FIRST_EGL_SUBMISSION, 10_910)
        timeline.observe(0, "H264 High (64001e)", 1920, 1080)
        now = 11_000
        timeline.beginReconnect(1)
        timeline.mark(0, PlaybackStage.TRANSPORT_READY)
        timeline.observe(0, "AV1", 3840, 2160)
        timeline.mark(1, PlaybackStage.RENDERER_READY, 9000)
        timeline.mark(1, PlaybackStage.TRANSPORT_READY, 11_150)
        timeline.observe(1, "H265/HEVC Main", 1280, 720)
        val saved = timeline.snapshot()

        assertEquals(PlaybackOrigin.SHORTCUT, saved.origin)
        assertEquals(520L, saved.transports[0].stages[PlaybackStage.FIRST_EGL_SUBMISSION])
        assertEquals(500L, saved.transports[0].stages[PlaybackStage.FIRST_TRACK_FRAME])
        assertNull(saved.transports[0].stages[PlaybackStage.TRANSPORT_READY])
        assertEquals(PlaybackTimeline.Codec.H264, saved.transports[0].codec)
        assertEquals(1_000L, saved.transports[1].startedAtMs)
        assertEquals(1_150L, saved.transports[1].stages[PlaybackStage.TRANSPORT_READY])
        assertNull(saved.transports[1].stages[PlaybackStage.RENDERER_READY])
        assertEquals(PlaybackTimeline.Codec.H265, saved.transports[1].codec)
        assertEquals(saved, PlaybackTimeline.read(saved.json()))
    }

    @Test fun repeatedRecoveriesAreBoundedAndOnlyExportEnumeratedMediaFields() {
        var now = 700L
        val timeline = PlaybackTimeline(3, PlaybackOrigin.CATALOG) { now }
        for (epoch in 1..20) {
            now += 1000
            timeline.beginReconnect(epoch)
            timeline.mark(epoch, PlaybackStage.RENDERER_READY)
            timeline.observe(epoch, "opaque:/token", -1, 99_999)
        }
        val snapshot = timeline.snapshot()
        assertEquals(listOf(0, 18, 19, 20), snapshot.transports.map { it.epoch })
        assertFalse(snapshot.json().toString().contains("opaque"))
        assertNull(snapshot.transports.last().width)
        assertNull(snapshot.transports.last().codec)
    }

    @Test fun reportsAttributeInjectedFailuresAndCleanupToTheirTransport() {
        var now = 1_000L
        val timeline = PlaybackTimeline(2, PlaybackOrigin.CATALOG) { now }
        val tracker = SessionReportTracker("game", "device", "720p", 60).also { it.timeline = timeline }
        tracker.begin(0, "network")
        timeline.mark(0, PlaybackStage.PLAY_REQUEST)
        timeline.mark(0, PlaybackStage.PROVISIONED, 1_100)
        timeline.mark(0, PlaybackStage.RENDERER_READY, 1_020)
        now = 1_150
        tracker.recordInterruption(java.io.IOException("ICE: FAILED"), epoch = 0)
        tracker.recordInterruption(java.io.IOException("private message"), epoch = 0)
        now = 1_200
        timeline.beginReconnect(1)
        tracker.recordFailure(java.io.IOException("protected stale input"), epoch = 0)
        val retired = PlaybackTimeline.Cleanup(PlaybackTimeline.CleanupStage.RTC, 17, true)
        timeline.recordCleanup(0, listOf(retired))
        timeline.mark(1, PlaybackStage.ANSWER_APPLIED)
        now = 1_300
        tracker.recordFailure(java.io.IOException("VIDEO_CODEC: private error"), epoch = 1)
        val frozen = checkNotNull(tracker.finish(300, SessionEnd.FAILURE))
        val final = PlaybackTimeline.Cleanup(PlaybackTimeline.CleanupStage.ALLOCATION, 4, false)
        timeline.recordCleanup(null, listOf(final))

        val report = checkNotNull(tracker.takeReport())
        assertEquals(frozen.metrics, report.metrics)
        assertEquals("VIDEO_CODEC/CODEC", report.failure?.code)
        val snapshot = checkNotNull(report.timeline)
        val failedIce = snapshot.transports[0].incidents.single()
        assertEquals(150L, failedIce.atMs)
        assertEquals(PlaybackStage.PROVISIONED, failedIce.lastStage)
        assertEquals("TRANSPORT/ICE_FAILED", failedIce.failure.code)
        assertEquals(listOf(retired), snapshot.transports[0].cleanup)
        assertEquals(PlaybackStage.ANSWER_APPLIED, snapshot.transports[1].incidents.single().lastStage)
        assertEquals(listOf(final), snapshot.cleanup)
        assertEquals(snapshot, PlaybackTimeline.read(snapshot.json()))
        assertTrue(snapshot.text().contains("RTC=17ms/FAILED"))
        val exported = report.shareableJson("test")
        assertEquals(4, exported.getJSONObject("timeline").getJSONArray("cleanup").getJSONObject(0).getInt("duration"))
        assertFalse(exported.toString().contains("private"))
        assertNull(tracker.takeReport())
    }

    @Test fun reportUsesOnlyValidRecentForegroundSamplesAndExportsNoFreeText() {
        val tracker = SessionReportTracker("personal title", "private device", "custom profile", 60)
        tracker.timeline = PlaybackTimeline(1, PlaybackOrigin.CATALOG) { 0 }
        tracker.inputDetails = { "unstructured secret" }
        tracker.begin(0, "private network")
        for (i in 1..125) tracker.add(i * 1000L, StreamMetrics(rttMs = i.toDouble()), InputMetrics())
        tracker.setVisible(false)
        tracker.add(126_000, StreamMetrics(rttMs = 700.0), InputMetrics())
        tracker.setVisible(true)
        tracker.add(127_000, StreamMetrics(rttMs = 700.0), InputMetrics())
        tracker.add(128_000, StreamMetrics(rttMs = Double.NaN), InputMetrics())
        val report = checkNotNull(tracker.finish(129_000, SessionEnd.USER))
        val samples = checkNotNull(report.metrics[ReportMetric.RTT]?.percentiles)
        assertEquals(120, samples.samples)
        assertEquals(65.0, samples.p50, 0.0)
        assertEquals(119.0, samples.p95, 0.0)
        assertEquals(124.0, samples.p99, 0.0)
        assertNull(report.metrics[ReportMetric.DECODE])
        val diagnostic = report.shareableJson("test")
        assertEquals("elapsedRealtime", diagnostic.getJSONObject("timeline").getString("clock"))
        assertEquals(120, diagnostic.getJSONObject("metrics").getJSONObject("RTT").getJSONObject("percentiles").getInt("samples"))
        listOf("personal", "private", "custom", "secret").forEach { assertFalse(diagnostic.toString().contains(it)) }
    }
}
