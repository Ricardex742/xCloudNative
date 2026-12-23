package com.xcloud.tclnative

import com.xcloud.tclnative.diagnostics.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DirectPerformanceTest {
    @Test fun batchesUseCodecTimeAndStaySeparateFromSubmissionsAndNativeRendering() {
        val tracker = SessionReportTracker("Game", "TV", "1080p", 60)
        tracker.directOutput = true
        val p = tracker.directPerformance
        p.started("DIRECT_ASYNC")
        tracker.begin(0, "LAN")
        p.input(59_880_000_000)
        p.input(59_885_000_000)
        p.input(59_935_000_000)
        p.output(59_910_000_000, 17_000_000, 4_000, false)
        p.output(59_970_000_000, 66_000_000, 2_000, true)
        p.output(59_980_000_000, 50_000_000, 7_000, false)
        p.output(60_008_000_000, 19_000_000, 1_000, false)
        p.rendered(59_916_000_000)
        p.rendered(59_999_000_000)
        p.rendered(60_017_000_000)
        p.rendered(60_017_000_000)
        p.rendered(59_997_000_000)
        p.inputTimeout(60_020_000_000)
        DirectMenuEvent.entries.forEach { p.menu(60_023, it) }
        val report = tracker.finish(61_000, SessionEnd.USER)!!
        p.output(62_000_000_000, 0, 0, false)
        val json = report.shareableJson("test").getJSONObject("health")
        assertFalse(json.has("imageMinutes"))
        assertEquals("UNAVAILABLE", json.getString("physicalPresentation"))
        val rows = SessionHealth.read(JSONObject(json.toString())).directMinutes
        assertEquals(report.health.directMinutes, rows)
        assertEquals(listOf(0L, 60_000L), rows.map { it.ms })
        assertEquals(PresentationRoute.DIRECT_ASYNC, rows.first().route)
        assertEquals(DirectIntervals(3, 1, 1, 0, 50000, 1), rows.first().input)
        assertEquals(DirectIntervals(2, 1, 1, 1, 70000), rows.first().submitted)
        assertEquals(DirectIntervals(2, 1, 1, 1, 83000), rows.first().rendered)
        assertEquals(DirectIntervals(1, 1, 0, 0, 28000), rows.last().submitted)
        assertEquals(DirectIntervals(1, 0, 0, 0, 18000), rows.last().rendered)
        assertEquals(1, rows.first().superseded)
        assertEquals(1, rows.first().lateSubmitted)
        assertEquals(66000, rows.first().maxDecodeUs)
        assertEquals(7, rows.first().maxReleaseUs)
        assertEquals(1, rows.last().inputTimeouts)
        assertEquals(1, rows.last().menuDrawn)
        assertEquals(1, rows.last().menuRetried)
        assertEquals(rows, p.finish())
    }

    @Test fun noFalseStallsAcrossPausedPlaybackTransportChangesOrAbsentCallbacks() {
        val tracker = SessionReportTracker("Game", "TV", "1080p", 60)
        tracker.directOutput = true
        tracker.begin(0, "LAN")
        val p = tracker.directPerformance
        p.started("DIRECT_SYNC")
        p.output(30_000_000, 0, 0, false)
        tracker.setVisible(false)
        p.output(10_000_000_000, 0, 0, false)
        tracker.setVisible(true)
        p.output(55_000_000_000, 0, 0, false)
        p.rendered(49_000_000_000)
        tracker.beginTransport()
        p.started("DIRECT_SYNC_FALLBACK")
        p.output(59_000_000_000, 0, 0, false)
        val rows = tracker.finish(59_001, SessionEnd.USER)!!.health.directMinutes
        assertEquals(3, rows.sumOf { it.submitted.count })
        assertEquals(0, rows.sumOf { it.submitted.over25Ms })
        assertEquals(0, rows.sumOf { it.rendered.count })
        assertEquals(PresentationRoute.DIRECT_SYNC_FALLBACK, rows.last().route)
        assertTrue(SessionHealth.read(JSONObject()).directMinutes.isEmpty())
        assertNull(DirectMinute.read(rows.first().json().put("route", "EGL")))
        assertNull(DirectMinute.read(rows.first().json().put("lateSubmitted", -1)))
    }

    @Test fun boundedDuringLongSessions() {
        val p = DirectPerformance()
        p.begin(0)
        repeat(240) { minute -> p.output(minute*60_000_000_000L, 1000, 100, false) }
        assertEquals(DirectMinute.LIMIT, p.finish().size)
        assertEquals(239*60_000L, p.finish().last().ms)
    }

    @Test fun callbackDeliveryAndFrameTimesRemainSeparateAcrossMinuteBoundaries() {
        val p = DirectPerformance()
        p.begin(0)
        p.started("DIRECT_SYNC")
        p.output(59_950_000_000, 3_000_000, 80_000, false)
        p.adjusted(59_950_000_000, 2_750_000)
        p.output(60_002_000_000, 3_000_000, 90_000, false)
        p.feedback(59_960_000_000, 75_000_000, 10_080_000, 4)
        p.feedback(60_010_000_000, 22_000_000, 8_090_000, 2)
        p.feedback(60_010_000_000, 19_000_000, -1, 0)
        val rows = p.finish()
        val a = rows.first()
        assertEquals(DirectFeedback(1,0,0,10080,1,75000,1,2750),a.feedback)
        assertEquals(DirectFeedback(1,1,2,8090,0,22000,0,0),rows.last().feedback)
        assertEquals(1,rows.last().rendered.count)
        assertEquals(1,rows.last().rendered.over33Ms)
        for (item in rows) assertEquals(item,DirectMinute.read(JSONObject(item.json().toString())))
        val legacy = a.json().apply { remove("feedback"); remove("menuCommitted") }
        assertEquals(a.copy(feedback = null),DirectMinute.read(legacy))
        assertNull(DirectMinute.read(a.json().apply { getJSONObject("feedback").put("maxLeadUs",3001) })?.feedback)
    }

    @Test fun directMarkersPairLocalInputWithSurfaceAndCodecGapsWithoutInventingEglSamples() {
        for (route in listOf("DIRECT", "DIRECT_ASYNC")) {
            val tracker = SessionReportTracker("Game", "TV", "1080p", 60)
            tracker.directOutput = true
            val trace = NativeLatencyTrace()
            tracker.imagePerformance.latency = trace
            tracker.begin(1000, "LAN")
            val p = tracker.directPerformance
            p.started(route)
            val start = 1_000_000_000L
            p.output(start, 0, 0, false)
            p.rendered(start)
            p.output(start + 16_000_000, 0, 0, false)
            p.output(start + 32_000_000, 0, 0, true)
            p.rendered(start + 34_000_000)
            assertTrue(trace.mark(start + 50_000_000))
            trace.sent(start + 55_000_000, 100)
            p.reset()
            p.output(start + 500_000_000, 0, 0, false)
            p.rendered(start + 510_000_000)
            val report = tracker.finish(2000, SessionEnd.USER)!!
            val json = report.shareableJson("test").getJSONObject("health")
            val saved = SessionHealth.read(JSONObject(json.toString())).nativeLatency!!
            assertEquals(listOf(50L), saved.marksMs)
            val row = saved.json().getJSONArray("seconds").getJSONObject(0)
            assertEquals(1, row.getInt("acceptedReports"))
            assertEquals(16000, row.getJSONArray("directSubmitGap").getInt(4))
            assertEquals(34000, row.getJSONArray("directFeedbackGap").getInt(4))
            assertFalse(row.has("eglGap"))
        }
    }
}
