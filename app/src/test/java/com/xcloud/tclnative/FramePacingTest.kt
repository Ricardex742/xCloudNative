package com.xcloud.tclnative

import com.xcloud.tclnative.renderer.*
import org.junit.Assert.*
import org.junit.Test
import org.webrtc.VideoFrame
import org.webrtc.VideoSink

class FramePacingTest {
    private class Buffer : VideoFrame.Buffer {
        var refs=1
        override fun getWidth()=16
        override fun getHeight()=16
        override fun retain() { refs++ }
        override fun release() { refs--;check(refs>=0) }
        override fun toI420(): VideoFrame.I420Buffer = throw UnsupportedOperationException()
        override fun cropAndScale(x: Int,y: Int,w: Int,h: Int,sw: Int,sh: Int): VideoFrame.Buffer = throw UnsupportedOperationException()
    }
    private class Clock : FramePacingScheduler {
        var now=0L;var closed=false
        var removals=0
        val tasks=mutableMapOf<Runnable,Long>()
        override fun nowNs()=now
        override fun post(task: Runnable,delayMs: Long) { check(!closed);tasks[task]=now+delayMs*1_000_000 }
        override fun remove(task: Runnable) { removals++;tasks.remove(task) }
        override fun close() { closed=true;tasks.clear() }
        fun runUntil(atNs: Long) {
            val job = tasks.entries.singleOrNull()
            if (job != null && job.value <= atNs) {
                now = job.value
                tasks.remove(job.key)
                job.key.run()
            }
            now = atNs
        }
        fun advance(ms: Long) {
            now+=ms*1_000_000
            val due=tasks.filterValues { it<=now }.keys.toList()
            due.forEach { tasks.remove(it);it.run() }
        }
    }
    @Test fun stableFramesNeverScanTheHandlerQueueForNonexistentWork() {
        val clock = Clock()
        var delivered = 0
        val sink = FramePacedVideoSink(VideoSink { delivered++ }, clock)
        repeat(600) { i ->
            val frame = VideoFrame(Buffer(), 0, i * 16_666_667L + 1)
            sink.onFrame(frame)
            frame.release()
            clock.advance(if (i % 3 == 0) 16 else 17)
        }
        sink.close()
        assertEquals(600, delivered)
        assertEquals(0, clock.removals)
    }

    @Test fun smoothDeadlinesMatchTheSortedWindowIncludingTiesAndWraparound() {
        val planner = FrameCadencePlanner()
        val samples = java.util.ArrayDeque<Long>()
        val random = java.util.Random(42)
        var offset = 0L
        repeat(12000) { i ->
            val variation = if (i % 9 == 0) 0L else (random.nextInt(13) - 6) * 1_000_000L
            val stamp = 1_000_000_000L + i * 16_666_667L
            val arrival = stamp + variation
            if (samples.size == 31) samples.removeFirst()
            samples.addLast(variation)
            val sorted = samples.sorted()
            offset = maxOf(sorted[(sorted.size - 1) * 95 / 100], offset - 500_000L)
            val delay = minOf(offset - variation, 14_666_667L + sorted.first() - variation, 10_000_000L)
            assertEquals(arrival + delay.coerceAtLeast(0), planner.schedule(stamp, arrival))
        }
    }

