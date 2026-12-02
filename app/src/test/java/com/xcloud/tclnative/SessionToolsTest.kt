package com.xcloud.tclnative

import com.xcloud.tclnative.auth.CloudRegion
import com.xcloud.tclnative.diagnostics.HealthEventKind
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
