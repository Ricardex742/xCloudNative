package com.xcloud.tclnative

import com.xcloud.tclnative.diagnostics.*
import com.xcloud.tclnative.webrtc.InputMetrics
import com.xcloud.tclnative.webrtc.StreamMetrics
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.webrtc.ImageGpuTimer

class ImagePerformanceTest {
    private fun ImagePerformance.frame(ms: Long, bytes: Long = 0) {
        val ns = ms * 1_000_000
        submitted(ns, ns - 5_000_000, ns - 3_000_000, bytes, ImageGpuTimer.State.ACTIVE)
    }

    @Test fun downshiftDoesNotDiluteTheUhdTimeOrMissCount() {
        val p = ImagePerformance().apply { begin(0) }
        p.frame(1)
        p.result(2_000_000, ImageGpuTimer.Stage.TV_SCALE, 4_000_000)
        p.completed(2_000_000, 18_000_000)
        p.result(3_000_000, ImageGpuTimer.Stage.TV_SCALE, 2_000_000)
        p.completed(3_000_000, 16_666_666)
        p.result(4_000_000, ImageGpuTimer.Stage.TV_SCALE_1440, 1_000_000)
        p.completed(4_000_000, 12_000_000)
        p.completed(5_000_000, 10_000_000)
        val minute = p.finish().single()
        val saved = checkNotNull(ImageMinute.read(JSONObject(minute.json().toString())))
        assertEquals(4L, saved.metrics["gpuFrameSamples"])
        assertEquals(2L, saved.metrics["gpuUhdSamples"])
        assertEquals(17333L, saved.metrics["gpuUhdMeanUs"])
        assertEquals(18000L, saved.metrics["gpuUhdMaxUs"])
        assertEquals(1L, saved.metrics["gpuUhdOverBudget60"])
        assertEquals(ImageStageTime(2, 3000, 4000), saved.stages["TV_SCALE"])
        assertEquals(ImageStageTime(1, 1000, 1000), saved.stages["TV_SCALE_1440"])
    }

    @Test fun headroomNeedsRecentUninterruptedWholeFrameSamplesAndResetsOnPressure() {
        val p = ImagePerformance().apply { begin(0) }
        fun sample(ms: Long, ns: Long = 12_000_000) = p.completed(ms * 1_000_000, ns)
        for (s in 0L..9L) sample(s * 1_000)
        assertFalse(p.hasGpuHeadroom(10_000))
        sample(10_000)
        assertTrue(p.hasGpuHeadroom(11_500))
        assertFalse(p.hasGpuHeadroom(11_501))
        sample(12_000)
        assertFalse(p.hasGpuHeadroom(12_000))
        for (s in 13L..22L) sample(s * 1_000)
        assertTrue(p.hasGpuHeadroom(22_000))
        sample(23_000, 12_000_001)
        assertFalse(p.hasGpuHeadroom(23_000))
        for (s in 24L..34L) sample(s * 1_000)
        p.rejected(34_500_000_000)
        assertFalse(p.hasGpuHeadroom(34_500))
        for (s in 35L..45L) sample(s * 1_000)
        p.reset(false)
        assertFalse(p.hasGpuHeadroom(45_000))
    }

    @Test fun thresholdsAreStrictAndDrawIsSeparateFromSubmission() {
        val p = ImagePerformance()
        p.begin(100)
        var time = 100L
        p.frame(time)
        for (gap in listOf(25, 26, 33, 34, 50, 51)) {
            time += gap
            p.frame(time)
        }
        val row = p.finish().single()
        assertEquals(7, row.submissions)
        assertEquals(listOf(0,0,0,0,1,2,2,1,0), row.gapBins)
        assertEquals(5L, row.metrics["over25Ms"])
        assertEquals(3L, row.metrics["over33Ms"])
        assertEquals(1L, row.metrics["over50Ms"])
        assertEquals(2000L, row.metrics["drawMeanUs"])
        assertEquals(3000L, row.metrics["drawToSubmitMaxUs"])
        assertEquals(51000L, row.metrics["gapP99Us"])
    }

    @Test fun longSessionsRetainTailSpikesAndMinuteBoundariesAfterExport() {
        val p = ImagePerformance()
        p.begin(500)
        repeat(121) { minute ->
            val base = 500L + 60000L * minute
            var now = base
            p.frame(now)
            repeat(3599) frame@{ i ->
                now = base + (i + 1) * 1000L / 60
                if (minute == 90 && i in 500..810) return@frame
                p.frame(now)
            }
            p.completed((base + 70) * 1_000_000, 12_000_000)
            p.completed((base + 80) * 1_000_000, 18_000_000)
            p.result((base + 90) * 1_000_000, ImageGpuTimer.Stage.RCAS, 1200000)
            p.result((base + 120) * 1_000_000, ImageGpuTimer.Stage.RCAS, 1600000)
            p.resources(base, ImageResources(12000L + minute, 2000, 100, 450, false, 0.75f))
            p.sample(base, StreamMetrics(receivedFrames=60, decodedFrames=59, droppedFrames=1,
                decodeMs=8.5, processCpuMsPerSecond=170.0), 2)
        }
        val data = SessionHealth(imageMinutes = p.finish())
        val points = data.imageMinutes
        assertEquals(121, points.size)
        assertEquals(7200000, points.last().ms)
        assertEquals(1L, points[90].metrics["over50Ms"])
        assertTrue(points[90].metrics.getValue("gapMaxUs") > 5000000)
        assertEquals(17000L, points[90].metrics["gapP95Us"])
        assertEquals(3599, points.first().gapBins.sum())
        assertEquals(3600, points[1].gapBins.sum())
        assertEquals(750L, points[1].metrics["maxThermalHeadroomMilli"])
        assertEquals(8500L, points[1].metrics["decodeMeanUs"])
        assertEquals(2L, points[1].metrics["gpuFrameSamples"])
        assertEquals(15000L, points[1].metrics["gpuFrameMeanUs"])
        assertEquals(18000L, points[1].metrics["gpuFrameMaxUs"])
        assertEquals(1L, points[1].metrics["gpuOverBudget60"])
        assertEquals(ImageStageTime(2,1400,1600), points[1].stages["RCAS"])
        assertEquals(data, SessionHealth.read(JSONObject(data.json().toString())))
    }