    @Test fun irregularFramesAndTimestampResetsNeverScheduleMoreThanOneFrameAhead() {
        val planner=FrameCadencePlanner();var arrival=1_000_000_000L;var timestamp=100_000_000L
        repeat(500) { i ->
            arrival+=if(i%7==0) 25_000_000L else 16_000_000L
            timestamp=if(i==250) 1L else timestamp+16_666_667L
            val due=planner.schedule(timestamp,arrival)
            assertTrue(due>=arrival && due<=arrival+FrameCadencePlanner.MAX_DELAY_NS)
        }
    }
    @Test fun onlyTheLatestPendingFrameIsRetainedAndShutdownReleasesIt() {
        val clock=Clock();val seen=mutableListOf<VideoFrame>()
        val sink=FramePacedVideoSink(VideoSink { seen+=it },clock)
        val waits = mutableListOf<Pair<Long, Long>>()
        sink.observer = PacingObserver { wait, replaced -> waits += wait to replaced }
        val first=Buffer();val second=Buffer();val third=Buffer()
        val f1=VideoFrame(first,0,1);sink.onFrame(f1);f1.release()
        val f2=VideoFrame(second,0,16_666_668);sink.onFrame(f2);f2.release()
        assertEquals(0,first.refs);assertEquals(1,second.refs);assertEquals(1,clock.tasks.size)
        clock.advance(4)
        assertEquals(listOf(4_000_000L to 1L), waits)
        assertEquals(listOf(f2),seen);assertEquals(0,second.refs)
        val f3=VideoFrame(third,0,33_333_335);sink.onFrame(f3);f3.release()
        assertEquals(1,third.refs);sink.close();sink.close()
        assertEquals(0,third.refs);assertTrue(clock.tasks.isEmpty());assertTrue(clock.closed)
        val after=Buffer();val f4=VideoFrame(after,0,40_000_000);sink.onFrame(f4);f4.release();assertEquals(0,after.refs)
    }
    @Test fun immediateAndSmoothUseTheSameCadenceProbeWithIrregularDelivery() {
        val clock = Clock()
        val immediate = EglSubmissionCadence()
        val smooth = EglSubmissionCadence()
        val sink = FramePacedVideoSink(VideoSink { smooth.observe(clock.nowNs()) }, clock)
        try {
            listOf(0L, 24L, 26L, 48L, 65L, 91L, 96L, 119L).forEachIndexed { index, arrival ->
                while (clock.nowNs() / 1_000_000 < arrival) clock.advance(1)
                val frame = VideoFrame(Buffer(), 0, 1 + index * 16_666_667L)
                immediate.observe(clock.nowNs())
                sink.onFrame(frame)
                frame.release()
            }
            repeat(20) { clock.advance(1) }
            assertEquals("VIDEO_EGL_CADENCE/submissions=8 gap_samples=7 gap_mean_max_ms=17.00/26.00", immediate.diagnostics())
            val paced = smooth.diagnostics()
            assertTrue(paced, paced.startsWith("VIDEO_EGL_CADENCE/submissions=8 gap_samples=7 "))
            assertTrue(paced, paced.substringAfterLast('/').toDouble() < 26.0)
            assertTrue(sink.diagnostics().contains("replaced=0"))
            assertTrue(sink.diagnostics().contains("deadline_overrun_max_ms="))
        } finally {
            sink.close()
        }
    }

    @Test fun shortJitterBurstsNeverHoldTheOriginalUntilTheNextFrame() {
        for (stamped in listOf(true, false)) {
            val rng = java.util.Random(734989L)
            val clock = Clock()
            val buffers = List(7200) { Buffer() }
            var delivered = 0
            var previous = 0L
            var longGaps = 0
            var maxWait = 0L
            val sink = FramePacedVideoSink(VideoSink {
                if (previous != 0L && clock.now - previous > 25_000_000L) longGaps++
                previous = clock.now
                delivered++
            }, clock)
            sink.observer = PacingObserver { wait, replaced ->
                assertEquals(0L, replaced)
                maxWait = maxOf(maxWait, wait)
            }
            buffers.forEachIndexed { i, buffer ->
                val stamp = 1_000_000_000L + i * 1_000_000_000L / 60
                val late = if (i % 17 == 3 || i % 17 == 11) 13_000_000L else 0L
                clock.runUntil(stamp + 4_000_000_000L + late + rng.nextInt(2_000_001) - 1_000_000)
                val frame = VideoFrame(buffer, 0, if (stamped) stamp else 0)
                sink.onFrame(frame)
                frame.release()
                assertEquals(1, clock.tasks.size)
            }
            clock.runUntil(clock.now + 20_000_000L)
            sink.close()
            assertEquals(buffers.size, delivered)
            assertTrue(buffers.all { it.refs == 0 })
            assertTrue(maxWait <= if (stamped) 10_000_000L else 3_000_000L)
            if (stamped) assertTrue(longGaps < 10)
        }
    }

