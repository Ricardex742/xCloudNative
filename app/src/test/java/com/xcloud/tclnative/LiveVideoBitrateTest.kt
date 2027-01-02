package com.xcloud.tclnative

import com.xcloud.tclnative.settings.StreamNetworkMode
import com.xcloud.tclnative.webrtc.LiveVideoBitrate
import com.xcloud.tclnative.webrtc.StreamMetrics
import com.xcloud.tclnative.webrtc.VideoBitrateStats
import com.xcloud.tclnative.webrtc.VideoBitrateStats.State
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LiveVideoBitrateTest {
    private val loss = StreamMetrics(bitrateMbps = 18.0, videoStreamId = "v", selectedPairId = "pair",
        packetLossPercent = 2.5, decodedFrames = 58)
    private val hot = VideoBitrateStats(5000, 20000, 24000, 10000, 12500, State.CONGESTED,
        VideoBitrateStats.Feedback.TRANSPORT_CC)
    private val good = hot.copy(state = State.RECOVERING, availableKbps = 30000)
    private val normal = loss.copy(packetLossPercent = 0.0)
    private val sent = mutableListOf<Int>()
    private fun accept(bytes: ByteArray): Boolean {
        val obj = JSONObject(String(bytes, Charsets.UTF_8))
        assertEquals(2, obj.length())
        assertEquals("rateControlBitrateUpdate", obj.getString("message"))
        sent.add(obj.getInt("bitratebps"))
        return true
    }

    @Test fun cutsRequireRepeatedPressureAndStableVideoRestoresTheNegotiatedCeiling() {
        val p = LiveVideoBitrate(StreamNetworkMode.DEFAULT)
        assertNull(p.observe(0, loss, null, ::accept))
        assertEquals(hot, p.observe(1000, loss, hot, ::accept))
        val first = p.observe(2000, loss, hot, ::accept)!!
        assertEquals(listOf(13_500_000), sent)
        assertEquals(13500, first.liveRequestedKbps)
        assertEquals(first, VideoBitrateStats.read(first.json()))
        for (i in 3..6) p.observe(i * 1000L, normal, good, ::accept)
        assertEquals(1, sent.size)
        for (i in 7..32) p.observe(i * 1000L, normal, good, ::accept)
        assertEquals(listOf(13_500_000, 16_875_000, 21_093_000, 24_000_000), sent)
    }

    @Test fun busyChannelAndUnchangedInboundDoNotCauseRepeatedCuts() {
        val p = LiveVideoBitrate(StreamNetworkMode.LATENCY)
        var attempts = 0
        for (i in 1..6) {
            val stats = p.observe(i * 1000L, loss, hot) { attempts++; false }
            assertEquals(hot, stats)
        }
        assertEquals(2, attempts)
        val overload = hot.copy(nextStartKbps = 5000)
        for (i in 7..29) p.observe(i * 1000L, loss, overload, ::accept)
        val result = p.observe(30000L, loss, overload, ::accept)!!
        assertEquals(4, result.aboveTargetSamples)
        assertEquals(1, result.liveUpdates)
        assertEquals(listOf(13_500_000), sent)
    }

    @Test fun routeOrDecodeGapsRestartTheEvidenceAndStaticScenesCannotForceACut() {
        for (mode in StreamNetworkMode.entries) {
            val p = LiveVideoBitrate(mode)
            p.observe(1000, loss, hot, ::accept)
            p.observe(2000, loss.copy(selectedPairId = "other"), hot, ::accept)
            p.observe(7000, loss, hot, ::accept)
            p.observe(8000, loss.copy(decodedFrames = 0), hot, ::accept)
            p.observe(9000, loss, hot, ::accept)
            repeat(12) { p.observe(10000L + it * 1000, loss.copy(bitrateMbps = 4.0), hot, ::accept) }
            if (mode == StreamNetworkMode.NONE || mode == StreamNetworkMode.QUALITY)
                repeat(12) { p.observe(22000L + it * 1000, loss, hot, ::accept) }
        }
        assertTrue(sent.isEmpty())
    }

    @Test fun noRiseOverTwoLowCapacitySamplesAndNoSuspendedSessionEvidence() {
        val p = LiveVideoBitrate(StreamNetworkMode.DEFAULT)
        p.observe(1000, loss, hot, ::accept)
        p.observe(2000, loss, hot, ::accept)
        val constrained = good.copy(availableKbps = 8500)
        for (i in 3..9) p.observe(i * 1000L, normal, constrained, ::accept)
        p.observe(10000, normal, good, ::accept)
        assertEquals(listOf(13_500_000), sent)
        p.observe(11000, normal, good, ::accept)
        assertEquals(2, sent.size)
    }

    @Test fun missingCapacityKeepsTheRecentLimitUntilTwoNewReadingsOrExpiry() {
        for (expires in listOf(false, true)) {
            val p = LiveVideoBitrate(StreamNetworkMode.DEFAULT)
            sent.clear()
            p.observe(1000, loss, hot, ::accept)
            p.observe(2000, loss, hot, ::accept)
            val steady = normal.copy(bitrateMbps = 13.5)
            val low = good.copy(availableKbps = 10000)
            val absent = good.copy(availableKbps = null)
            for (i in 3..8) p.observe(i * 1000L, steady, if (i % 2 == 0) absent else low, ::accept)
            p.observe(9000, steady, if (expires) absent else good, ::accept)
            assertEquals(listOf(13_500_000), sent)
            if (expires) {
                p.observe(10000, steady, absent, ::accept)
                assertEquals(1, sent.size)
                p.observe(11000, steady, absent, ::accept)
            } else p.observe(10000, steady, good, ::accept)
            assertEquals(listOf(13_500_000, 16_875_000), sent)
        }
    }

    @Test fun corroboratedTrafficCanRecoverFasterButOnlyOnHealthyReports() {
        val p = LiveVideoBitrate(StreamNetworkMode.DEFAULT)
        p.observe(1000, loss, hot, ::accept)
        p.observe(2000, loss, hot, ::accept)
        val steady = normal.copy(bitrateMbps = 13.5)
        val room = good.copy(state = State.STABLE, nextStartKbps = good.startKbps)
        for (i in 3..6) p.observe(i * 1000L, steady, room, ::accept)
        p.observe(7000, steady.copy(packetLossPercent = .4), room.copy(state = State.WATCH), ::accept)
        assertEquals(listOf(13_500_000), sent)
        p.observe(8000, steady, room, ::accept)
        assertEquals(listOf(13_500_000, 20_250_000), sent)
    }

    @Test fun twoSecondSamplesCannotRepeatACutIgnoredByTheSender() {
        val p = LiveVideoBitrate(StreamNetworkMode.DEFAULT)
        for (i in 1..12) p.observe(i * 2000L, loss, hot.copy(nextStartKbps = 5000), ::accept)
        assertEquals(listOf(13_500_000), sent)
    }
}