    @Test fun freezesAfterFinishAndSkipsBackgroundAndTransportGaps() {
        val tracker = SessionReportTracker("Game", "Device", "1080p", 60)
        val p = tracker.imagePerformance
        p.frame(10)
        tracker.begin(100,"LAN")
        p.frame(110, 8192)
        p.frame(126, 4096)
        tracker.setVisible(false)
        p.frame(20100)
        tracker.setVisible(true)
        p.frame(50000)
        tracker.beginTransport()
        p.frame(59000)
        p.frame(59016)
        val report = tracker.finish(59500, SessionEnd.USER)!!
        p.frame(59501)
        val exported = report.shareableJson("test").getJSONObject("health")
        val row = SessionHealth.read(exported).imageMinutes.single()
        assertEquals(5, row.submissions)
        assertEquals(2, row.gapBins.sum())
        assertEquals(16000L, row.metrics["gapMaxUs"])
        assertEquals(8L, row.metrics["peakTargetsKiB"])
        assertEquals(1L, row.metrics["targetShrinks"])
        assertEquals("UNAVAILABLE", exported.getString("physicalPresentation"))
        assertFalse(p.probeDue(100000))
    }

    @Test fun pacingReplacementsRateLimitAndControllerWindowsStaySeparateInJson() {
        val p = ImagePerformance()
        p.begin(100)
        fun input(at: Long, count: Long, ns: Long, delayMs: Double) =
            p.sample(at, StreamMetrics(), null, InputMetrics(polls = 100, maxSchedulerDelayMs = delayMs,
                acceptedEdges = count, edgeTotalNs = ns))
        input(200, 4, 8_000_000, 2.25)
        input(300, 6, 11_000_000, 1.0)
        p.paced(400, 1_000_000, 2)
        p.paced(500, 5_000_000, 0)
        p.limited(600)
        input(60120, 7, 14_000_000, 1.0)
        p.reset(false)
        input(60130, 8, 18_000_000, 20.0)
        p.paced(60140, 9_000_000, 1)
        p.reset(true)
        input(60150, 12, 32_000_000, 2.0)
        input(60160, 1, 800_000, 1.5)
        input(60170, 2, 1_800_000, 1.5)
        val data = SessionHealth(imageMinutes = p.finish())
        val rows = SessionHealth.read(JSONObject(data.json().toString())).imageMinutes
        assertEquals(data.imageMinutes, rows)
        val first = rows.first().metrics
        assertEquals(2L, first["pacingSamples"])
        assertEquals(3000L, first["pacingMeanUs"])
        assertEquals(5000L, first["pacingMaxUs"])
        assertEquals(2L, first["pacingReplaced"])
        assertEquals(1L, first["localFpsLimited"])
        assertEquals(2250L, first["inputSchedulerMaxUs"])
        assertEquals(2L, first["inputEdges"])
        assertEquals(1500L, first["inputQueueMeanUs"])
        val second = rows.last().metrics
        assertFalse(second.containsKey("pacingSamples"))
        assertFalse(second.containsKey("localFpsLimited"))
        assertEquals(2000L, second["inputSchedulerMaxUs"])
        assertEquals(2L, second["inputEdges"])
        assertEquals(2000L, second["inputQueueMeanUs"])
    }

    @Test fun missingReadingsAndLegacyReportsDoNotInventNumbers() {
        val p = ImagePerformance()
        p.begin(100)
        assertTrue(p.probeDue(100))
        assertFalse(p.probeDue(30099))
        assertTrue(p.probeDue(30100))
        p.resources(30100, ImageResources(null, 1, null, null, true, Float.NaN))
        val row = p.finish().single()
        assertFalse(row.metrics.containsKey("maxThermalHeadroomMilli"))
        assertEquals(1L, row.metrics["memoryPressure"])
        assertTrue(row.stages.isEmpty())
        assertTrue(SessionHealth.read(JSONObject()).imageMinutes.isEmpty())
        val malformed = row.json().put("gapBins", JSONArray(listOf(-1)))
        assertNull(ImageMinute.read(malformed))
        val tracker = SessionReportTracker("Game", "Device", "1080p", 60)
        tracker.directOutput = true
        tracker.begin(100,"LAN")
        tracker.imagePerformance.frame(400)
        assertTrue(tracker.finish(500, SessionEnd.USER)!!.health.imageMinutes.isEmpty())
    }

    @Test fun retentionIsBoundedAndLateGpuResultsStayWithTheirOriginalMinute() {
        val p = ImagePerformance()
        p.begin(0)
        repeat(ImageMinute.LIMIT + 1) { p.frame(it * 60000L + 10) }
        p.result((ImageMinute.LIMIT * 60000L - 1) * 1000000, ImageGpuTimer.Stage.IMAGE, 10_000)
        val rows = p.finish()
        assertEquals(ImageMinute.LIMIT, rows.size)
        assertEquals(60000L, rows.first().ms)
        assertTrue(rows.last().stages.isEmpty())
        assertEquals(10L, rows[rows.lastIndex - 1].stages.getValue("IMAGE").meanUs)
    }
}