    @Test fun punctualInputAndClockDiscontinuitiesNeedNoHold() {
        val planner = FrameCadencePlanner()
        repeat(100) { i ->
            val now = 1_000_000_000L + i * 16_666_667L
            assertEquals(now, planner.schedule(if (i < 50) 0L else now + 1, now))
        }
        val t = 3_000_000_000L
        assertEquals(t, planner.schedule(1, t))
        assertEquals(t + 1, planner.schedule(1, t + 1))
        assertEquals(t + 2, planner.schedule(0, t + 2))
    }

    @Test fun onlyOneClockControlsEachPresentationPath() {
        for (fps in listOf(0, 30, 60)) {
            val compatibility = PresentationLimit(fps, interpolating = false, compatibility = true)
            assertEquals(30, compatibility.webRtcFps)
            assertNull(compatibility.beforePacing)
            val generated = PresentationLimit(fps, interpolating = true, compatibility = false)
            assertEquals(0, generated.webRtcFps)
            assertNull(generated.beforePacing)
            val native = PresentationLimit(fps, interpolating = false, compatibility = false)
            assertEquals(if (fps == 60) 60 else 0, native.webRtcFps)
            assertEquals(fps == 30, native.beforePacing != null)
        }
    }

    @Test fun thirtyFpsCapHandlesClockChangesAndDoesNotBankCreditDuringPauses() {
        for (source in listOf(30, 60, 90, 120)) {
            for (stamped in listOf(true, false)) {
                val limit = ThirtyFpsLimit()
                var count = 0
                repeat(source * 120) { i ->
                    val stamp = 1_000_000_000L + i * 1_000_000_000L / source
                    val now = stamp + if (i % 180 < 90 && source <= 60) 12_000_000 else 0
                    if (limit.accept(now, if (stamped) stamp else 0)) count++
                }
                assertTrue("source=$source pts=$stamped count=$count", count in 3600..3601)
                assertTrue(limit.accept(500_000_000_000, 1))
                assertFalse(limit.accept(500_000_000_001, 2))
            }
        }
    }

    @Test fun roundedDecoderTimestampsDoNotLoseAnEntireSlotOverTime() {
        for (fps in listOf(30, 60)) {
            val limit = ThirtyFpsLimit()
            val planner = FrameCadencePlanner()
            val step = 1_000_000L * (1000 / fps)
            repeat(fps * 120) { i ->
                val now = 1_000_000_000L + i * 1_000_000_000L / fps
                val stamp = 1 + step * i
                assertEquals(i % (fps / 30) == 0, limit.accept(now, stamp))
                assertTrue(planner.schedule(stamp, now) - now < 1_000_000L)
            }
        }
    }

    @Test fun thirtyFpsCapKeepsAlternateSourceFramesThroughJitter() {
        val limit = ThirtyFpsLimit()
        val rng = java.util.Random(734989L)
        repeat(7200) { i ->
            val stamp = 1_000_000_000L + i * 1_000_000_000L / 60
            val arrival = stamp + rng.nextInt(14_000_001) - 7_000_000
            assertEquals(i % 2 == 0, limit.accept(arrival, stamp))
        }
    }

    @Test fun replacingTheSurfaceDoesNotCountItsDowntimeAsAFrameGap() {
        val cadence = EglSubmissionCadence()
        cadence.observe(1)
        assertTrue(cadence.diagnostics().endsWith("gap_mean_max_ms=n/d"))
        cadence.observe(16_000_001)
        cadence.surfaceChanged()
        cadence.observe(900_000_001)
        cadence.observe(920_000_001)
        assertEquals("VIDEO_EGL_CADENCE/submissions=4 gap_samples=2 gap_mean_max_ms=18.00/20.00", cadence.diagnostics())
    }

    @Test fun deliveryFailureReleasesOwnershipAndStopsTheScheduler() {
        val clock=Clock();var failures=0
        val sink=FramePacedVideoSink(VideoSink { throw IllegalStateException("closed renderer") },clock) { failures++ }
        val buffer=Buffer();val frame=VideoFrame(buffer,0,1);sink.onFrame(frame);frame.release()
        clock.advance(4)
        assertEquals(0,buffer.refs);assertEquals(1,failures);assertTrue(clock.closed)
    }
}
