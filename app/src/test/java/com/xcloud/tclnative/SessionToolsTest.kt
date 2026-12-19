package com.xcloud.tclnative

import com.xcloud.tclnative.auth.CloudRegion
import com.xcloud.tclnative.diagnostics.HealthEventKind
import com.xcloud.tclnative.diagnostics.GenerationSample
import com.xcloud.tclnative.diagnostics.ImageFilterSample
import com.xcloud.tclnative.renderer.FrameGenerationPhase
import com.xcloud.tclnative.settings.FsrMode
import com.xcloud.tclnative.settings.ImageProfile
import com.xcloud.tclnative.diagnostics.SessionReport
import com.xcloud.tclnative.diagnostics.SessionEnd
import com.xcloud.tclnative.diagnostics.SessionReportStore
import com.xcloud.tclnative.diagnostics.SessionReportTracker
import com.xcloud.tclnative.net.NetworkAnalysis
import com.xcloud.tclnative.net.NetworkAnalysisStage
import com.xcloud.tclnative.net.RegionComparison
import com.xcloud.tclnative.net.RegionMeasurement
import com.xcloud.tclnative.net.summarizeLiveNetwork
import com.xcloud.tclnative.settings.TransmissionPreset
import com.xcloud.tclnative.webrtc.InputMetrics
import com.xcloud.tclnative.webrtc.StreamMetrics
import com.xcloud.tclnative.webrtc.VideoRecoveryAction
import kotlinx.coroutines.runBlocking
import java.util.concurrent.TimeUnit
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class SessionToolsTest {
    @Test fun longSessionSurvivesStorageWithItsEarlyAndSustainedPerformance() {
        val app = RuntimeEnvironment.getApplication()
        val prefs = app.getSharedPreferences("session_diagnostic", 0)
        val store = SessionReportStore(app)
        val tracker = SessionReportTracker("private", "private", "profile", 60)
        tracker.sessionVersion = "0.50.56-motion-load"
        tracker.begin(0, "private")
        val filter = ImageFilterSample(false, ImageProfile.FSR, 100, FsrMode.FSR1, 100, 1, 1920, 1080, false)
        for (s in 1..3600) {
            val thermal = if (s < 600) 0 else 2
            val m = StreamMetrics(1920, 1080, 60.0, 10.2, 12.0, 2.0, 4.0, 7.0, 0L, packetLossPercent = 0.0,
                receivedFrames = 60, decodedFrames = 60, intervalSeconds = 1.0,
                processCpuMsPerSecond = 100.0, rendererRoute = "EGL")
            val gen = GenerationSample(90.0, if (thermal == 0) 90 else 75, FrameGenerationPhase.ACTIVE,
                15L * (s + minOf(s, 599)), 0, 0, sourceFps = 60, thermalStatus = thermal,
                originals = s * 60L, duplicates = 0, idleSkips = 0, overloadSkips = 0,
                thermalSearch = thermal > 0, fastSearch = thermal > 0)
            tracker.add(s * 1000L, m, InputMetrics(maxSchedulerDelayMs = if (thermal == 0) 1.0 else 4.0,
                polls = 200L * s), s * 60L + gen.generated, gen, filter)
        }
        val report = tracker.finish(3_600_000, SessionEnd.USER)!!
        assertEquals(3600L, report.samples)
        assertTrue(report.health.json().toString().length > 100_000)
        store.save(report)
        assertTrue(prefs.getString("last", null)!!.length <= 100_000)
        val restored = SessionReportStore(app).read()!!
        assertEquals(report, restored)
        assertEquals(1_000L, restored.health.points.first().ms)
        assertEquals(3_599_000L, restored.health.points.last().ms)
        assertEquals(0, restored.health.points.first().thermalStatus)
        assertEquals(2, restored.health.points.last().thermalStatus)
        assertEquals(true, restored.health.points.last().generation!!.thermalSearch)
        assertEquals(4.0, restored.metrics.getValue(com.xcloud.tclnative.diagnostics.ReportMetric.INPUT_DELAY)
            .percentiles!!.p95, 0.0)
        val export = restored.shareableJson("newer")
        assertEquals("0.50.56-motion-load", export.getString("version"))
        assertFalse(export.toString().contains("healthGzip") || export.toString().contains("private"))

        // Recover a long uncompressed record written by the previous version, including in history.
        val legacy = org.json.JSONObject(prefs.getString("last", null)!!)
        legacy.remove("healthGzip")
        legacy.put("health", report.health.json())
        prefs.edit().putString("last", legacy.toString()).commit()
        assertEquals(report, store.read())
        repeat(10) { store.save(report.copy(endedAtMs = it.toLong())) }
        assertEquals(10, store.history().size)
        assertEquals(report.health, store.history().last().health)
        prefs.edit().putString("last", """{"schema":1,"end":"USER","healthGzip":"invalid"}""").commit()
        assertNull(store.read())
        assertEquals(9, store.history().size)
    }

    @Test fun anUnreadablePreferenceCannotBreakHistoryOrPreventSavingANewGame() {
        val app = RuntimeEnvironment.getApplication()
        val prefs = app.getSharedPreferences("session_diagnostic", 0)
        prefs.edit().putInt("last", 42).putBoolean("history", false).commit()
        val store = SessionReportStore(app)
        assertTrue(store.history().isEmpty())
        val tracker = SessionReportTracker("next", "device", "profile", 60)
        tracker.begin(0, "network")
        val report = tracker.finish(2_000, SessionEnd.USER)!!
        store.save(report)
        assertEquals(listOf(report), store.history())
    }

    @Test fun historyKeepsTenReportsAndExportContainsOnlyTheShareableFields() {
        val store = SessionReportStore(RuntimeEnvironment.getApplication())
        for (i in 1..12) {
            val tracker = SessionReportTracker("Game $i", "device identifier", "old profile", 60, { i.toLong() })
            tracker.begin(0, "Wi-Fi")
            tracker.add(1_000, StreamMetrics(rttMs = 38.0, fps = 30.0,
                transportReceivedBytes = 150_000, transportSentBytes = 10_000, transportId = "private-id"), InputMetrics(), 20)
            tracker.observe(1_000, 20, true, VideoRecoveryAction.NONE)
            tracker.add(3_000, StreamMetrics(rttMs = 138.0, packetLossPercent = 3.0, fps = 30.0,
                jitterMs = 4.0, jitterBufferMs = 20.0, decodeMs = 3.0, droppedFrames = 4, intervalSeconds = 2.0,
                transportReceivedBytes = 250_000, transportSentBytes = 30_000, transportId = "private-id"), InputMetrics(), 20)
            tracker.observe(3_000, 20, true, VideoRecoveryAction.NONE)
            tracker.noteHealth(3_500, HealthEventKind.RECONNECT)
            assertEquals(280_000L, tracker.transportBytes())
            store.save(tracker.finish(4_000, SessionEnd.USER)!!)
        }
        val history = store.history()
        assertEquals(10, history.size)
        assertEquals("Game 12", history.first().game)
        assertEquals("Game 3", history.last().game)
        val report = store.read()!!
        assertEquals(listOf(HealthEventKind.NETWORK, HealthEventKind.WITH_VIDEO, HealthEventKind.RECONNECT),
            report.health.events.map { it.kind })
        assertEquals(0.0, report.health.points.last().displayedFps!!, .001)
        assertNull(report.health.points.first().jitter)
        assertEquals(4.0, report.health.points.last().jitter!!, .001)
        assertEquals(20.0, report.health.points.last().buffer!!, .001)
        assertEquals(3.0, report.health.points.last().decode!!, .001)
        assertEquals(2.0, report.health.points.last().droppedPerSecond!!, .001)
        val exported = report.shareableJson("test-version").toString()
        assertTrue(exported.contains("WITH_VIDEO"))
        assertFalse(exported.contains("device identifier") || exported.contains("private-id") || exported.contains("Game 12"))
    }

    @Test fun downloadUsesTheMeasurementWindowAndLiveLossUsesPacketCounts() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody(Buffer().write(ByteArray(800_000))))
            server.start()
            var time = 0L
            val analysis = NetworkAnalysis(server.url("/reference"), downloadClockNanos = {
                time += 1_000_000_000L
                time
            })
            val stages = mutableListOf<NetworkAnalysisStage>()
            val measured = analysis.measure("http://example.invalid", stages::add)
            assertEquals(listOf(NetworkAnalysisStage.SERVER, NetworkAnalysisStage.DOWNLOAD), stages)
            assertNull(measured.latencyMs)
            assertTrue(measured.durationSeconds!! in 10.0..11.0)
            assertTrue(measured.downloadBytes!! in 32_768L..800_000L)
            assertTrue(measured.bitrateMbps!! > 0)
        }
        val live = summarizeLiveNetwork(listOf(
            StreamMetrics(bitrateMbps = 10.0, rttMs = 30.0, receivedPackets = 99, lostPackets = 1),
            StreamMetrics(bitrateMbps = 20.0, rttMs = 50.0, receivedPackets = 1, lostPackets = 9)
        ), 10.0)
        assertEquals(2, live.liveSamples)
        assertEquals(15.0, live.bitrateMbps!!, .001)
        assertEquals(40.0, live.latencyMs!!, .001)
        assertEquals(1000.0 / 110.0, live.lossPercent!!, .001)
    }

    @Test fun recentRankingsUseGameRttEvenWhenHttpsHasTheOppositeOrder() {
        val now = TimeUnit.DAYS.toMillis(10)
        val brazil = CloudRegion("BrazilSouth", "https://br.example.test")
        val us = CloudRegion("US", "https://us.example.test")
        val rows = listOf(RegionMeasurement(us, 163.0), RegionMeasurement(brazil, 186.0))
        fun session(region: String?, endedAt: Long, vararg rtts: Double): SessionReport {
            val tracker = SessionReportTracker("Game", "Device", "Profile", 60) { endedAt }
            tracker.begin(0, "Wi-Fi", region)
            for ((index, rtt) in rtts.withIndex()) {
                tracker.add((index + 1) * 1000L, StreamMetrics(rttMs = rtt), InputMetrics())
            }
            return tracker.finish(4_000, SessionEnd.USER)!!
        }
        val comparison = RegionComparison(rows, 30.0)
        val store = SessionReportStore(RuntimeEnvironment.getApplication())
        store.save(session("BrazilSouth", now - 2_000, 38.0, 40.0, 51.0))
        store.save(session("US", now - 1_000, 100.0, 144.0, 150.0))
        store.save(session("BrazilSouth", now - 500, 10.0))
        val played = comparison.playedRtt(store.history() + session(null, now, 5.0, 5.0, 5.0), now)
        assertEquals(40.0, played.getValue(brazil).milliseconds, .001)
        assertEquals(144.0, played.getValue(us).milliseconds, .001)
        assertEquals(brazil, played.minBy { it.value.milliseconds }.key)
        assertTrue(comparison.playedRtt(store.history(), now + TimeUnit.DAYS.toMillis(8)).isEmpty())
        assertEquals(TransmissionPreset.BALANCED, comparison.suggestedPreset(40.0))
        assertEquals(TransmissionPreset.LATENCY, comparison.suggestedPreset(144.0))
        assertEquals(TransmissionPreset.ECONOMY, RegionComparison(rows, 8.0).suggestedPreset(40.0))
        assertNull(RegionComparison(rows, null).suggestedPreset(40.0))
        assertFalse(store.read()!!.shareableJson("test").has("cloudRegion"))
    }
}
