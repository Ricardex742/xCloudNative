package com.xcloud.tclnative

import android.os.PowerManager
import com.xcloud.tclnative.renderer.*
import com.xcloud.tclnative.settings.ExperimentalFrameGeneration
import org.junit.Assert.*
import org.junit.Test
import org.webrtc.VideoFrame
import org.webrtc.VideoSink

class MotionFrameSinkTest {
    private class Buffer(private val done: ()->Unit={}): VideoFrame.Buffer {
        var refs=1
        override fun getWidth()=128
        override fun getHeight()=96
        override fun retain(){refs++}
        override fun release(){refs--;check(refs>=0);if(refs==0)done()}
        override fun toI420(): VideoFrame.I420Buffer=throw UnsupportedOperationException()
        override fun cropAndScale(x: Int,y: Int,w: Int,h: Int,sw: Int,sh: Int): VideoFrame.Buffer=throw UnsupportedOperationException()
    }
    private class Clock: FramePacingScheduler {
        var now=1_000_000_000L;var closes=0
        val tasks=linkedMapOf<Runnable,Long>()
        override fun nowNs()=now
        override fun post(task: Runnable,delayMs: Long){check(closes==0);tasks[task]=now+delayMs*1_000_000L}
        override fun remove(task: Runnable){tasks.remove(task)}
        override fun close(){closes++;tasks.clear()}
        fun advance(ns: Long){
            val target=now+ns
            while(true){
                val next=tasks.minByOrNull {it.value} ?: break
                if(next.value>target)break
                tasks.remove(next.key);now=maxOf(now,next.value);next.key.run()
            }
            now=maxOf(now,target)
        }
        fun flush(){advance(0)}
    }
    private open class Backend(private val clock: Clock): MotionInterpolationBackend {
        var signature=20;var costNs=0L;var fail=false;var prepared=0;var committed=0;var leases=0;var closes=0;var resets=0
        var callback: (()->Unit)?=null
        var onReduce: () -> Boolean = { false }
        val buffers=mutableListOf<Buffer>()
        override fun prepare(frame: VideoFrame): ByteArray {
            prepared++;clock.now+=costNs
            if(fail)throw IllegalStateException("injected EGL failure")
            return ByteArray(32){signature.toByte()}
        }
        override fun interpolate(timestampNs: Long): MotionFrameResult {
            if (leases >= 2) return MotionFrameResult.Unavailable
            leases++
            val b=Buffer {leases--;if(leases==0)callback?.also {callback=null;it()}}
            buffers += b
            return MotionFrameResult.Generated(VideoFrame(b, 0, timestampNs))
        }
        override fun commit(){committed++}
        override fun reset(){resets++}
        override fun reduceWorkload() = onReduce()
        override fun diagnostics()="synthetic test backend"
        override fun close(released: ()->Unit){closes++;if(leases==0)released()else callback=released}
    }
    private class NativeBackend(private val clock: Clock) : Backend(clock), NativeThirtyMotionBackend {
        private var history = false
        var gpuFrames = 0
        var still = false
        override fun interpolate(timestampNs: Long): MotionFrameResult =
            if (still) MotionFrameResult.PreserveOriginal else super.interpolate(timestampNs)
        override fun prepareNativeThirty(frame: VideoFrame): Boolean {
            gpuFrames++
            clock.now += costNs
            val ready = history
            history = true
            return ready
        }
        override fun reset() {
            super.reset()
            history = false
        }
    }

    @Test fun stillScenesUseEveryOriginalImmediatelyAndResumeInterpolationOnMotion() {
        val clock = Clock()
        val backend = NativeBackend(clock)
        val seen = mutableListOf<Long>()
        val sink = MotionFrameSink(VideoSink { seen += it.timestampNs }, { backend }, clock)
        val originals = mutableListOf<Long>()
        backend.still = true
        repeat(38) {
            originals += clock.now
            val input = push(sink, clock.now)
            clock.flush()
            assertEquals(0, input.refs)
            assertEquals(originals.last(), seen.last())
            clock.advance(33_333_333L)
        }
        assertEquals(originals, seen)
        assertEquals(FrameGenerationPhase.ORIGINAL, sink.snapshot().phase)
        assertEquals(0L, sink.snapshot().generated)
        assertTrue(sink.diagnostics().contains("expired=0"))
        assertTrue(sink.diagnostics().contains("preserved originals=32"))
        assertTrue(sink.diagnostics().contains("enabled=true"))

        backend.still = false
        val moving = clock.now
        val input = push(sink, moving)
        clock.flush()
        assertEquals(moving - 16_666_666L, seen.last())
        clock.advance(33_333_333L)
        assertEquals(moving, seen.last())
        assertEquals(0, input.refs)
        assertEquals(1L, sink.snapshot().generated)
        sink.close()
        clock.flush()
    }

    private fun push(sink: MotionFrameSink,timestamp: Long): Buffer {
        val b=Buffer();val f=VideoFrame(b,0,timestamp);sink.onFrame(f);f.release();return b
    }

    @Test fun motionCostPercentileMatchesSortedHistoryIncludingTiesAndPartialWindows() {
        val random = java.util.Random(2856L)
        val values = DoubleArray(32)
        repeat(200) {
            for (count in 1..values.size) {
                values[count-1] = random.nextInt(20).toDouble()
                val reference = values.copyOf(count).sorted()[((count-1)*.95).toInt()]
                assertEquals(reference,motionP95(values,count),0.0)
            }
        }
    }

    @Test fun stillHighRateScenesSkipCopiesKeepEveryOriginalAndResumeFromAdjacentFrames() {
        for (adaptive in listOf(true,false)) for (hz in listOf(90,120)) {
            val clock=Clock()
            val backend=Backend(clock)
            val output=mutableListOf<Long>()
            val original=mutableListOf<Long>()
            val sink=MotionFrameSink(VideoSink { output+=it.timestampNs },{backend},clock,
                sourceFps=60,initialTargetFps=hz,adaptiveCadence=adaptive)
            fun feed(level: Int) {
                backend.signature=level
                original+=clock.now
                push(sink,clock.now)
                clock.advance(16_666_667L)
            }
            repeat(600) { feed(40) }
            assertEquals(original,output)
            assertTrue(backend.prepared in 235..255)
            assertEquals(backend.prepared,backend.committed)
            assertTrue(sink.diagnostics().contains("idleSkips=${600-backend.prepared}"))
            assertEquals(FrameGenerationPhase.ORIGINAL,sink.snapshot().phase)
            val resumed=clock.now
            repeat(60) { feed(54 + it%2*12) }
            assertTrue(sink.snapshot().generated >= if (hz==120) 50L else 25L)
            assertTrue(output.containsAll(original))
            assertTrue(output.filterNot { it in original }.all { it > resumed })
            assertTrue(output.zipWithNext().all { it.first < it.second })
            assertEquals(0,backend.leases)
            sink.close();clock.flush()
        }
    }

    @Test fun idleProbesEndOnTimingDiscontinuityAndNeverHideASlowPan() {
        val clock=Clock()
        val backend=Backend(clock)
        val sink=MotionFrameSink(VideoSink {},{backend},clock,sourceFps=60,
            initialTargetFps=120,adaptiveCadence=true)
        fun feed(level: Int) {
            backend.signature=level
            push(sink,clock.now)
            clock.advance(16_666_667L)
        }
        repeat(13) { feed(40) }
        val before=backend.prepared
        feed(40)
        assertEquals(before,backend.prepared)
        clock.advance(24_000_000L)
        feed(40)
        assertEquals(before+1,backend.prepared)
        repeat(60) { feed(41 + it%2) }
        assertEquals(before+61,backend.prepared)
        assertEquals(0L,sink.snapshot().generated)
        sink.close();clock.flush()
    }

    @Test fun persistentOverloadBypassesAllGpuWorkBrieflyAndRecoversWithoutDroppingOriginals() {
        val clock=Clock()
        val backend=Backend(clock).apply { costNs=9_000_000L }
        val output=mutableListOf<Long>()
        val originals=mutableListOf<Long>()
        val sink=MotionFrameSink(VideoSink { output+=it.timestampNs },{backend},clock,
            sourceFps=60,initialTargetFps=120,suspendOnPerformance=false,adaptiveCadence=true)
        val start=clock.now
        fun feed() {
            val next=start+originals.size*16_666_667L
            clock.advance(next-clock.now)
            backend.signature=40+originals.size%2*10
            originals+=next
            push(sink,next)
            clock.flush()
        }
        repeat(17) { feed() }
        assertEquals(12L,sink.sample(120f).missed)
        val before=backend.prepared
        repeat(7) { feed() }
        assertEquals(before,backend.prepared)
        assertEquals(originals,output)
        assertTrue(sink.diagnostics().contains("overloadSkips=7"))
        backend.costNs=1_000_000L
        repeat(65) { feed() }
        clock.advance(30_000_000L)
        assertTrue(sink.snapshot().generated >= 58)
        assertTrue(output.containsAll(originals))
        assertTrue(output.zipWithNext().all { it.first < it.second })
        assertEquals(0,backend.leases)
        sink.close();clock.flush()
    }

    @Test fun heatLimitsSearchWithoutChangingFrameRateAndRespectsTheUsersSwitch() {
        val clock=Clock()
        val transitions=mutableListOf<Boolean>()
        val backend=object : Backend(clock) {
            override fun setThermalSearchLimit(limited: Boolean) { transitions+=limited }
        }
        val sink=MotionFrameSink(VideoSink {},{backend},clock,sourceFps=60,
            initialTargetFps=120,suspendOnPerformance=false,adaptiveCadence=true)
        var index=0
        fun sample(ms: Long, status: Int?, protection: Boolean=true) {
            sink.updateThermalBudget(status,protection,ms)
            backend.signature=40+index++%2*10
            push(sink,clock.now);clock.advance(16_666_667L)
        }
        sample(0,PowerManager.THERMAL_STATUS_LIGHT)
        sample(2500,PowerManager.THERMAL_STATUS_LIGHT)
        sample(3000,PowerManager.THERMAL_STATUS_NONE)
        assertTrue(transitions.isEmpty())
        sample(4000,PowerManager.THERMAL_STATUS_LIGHT)
        sample(7000,PowerManager.THERMAL_STATUS_LIGHT)
        sample(8000,PowerManager.THERMAL_STATUS_NONE)
        sample(19999,PowerManager.THERMAL_STATUS_NONE)
        assertEquals(listOf(true),transitions)
        sample(20000,PowerManager.THERMAL_STATUS_NONE)
        sample(21000,PowerManager.THERMAL_STATUS_MODERATE)
        sample(21001,PowerManager.THERMAL_STATUS_MODERATE,false)
        sample(22000,PowerManager.THERMAL_STATUS_SEVERE,false)
        sample(23000,null)
        assertEquals(listOf(true,false,true,false),transitions)
        assertEquals(120,sink.targetFps)
        assertEquals((index-5).toLong(),sink.snapshot().generated)
        assertEquals(0,backend.resets)
        sink.close();clock.flush()
    }

    @Test fun displayLimitKeepsEvenSpacingWithJitterAndShortGpuSpikes() {
        val jitterUs = intArrayOf(0, 800, -600, 350, -300, 450, -850, 580, -550, 0, 600, -450, 0)
        for (target in listOf(90, 120)) for (mediaClock in listOf(false, true)) {
            val clock = Clock()
            val backend = Backend(clock)
            val start = clock.now
            val submissions = mutableListOf<Long>()
            val originals = mutableMapOf<Long, Long>()
            val delivered = mutableListOf<Long>()
            val submitDelays = mutableListOf<Long>()
            val sink = MotionFrameSink(VideoSink { frame ->
                submissions += clock.now
                originals[frame.timestampNs]?.let { arrival ->
                    delivered += frame.timestampNs
                    submitDelays += clock.now - arrival
                }
            }, { backend }, clock, sourceFps = 60, initialTargetFps = target,
                suspendOnPerformance = false, adaptiveCadence = true)
            // Five warm-up frames and ten seconds of motion. Wall time and
            // media timestamps are intentionally not the same clock.
            repeat(605) { i ->
                val pts = i * 1_000_000_000L / 60
                val arrival = start + pts + jitterUs[i % jitterUs.size] * 1000L
                clock.advance(arrival - clock.now)
                val stamp = if (mediaClock) start + pts / 1_000_000L * 1_000_000L else arrival
                originals[stamp] = arrival
                backend.signature = 32 + i % 2 * 10
                backend.costNs = if (i % 7 == 0) 5_500_000L else 1_700_000L
                push(sink, if (mediaClock) stamp else 0)
                clock.flush()
            }
            clock.advance(20_000_000L)
            assertEquals(originals.keys.toList(), delivered)
            assertEquals((target - 60) * 10L, sink.snapshot().generated)
            val gaps = submissions.drop(12).zipWithNext { a, b -> (b - a) / 1e6 }
            val period = 1000.0 / target
            val rms = kotlin.math.sqrt(gaps.map { (it - period) * (it - period) }.average())
            assertTrue("target=$target media=$mediaClock RMS=$rms", rms < 1.55)
            assertTrue(gaps.all { it >= period / 2 })
            assertTrue(submitDelays.all { it in 0..14_000_000L })
            assertTrue(submitDelays.average() < 10_000_000.0)
            sink.observePresentation(submissions.size.toLong(), 12_000)
            clock.flush()
            val sample = sink.sample(target.toFloat())
            assertTrue(sample.originalSubmitP95Ms!! in 1.0..14.0)
            assertEquals(0L, sample.missed)
            assertEquals(0, sample.workloadReductions)
            assertTrue(backend.buffers.all { it.refs == 0 })
            sink.close()
            clock.flush()
        }
    }

    @Test fun displayLimitDoesNotShrinkTimelyMovingPairsAboveTheSoftBudget() {
        for (target in listOf(90, 120)) {
            val clock = Clock()
            val backend = Backend(clock).apply {
                costNs = if (target == 90) 8_000_000L else 6_000_000L
                onReduce = { fail("All pairs are on time"); false }
            }
            val sink = MotionFrameSink(VideoSink {}, { backend }, clock, sourceFps = 60,
                initialTargetFps = target, suspendOnPerformance = false, adaptiveCadence = true)
            repeat(125) { i ->
                backend.signature = 32 + i % 2 * 10
                push(sink, clock.now)
                clock.advance(16_666_667L)
            }
            assertEquals(2L * (target - 60), sink.snapshot().generated)
            assertEquals(0L, sink.sample(target.toFloat()).missed)
            sink.close()
            clock.flush()
        }
    }

    @Test fun displayLimitRestoresQualityOnlyAfterSustainedCleanPresentation() {
        val clock = Clock()
        var recoveries = 0
        val backend = object : Backend(clock) {
            override fun restoreWorkload(): Boolean { recoveries++; return true }
        }.apply {
            costNs = 12_000_000L
            onReduce = { costNs = 1_000_000L; true }
        }
        var draws = 0L
        val sink = MotionFrameSink(VideoSink { draws++ }, { backend }, clock, sourceFps = 60,
            initialTargetFps = 120, suspendOnPerformance = false, adaptiveCadence = true)
        var second = 0L
        fun present(allow: Boolean) {
            repeat(60) { i ->
                backend.signature = 40 + i % 2 * 10
                push(sink, clock.now)
                clock.advance(16_666_667L)
            }
            sink.observePresentation(draws, ++second * 1000, allowRecovery = allow)
            clock.flush()
        }
        repeat(15) { present(false) }
        assertEquals(1, sink.sample(120f).workloadReductions)
        repeat(11) { present(true) }
        assertEquals(0, recoveries)
        present(false)
        repeat(11) { present(true) }
        assertEquals(0, recoveries)
        present(true)
        assertEquals(1, recoveries)
        repeat(14) { present(true) }
        assertEquals(1, recoveries)
        assertEquals(1, sink.sample(120f).workloadRecoveries)
        assertTrue(sink.acceptingGeneration)
        sink.close()
        clock.flush()
    }

    @Test fun displayRateOnlyGeneratesTheRequiredMidpointsAndKeepsEveryOriginal() {
        for (rate in listOf(72, 75, 90, 100, 120)) {
            val clock = Clock()
            val backend = Backend(clock).apply { costNs = 2_000_000L }
            val output = mutableListOf<Long>()
            val times = mutableListOf<Long>()
            val sink = MotionFrameSink(VideoSink { output += it.timestampNs; times += clock.now },
                { backend }, clock, sourceFps = 60, initialTargetFps = rate)
            val originals = mutableListOf<Long>()
            // Five warm-up frames, then exactly two seconds of qualified pairs.
            repeat(125) { index ->
                backend.signature = 32 + index % 2 * 12
                originals += clock.now
                val input = push(sink, clock.now)
                clock.advance(16_666_667L)
                assertEquals(0, input.refs)
            }
            assertEquals(2 * (rate - 60), backend.buffers.size)
            assertEquals(5 + 2 * rate, output.size)
            assertTrue(output.containsAll(originals))
            assertTrue(output.zipWithNext().all { (a,b) -> a < b })
            if (rate == 90) assertTrue(times.takeLast(90).zipWithNext().all { (a,b) -> b-a in 10_000_000L..12_000_000L })
            sink.close()
            clock.flush()
            assertTrue(backend.buffers.all { it.refs == 0 })
        }
    }

    @Test fun displayRateWaitsForAndroidAndStopsWorkAtSixtyWithoutLosingAnOriginal() {
        val clock = Clock()
        val backend = Backend(clock)
        val outputs = mutableListOf<Long>()
        val sink = MotionFrameSink(VideoSink { outputs += it.timestampNs }, { backend }, clock,
            sourceFps = 60, initialTargetFps = 60)
        val originals = mutableListOf<Long>()
        fun feed(count: Int) {
            repeat(count) {
                backend.signature = 32 + originals.size % 2 * 12
                originals += clock.now
                push(sink, clock.now)
                clock.advance(16_666_667L)
            }
        }
        feed(15)
        assertEquals(0, backend.prepared)
        assertEquals(FrameGenerationPhase.WAITING_DISPLAY, sink.snapshot().phase)
        sink.updateDisplayTarget(90)
        feed(65)
        assertEquals(30L, sink.snapshot().generated)
        sink.updateDisplayTarget(60)
        feed(30)
        assertEquals(65, backend.prepared)
        assertEquals(FrameGenerationPhase.WAITING_DISPLAY, sink.snapshot().phase)
        sink.updateDisplayTarget(120)
        feed(65)
        assertEquals(90L, sink.snapshot().generated)
        assertTrue(outputs.containsAll(originals))
        sink.close()
        clock.flush()
    }

    @Test fun displayLimitFollowsVariableInputOnEitherClockAndKeepsEveryOriginal() {
        for (arrival in listOf(false, true)) for (rate in listOf(40, 45, 50, 55, 59, 60)) {
            for (target in listOf(90, 120)) {
                val clock = Clock()
                val backend = Backend(clock).apply { costNs = 2_000_000L }
                val output = mutableListOf<Long>()
                val originals = mutableListOf<Long>()
                val sink = MotionFrameSink(VideoSink { output += it.timestampNs }, { backend }, clock,
                    sourceFps = 60, initialTargetFps = target, suspendOnPerformance = false, adaptiveCadence = true)
                repeat(5 + 2 * rate) { i ->
                    backend.signature = 30 + i % 2 * 12
                    originals += clock.now
                    val buffer = push(sink, if (arrival) 0L else clock.now)
                    clock.advance(1_000_000_000L / rate)
                    assertEquals(0, buffer.refs)
                }
                assertEquals("arrival=$arrival input=$rate target=$target",
                    2L * minOf(rate, target - rate), sink.snapshot().generated)
                assertTrue(output.containsAll(originals))
                assertTrue(output.zipWithNext().all { (a, b) -> a < b })
                sink.close()
                clock.flush()
                assertTrue(backend.buffers.all { it.refs == 0 })
            }
        }
    }

    @Test fun displayBudgetIncludesUnevenArrivalsButOnlyGeneratesOnSafePairs() {
        val intervals = listOf(28L, 6L, 16L, 16L, 17L, 17L)
        val clock = Clock()
        val backend = Backend(clock)
        val output = mutableListOf<Long>()
        val originals = mutableListOf<Long>()
        val sink = MotionFrameSink(VideoSink { output += it.timestampNs }, { backend }, clock,
            sourceFps = 60, initialTargetFps = 90, suspendOnPerformance = false, adaptiveCadence = true)
        fun feed(ms: Long): Long {
            val count = sink.snapshot().generated
            clock.advance(ms * 1_000_000L)
            backend.signature = if (backend.signature == 32) 44 else 32
            originals += clock.now
            push(sink, -1L)
            clock.flush()
            return sink.snapshot().generated - count
        }
        repeat(5) { feed(17) }
        repeat(20) {
            for (ms in intervals) {
                val extras = feed(ms)
                if (ms !in 10..27) assertEquals(0L, extras)
            }
        }
        clock.advance(20_000_000L)
        assertEquals(60L, sink.snapshot().generated)
        assertTrue(output.containsAll(originals))
        assertTrue(output.zipWithNext().all { (before, after) -> before < after })
        sink.close()
        clock.flush()
    }

    @Test fun displayLimitSkipsOnlyUnsafePairsWhenAnOtherwiseMovingStreamStutters() {
        for (arrival in listOf(false, true)) {
            val clock = Clock()
            val backend = Backend(clock)
            val output = mutableListOf<Long>()
            val sink = MotionFrameSink(VideoSink { output += it.timestampNs }, { backend }, clock,
                sourceFps = 60, initialTargetFps = 120, suspendOnPerformance = false, adaptiveCadence = true)
            val intervalsMs = listOf(17, 12, 22, 14, 19, 18, 21, 15)
            val originals = mutableListOf<Long>()
            fun feed(deltaMs: Int, moving: Boolean = true, cut: Boolean = false): Long {
                val before = sink.snapshot().generated
                clock.advance(deltaMs * 1_000_000L)
                if (moving) backend.signature = if (cut) 180 else if (backend.signature == 32) 44 else 32
                originals += clock.now
                push(sink, if (arrival) -1L else clock.now)
                clock.flush()
                return sink.snapshot().generated - before
            }
            repeat(165) { i ->
                val duplicate = i % 5 == 0
                val generated = feed(intervalsMs[i % intervalsMs.size], !duplicate)
                if (duplicate) assertEquals(0L, generated)
            }
            assertTrue(sink.snapshot().generated >= 120)
            assertEquals(0L, feed(34))
            assertEquals(1L, feed(17))
            assertEquals(0L, feed(7))
            assertEquals(1L, feed(18))
            assertEquals(0L, feed(17, cut = true))
            assertEquals(0L, feed(17))
            repeat(8) { feed(17) }
            assertEquals(0L, feed(70))
            repeat(4) { assertEquals(0L, feed(17)) }
            assertEquals(1L, feed(17))
            clock.advance(20_000_000L)
            assertTrue(output.containsAll(originals))
            assertTrue(output.zipWithNext().all { (a, b) -> a < b })
            sink.close()
            clock.flush()
        }
    }

    @Test fun adaptiveDetectorAcceptsSlowPansButRejectsNoiseRepeatsAndThirtyFps() {
        val cadence = ContentFrameCadence(60, adaptive = true)
        val signature = ByteArray(576)
        var timestamp = 1_000_000_000L
        fun exercise(step: Long, motion: (Int) -> Unit): Int {
            cadence.reset()
            signature.fill(32)
            return (0..100).count {
                motion(it)
                timestamp += step
                cadence.observe(timestamp, signature).action == ContentFrameCadence.Action.INTERPOLATE
            }
        }
        assertEquals(96, exercise(20_000_000L) { signature.fill((32 + it % 2 * 6).toByte(), 0, 72) })
        assertEquals(0, exercise(16_666_667L) { signature.fill((32 + it % 2).toByte()) })
        assertEquals(0, exercise(16_666_667L) { signature.fill((32 + it % 2 * 9).toByte(), 0, 8) })
        assertEquals(0, exercise(16_666_667L) { signature.fill((32 + it / 2 % 2 * 12).toByte()) })
        assertEquals(0, exercise(33_333_333L) { signature.fill((32 + it % 2 * 12).toByte()) })
        assertEquals(0, exercise(16_666_667L) { signature.fill((32 + it % 2 * 80).toByte()) })
        assertEquals(0, exercise(16_666_667L) {})
    }

    @Test fun moderateThermalPressureKeepsGeneratingAndSeverePausesUntilRecovery() {
        val mode = ExperimentalFrameGeneration.AUTO_60_TO_DISPLAY
        val clock = Clock()
        val backend = Backend(clock)
        val sink = MotionFrameSink(VideoSink {}, { backend }, clock, sourceFps = 60,
            initialTargetFps = 120, suspendOnPerformance = false, adaptiveCadence = true)
        var index = 0
        fun runAt(status: Int): Long {
            val target = GenerationTarget.select(mode, 120f, true, false, status)
            sink.updateDisplayTarget(target.fps, target.pause ?: FrameGenerationPhase.WAITING_DISPLAY)
            val before = sink.snapshot().generated
            repeat(65) {
                backend.signature = 30 + index++ % 2 * 12
                push(sink, clock.now)
                clock.advance(16_666_667L)
            }
            assertTrue(sink.acceptingGeneration)
            return sink.snapshot().generated - before
        }
        assertEquals(60L, runAt(PowerManager.THERMAL_STATUS_NONE))
        assertEquals(30L, runAt(PowerManager.THERMAL_STATUS_MODERATE))
        assertEquals(FrameGenerationPhase.ACTIVE, sink.snapshot().phase)
        val previousWork = backend.prepared
        for (status in PowerManager.THERMAL_STATUS_SEVERE..PowerManager.THERMAL_STATUS_SHUTDOWN) {
            assertEquals(0L, runAt(status))
            assertEquals(FrameGenerationPhase.THERMAL, sink.snapshot().phase)
            assertEquals(previousWork, backend.prepared)
        }
        assertEquals(30L, runAt(PowerManager.THERMAL_STATUS_MODERATE))
        assertEquals(60L, runAt(PowerManager.THERMAL_STATUS_LIGHT))
        sink.close()
        clock.flush()
    }

    @Test fun nominalSixtyTracksThePanelWithoutSynthesizingAcrossGaps() {
        for (rate in 59..61) for (arrival in listOf(false, true)) {
            val clock = Clock()
            val backend = Backend(clock)
            val seen = mutableListOf<Long>()
            val sink = MotionFrameSink(VideoSink { seen += it.timestampNs }, { backend }, clock,
                sourceFps = 60, initialTargetFps = 90)
            val originals = mutableListOf<Long>()
            fun feed(interval: Long) {
                backend.signature = 32 + originals.size % 2 * 12
                originals += clock.now
                push(sink, if (arrival) 0 else clock.now)
                clock.advance(interval)
            }
            val interval = 1_000_000_000L / rate
            repeat(5 + rate * 2) { feed(interval) }
            assertEquals(2L * (90 - rate), sink.snapshot().generated)
            assertEquals(185, seen.size)
            assertTrue(seen.containsAll(originals))
            assertTrue(seen.zipWithNext().all { (a, b) -> a < b })
            feed(48_000_000L)
            val beforeGap = sink.snapshot().generated
            repeat(4) { feed(interval) }
            assertEquals(beforeGap, sink.snapshot().generated)
            repeat(35) { feed(if (it % 2 == 0) 9_000_000L else 24_333_333L) }
            assertEquals(beforeGap, sink.snapshot().generated)
            repeat(35) { feed(20_000_000L) }
            assertEquals(beforeGap, sink.snapshot().generated)
            sink.close()
            clock.flush()
        }
    }

    @Test fun initialThermalPauseTracksPowerAndRestartsWithFreshHistoryForBothSourceRates() {
        for (mode in listOf(ExperimentalFrameGeneration.AUTO_30_TO_60,
            ExperimentalFrameGeneration.AUTO_60_TO_DISPLAY, ExperimentalFrameGeneration.TRIAL_60_TO_120)) {
            val clock = Clock()
            val backend = Backend(clock)
            val fps = mode.sourceFps
            val hz = if (mode == ExperimentalFrameGeneration.TRIAL_60_TO_120) 120f else 90f
            val initial = GenerationTarget.select(mode, hz, true, false, PowerManager.THERMAL_STATUS_SEVERE)
            val sink = MotionFrameSink(VideoSink {}, { backend }, clock, sourceFps = fps,
                initialTargetFps = initial.fps, initialPause = checkNotNull(initial.pause))
            fun feed(count: Int) = repeat(count) {
                backend.signature = 32 + it % 2 * 12
                push(sink, clock.now)
                clock.advance(1_000_000_000L / fps)
            }
            feed(10)
            push(sink, 0)
            clock.advance(35_000_000L)
            assertEquals(FrameGenerationPhase.THERMAL, sink.snapshot().phase)
            assertEquals(0, backend.prepared)
            sink.updateDisplayTarget(fps, FrameGenerationPhase.POWER_SAVE)
            feed(10)
            assertEquals(FrameGenerationPhase.POWER_SAVE, sink.snapshot().phase)
            assertEquals(0, backend.prepared)
            val recovered = GenerationTarget.select(mode, hz, true, false, null)
            sink.updateDisplayTarget(recovered.fps)
            feed(4)
            assertEquals(if (fps == 60) FrameGenerationPhase.WAITING_60 else FrameGenerationPhase.WAITING,
                sink.snapshot().phase)
            feed(32)
            assertTrue(sink.snapshot().generated > 0)
            val generated = sink.snapshot().generated
            sink.updateDisplayTarget(fps, FrameGenerationPhase.THERMAL)
            feed(20)
            sink.updateDisplayTarget(recovered.fps)
            feed(4)
            assertEquals(generated, sink.snapshot().generated)
            sink.close()
            clock.flush()
        }
    }

    @Test fun highRateQueuesOnlyScheduledPairsAndRejectsStagedCutsAndRepeats() {
        val clock = Clock()
        val scheduled = mutableListOf<Long>()
        val backend = object : Backend(clock) {
            override fun prepareExpectedPair(frame: VideoFrame): ByteArray {
                scheduled += frame.timestampNs
                return prepare(frame)
            }
        }
        val output = mutableListOf<Long>()
        val originals = mutableListOf<Long>()
        val sink = MotionFrameSink(VideoSink { output += it.timestampNs }, { backend }, clock,
            sourceFps = 60, initialTargetFps = 90, suspendOnPerformance = false, adaptiveCadence = true)
        fun pushLevel(level: Int) {
            backend.signature = level
            originals += clock.now
            push(sink, clock.now)
            clock.advance(16_666_667L)
        }
        repeat(65) { pushLevel(40 + it % 2 * 10) }
        assertEquals(30L, sink.snapshot().generated)
        assertEquals(30, scheduled.size)
        assertEquals(originals.filterIndexed { i, _ -> i >= 6 && i % 2 == 0 }, scheduled)
        pushLevel(50)
        pushLevel(50) // Scheduled, but identical to the last frame.
        assertEquals(originals.last(), scheduled.last())
        assertEquals(30L, sink.snapshot().generated)
        pushLevel(40) // The repeat did not consume the available presentation slot.
        assertEquals(31L, sink.snapshot().generated)
        pushLevel(50)
        pushLevel(190) // Scheduled, but a cut.
        assertEquals(originals.last(), scheduled.last())
        assertEquals(31L, sink.snapshot().generated)
        assertTrue(output.containsAll(originals))
        assertEquals(0, backend.leases)
        sink.close()
        clock.flush()
    }

    @Test fun repeatedMissesReduceWorkAndKeepEveryRealFrameAtNinetyAndSeventyFive() {
        for (target in listOf(90, 75)) {
            val clock = Clock()
            val backend = object : Backend(clock) {
                var attempts = 0
                var elapsed = 16_000_000L
                override fun interpolate(timestampNs: Long): MotionFrameResult {
                    attempts++
                    if (attempts == 1) return MotionFrameResult.Unavailable
                    clock.now += elapsed
                    return super.interpolate(timestampNs)
                }
            }
            var reductions = 0
            backend.onReduce = {
                if (++reductions == 2) backend.elapsed = 3_000_000L
                reductions <= 2
            }
            val originals = mutableListOf<Long>()
            val output = mutableListOf<Long>()
            val sink = MotionFrameSink(VideoSink { output += it.timestampNs }, { backend }, clock,
                sourceFps = 60, initialTargetFps = target, suspendOnPerformance = false, adaptiveCadence = true)
            repeat(140) { i ->
                backend.signature = 40 + i % 2 * 10
                originals += clock.now
                push(sink, clock.now)
                clock.advance(16_666_667L)
            }
            val sample = sink.sample(90f)
            assertEquals(2, sample.workloadReductions)
            assertEquals(8L, sample.missed)
            assertEquals(7L, sample.late)
            assertEquals(1L, sample.unavailable)
            assertEquals(0L, sample.lateDuringPrepare)
            assertTrue(sample.generated >= 22)
            assertTrue(output.containsAll(originals))
            assertTrue(output.zipWithNext().all { (a,b) -> a < b })
            assertTrue(backend.buffers.all { it.refs == 0 })
            sink.close()
            clock.flush()
        }
    }

    @Test fun exhaustedPreparationBudgetSkipsTheHandoffWithoutExtendingTheDeadline() {
        val clock = Clock()
        val backend = Backend(clock).apply { costNs = 13_000_000L }
        val originals = mutableListOf<Long>()
        val output = mutableListOf<Long>()
        val sink = MotionFrameSink(VideoSink { output += it.timestampNs }, { backend }, clock,
            sourceFps = 60, initialTargetFps = 75, suspendOnPerformance = false, adaptiveCadence = true)
        repeat(45) { i ->
            backend.signature = 40 + i % 2 * 10
            originals += clock.now
            push(sink, clock.now)
            clock.advance(16_666_667L)
        }
        val sample = sink.sample(90f)
        assertEquals(10L, sample.lateDuringPrepare)
        assertEquals(sample.late, sample.lateDuringPrepare)
        assertEquals(0L, sample.unavailable)
        assertTrue(backend.buffers.isEmpty())
        assertEquals(originals, output)
        sink.close()
        clock.flush()
    }

    @Test fun displayLimitSurvivesSlowWarmupAndRecoversAfterTemperatureAndPowerLimits() {
        val mode = com.xcloud.tclnative.settings.ExperimentalFrameGeneration.AUTO_60_TO_DISPLAY
        assertFalse(mode.suspendOnPerformance)
        assertTrue(com.xcloud.tclnative.settings.ExperimentalFrameGeneration.TRIAL_60_TO_120.suspendOnPerformance)
        val clock = Clock()
        val backend = Backend(clock).apply { costNs = 8_500_000L }
        var reductions = 0
        backend.onReduce = { ++reductions == 1 }
        val seen = mutableListOf<Long>()
        val originals = mutableListOf<Long>()
        val sink = MotionFrameSink(VideoSink { seen += it.timestampNs }, { backend }, clock,
            sourceFps = mode.sourceFps, initialTargetFps = mode.targetFps(90f),
            suspendOnPerformance = mode.suspendOnPerformance, adaptiveCadence = true)
        fun feed(count: Int, moving: Boolean) {
            repeat(count) {
                if (moving) backend.signature = 32 + originals.size % 2 * 12
                originals += clock.now
                push(sink, -1_000L)
                clock.advance(16_666_667L)
            }
        }
        feed(98, false)
        assertTrue(sink.acceptingGeneration)
        assertEquals(0L, sink.snapshot().generated)
        assertEquals(1, sink.sample(90f).workloadReductions)
        feed(60, true)
        assertTrue(sink.snapshot().generated >= 27)
        val generated = sink.snapshot().generated
        val probes = backend.prepared
        for (pause in listOf(FrameGenerationPhase.THERMAL, FrameGenerationPhase.POWER_SAVE)) {
            sink.updateDisplayTarget(60, pause)
            feed(12, true)
            assertEquals(pause, sink.sample(90f).phase)
            assertEquals(probes, backend.prepared)
        }
        sink.updateDisplayTarget(90)
        feed(65, true)
        assertEquals(generated + 30, sink.snapshot().generated)
        assertTrue(seen.containsAll(originals))
        assertTrue(seen.zipWithNext().all { (a, b) -> b > a })
        sink.close()
        clock.flush()
    }

    @Test fun lockedThirtyRecoversCompensatedEarlyCallbacksWithoutLosingOriginals() {
        val clock = Clock()
        val backend = NativeBackend(clock).apply { costNs = 6_000_000L }
        val seen = mutableListOf<Long>()
        val originals = mutableListOf<Long>()
        val sink = MotionFrameSink(VideoSink { seen += it.timestampNs }, { backend }, clock)
        repeat(120) { i ->
            originals += clock.now
            push(sink, -1_000L)
            val interval = when (i % 5) { 2 -> 48_000_000L; 3 -> 18_666_666L; else -> 33_333_333L }
            clock.advance(interval)
        }
        assertEquals(114L, sink.snapshot().generated)
        assertEquals(0L, sink.sample(60f).timingSkips)
        assertTrue(seen.containsAll(originals))
        assertTrue(seen.zipWithNext().all { (a, b) -> b > a })
        sink.close()
        clock.flush()
    }

    @Test fun pacedNativeThirtyBalancesTheGapAfterGpuWork() {
        val clock = Clock()
        val backend = NativeBackend(clock).apply { costNs = 4_000_000L }
        val times = mutableListOf<Long>()
        val sink = MotionFrameSink(VideoSink { times += clock.now }, { backend }, clock)
        repeat(96) {
            push(sink, -1_000L)
            clock.advance(33_333_333L)
        }
        assertEquals(90L, sink.snapshot().generated)
        assertTrue(times.takeLast(180).zipWithNext().all { (a,b) -> b-a in 16_000_000L..17_000_000L })
        sink.close()
        clock.flush()
    }

    @Test fun displayLimitToleratesCallbackJitterButNeverInterpolatesDuplicates() {
        val clock = Clock()
        val backend = Backend(clock)
        val sink = MotionFrameSink(VideoSink {}, { backend }, clock, sourceFps = 60, initialTargetFps = 90)
        repeat(125) { i ->
            backend.signature = 32 + i % 2 * 12
            push(sink, -1_000L)
            clock.advance(if (i % 2 == 0) 12_000_000L else 21_333_333L)
        }
        assertEquals(60L, sink.snapshot().generated)
        repeat(60) {
            push(sink, -1_000L)
            clock.advance(16_666_667L)
        }
        assertEquals(60L, sink.snapshot().generated)
        sink.close()
        clock.flush()
    }

    @Test fun mildSustainedPressureStepsDownWithoutSuspendingGeneration() {
        val clock = Clock()
        val backend = NativeBackend(clock)
        var attempts = 0
        backend.onReduce = { ++attempts == 1 }
        val sink = MotionFrameSink(VideoSink {}, { backend }, clock)
        repeat(10) {
            push(sink, clock.now)
            clock.advance(33_333_333L)
        }
        sink.observePresentation(0L, 1000L)
        clock.flush()
        repeat(7) { second ->
            repeat(30) {
                push(sink, clock.now)
                clock.advance(33_333_333L)
            }
            sink.observePresentation((second + 1) * 54L, (second + 2) * 1000L)
            clock.flush()
        }
        assertTrue(attempts >= 2)
        assertTrue(sink.acceptingGeneration)
        assertTrue(sink.diagnostics().contains("workload reductions=1"))
        sink.close()
        clock.flush()
    }

    @Test fun highRefreshTrialOnlyInterpolatesDistinctSixtyFpsFrames() {
        val clock = Clock()
        val backend = Backend(clock)
        val seen = mutableListOf<Long>()
        val sink = MotionFrameSink(VideoSink { seen += it.timestampNs }, { backend }, clock, sourceFps = 60)
        assertEquals(FrameGenerationPhase.WAITING_60, sink.snapshot().phase)
        val interval = 16_666_667L
        val first = 1_000_000_000L
        repeat(24) { index ->
            backend.signature = 30 + index / 2 * 5
            push(sink, first + index * interval)
            clock.flush()
            clock.advance(interval)
        }
        assertEquals(0L, sink.snapshot().generated)
        repeat(120) { index ->
            backend.signature = 30 + index % 2 * 12
            val buffer = push(sink, first + (index + 24) * interval)
            clock.flush()
            clock.advance(interval)
            assertEquals(0, buffer.refs)
        }
        assertEquals(144 + 115, seen.size)
        assertTrue(seen.zipWithNext().all { (a, b) -> a < b })
        assertTrue(seen.contains(first + 100 * interval - interval / 2))
        assertTrue(seen.contains(first + 100 * interval))
        sink.close()
        clock.flush()
    }

    @Test fun aLateHighRefreshFrameKeepsTheRealFrameWithoutWaitingForTheMidpoint() {
        val clock = Clock()
        val backend = Backend(clock)
        val seen = mutableListOf<Long>()
        val sink = MotionFrameSink(VideoSink { seen += it.timestampNs }, { backend }, clock, sourceFps = 60)
        val timestamps = (0 until 10).map { 1_000_000_000L + it * 16_666_667L }
        backend.costNs = 8_000_000L
        timestamps.forEachIndexed { index, timestamp ->
            backend.signature = 32 + index % 2 * 10
            push(sink, timestamp)
            clock.flush()
            clock.advance(8_666_667L)
        }
        assertEquals(timestamps, seen)
        assertEquals(0L, sink.snapshot().generated)
        assertEquals(FrameGenerationPhase.LATE, sink.snapshot().phase)
        sink.close()
        clock.flush()
    }
    @Test fun effectiveStatusAndRatesCountSubmissionsAndDrawsSeparatelyAndClearStaleRates() {
        val clock=Clock();val backend=Backend(clock);var draws=0L
        val sink=MotionFrameSink(VideoSink { draws++ },{backend},clock)
        assertEquals(FrameGenerationPhase.WAITING,sink.snapshot().phase)
        sink.observePresentation(draws,1000);clock.flush()
        repeat(30) { i -> backend.signature=20+i*4;push(sink,1_000_000_000L+i*33_333_333L);clock.flush();clock.advance(33_333_333L) }
        sink.observePresentation(draws,2000);clock.flush()
        val active=sink.snapshot()
        assertEquals(FrameGenerationPhase.ACTIVE,active.phase);assertTrue(active.generated>0)
        assertTrue(active.submittedPerSecond!!>45);assertEquals(draws.toDouble(),active.drawsPerSecond!!,0.0)
        sink.setEnabled(false,FrameGenerationPhase.COMPARISON);clock.flush()
        assertEquals(FrameGenerationPhase.COMPARISON,sink.snapshot().phase)
        sink.observePresentation(draws,6000);clock.flush()
        assertNull(sink.snapshot().drawsPerSecond)
        sink.close();clock.flush()
    }
    @Test fun movingNativeThirtyFpsProducesOrderedMidpointsWithOneBoundedOriginalWait(){
        val clock=Clock();val backend=Backend(clock);val seen=mutableListOf<Long>();val buffers=mutableListOf<Buffer>()
        val sink=MotionFrameSink(VideoSink {seen+=it.timestampNs},{backend},clock)
        repeat(30){i->backend.signature=20+i*4;buffers+=push(sink,1_000_000_000L+i*33_333_333L);clock.flush();clock.advance(33_333_333L)}
        assertTrue(seen.zipWithNext().all {(a,b)->b>a});assertTrue(seen.size>45)
        assertTrue(sink.diagnostics().contains("generated=25"));assertTrue(buffers.all {it.refs==0})
        sink.close();clock.flush();assertEquals(1,clock.closes);assertEquals(1,backend.closes)
        assertTrue(backend.buffers.all {it.refs==0})
    }
    @Test fun missingWebRtcRenderTimesUseArrivalAndGenerateOrderedMidpointsAtThirtyFps() {
        val clock = Clock()
        val backend = Backend(clock)
        val seen = mutableListOf<Long>()
        val originals = mutableListOf<Long>()
        val buffers = mutableListOf<Buffer>()
        val sink = MotionFrameSink(VideoSink { seen += it.timestampNs }, { backend }, clock)

        repeat(30) { index ->
            backend.signature = 32 + index % 2 * 12
            originals += clock.now
            // The pinned Android WebRTC bridge can expose -1 microsecond in nanoseconds.
            buffers += push(sink, -1_000L)
            clock.flush()
            clock.advance(if (index % 2 == 0) 32_800_000L else 33_900_000L)
        }

        assertEquals(25, backend.buffers.size)
        assertEquals(55, seen.size)
        assertTrue(seen.containsAll(originals))
        assertTrue(seen.zipWithNext().all { (before, after) -> before < after })
        assertTrue(sink.diagnostics().contains("arrival-timed frames=30"))
        sink.close()
        clock.flush()
        assertTrue((buffers + backend.buffers).all { it.refs == 0 })
    }

    @Test fun arrivalTimingInterpolatesStableThirtyFpsWithUnevenDelivery() {
        val clock = Clock()
        val backend = Backend(clock)
        val seen = mutableListOf<Long>()
        val originals = mutableListOf<Long>()
        val sink = MotionFrameSink(VideoSink { seen += it.timestampNs }, { backend }, clock)

        repeat(30) { index ->
            backend.signature = 32 + index % 2 * 12
            originals += clock.now
            push(sink, -1_000L)
            clock.flush()
            clock.advance(if (index % 2 == 0) 27_000_000L else 39_600_000L)
        }

        assertTrue(sink.snapshot().generated >= 20)
        assertTrue(seen.containsAll(originals))
        assertTrue(seen.zipWithNext().all { (before, after) -> before < after })
        sink.close()
        clock.flush()
    }

    @Test fun nativeThirtyKeepsMotionThroughArrivalJitterAndStopsForRealSixtyFps() {
        val clock = Clock()
        val backend = NativeBackend(clock).apply { costNs = 13_500_000L }
        val seen = mutableListOf<Long>()
        val originals = mutableListOf<Long>()
        val buffers = mutableListOf<Buffer>()
        val sink = MotionFrameSink(VideoSink { seen += it.timestampNs }, { backend }, clock)
        val intervals = listOf(33L, 25L, 39L, 22L, 47L)
        var arrival = clock.now

        repeat(120) { index ->
            clock.advance(arrival - clock.now)
            originals += arrival
            buffers += push(sink, -1_000L)
            clock.flush()
            arrival += intervals[index % intervals.size] * 1_000_000L
        }
        clock.advance(arrival - clock.now)
        val synthetic = sink.snapshot().generated
        assertTrue("Generated only $synthetic frames with jitter", synthetic >= 110L)
        assertTrue(sink.diagnostics().contains("synthesis misses=0"))

        backend.costNs = 0L
        repeat(24) { index ->
            originals += clock.now
            backend.signature = if (index % 2 == 0) 30 else 42
            buffers += push(sink, -1_000L)
            clock.flush()
            clock.advance(16_666_667L)
        }
        // The first 60 fps callback can follow a 30 fps-sized gap; the following short gaps
        // pass originals and clear the old classification.
        assertTrue(sink.snapshot().generated in synthetic..(synthetic + 1))
        assertTrue(seen.containsAll(originals))
        assertTrue(seen.zipWithNext().all { (before, after) -> before < after })
        sink.close()
        clock.flush()
        assertTrue((buffers + backend.buffers).all { it.refs == 0 })
    }

    @Test fun moderateBudgetOverrunRetriesWithSmallerTexturesAndKeepsEveryOriginal() {
        val clock = Clock()
        val backend = Backend(clock)
        var reductions = 0
        backend.costNs = 8_020_000L
        backend.onReduce = {
            reductions++
            backend.costNs = 3_000_000L
            true
        }
        val timestamps = (0 until 80).map { 1_000_000_000L + it * 33_333_333L }
        val seen = mutableListOf<Long>()
        val sink = MotionFrameSink(VideoSink { seen += it.timestampNs }, { backend }, clock)
        timestamps.forEachIndexed { index, timestamp ->
            clock.advance(timestamp - clock.now)
            // The original budget is exceeded even before motion resumes.
            backend.signature = if (index < 40) 32 else 32 + index % 2 * 12
            push(sink, timestamp)
            clock.flush()
        }
        clock.advance(33_333_333L)

        assertEquals(1, reductions)
        assertTrue(sink.snapshot().generated > 20)
        assertTrue(sink.diagnostics().contains("enabled=true"))
        assertTrue(sink.diagnostics().contains("workload reductions=1"))
        assertTrue(seen.containsAll(timestamps))
        assertTrue(seen.zipWithNext().all { (before, after) -> before < after })
        sink.close()
        clock.flush()
    }

    @Test fun reducedMotionQualityPreservesAspectAndFitsSmallAndPortraitFrames() {
        assertEquals(VideoViewport(1920, 1080), MotionQuality.FULL.workingSize(1920, 1080))
        assertEquals(VideoViewport(1280, 720), MotionQuality.HD.workingSize(1920, 1080))
        assertEquals(VideoViewport(720, 1280), MotionQuality.HD.workingSize(1080, 1920))
        assertEquals(VideoViewport(960, 540), MotionQuality.COMPACT.workingSize(1920, 1080))
        assertEquals(VideoViewport(480, 320), MotionQuality.COMPACT.workingSize(480, 320))
        assertEquals(VideoViewport(32, 18), MotionQuality.COMPACT.flow)
    }

    @Test fun arrivalTimingStillPassesThroughDistinctSixtyFpsContent() {
        val clock = Clock()
        val backend = Backend(clock)
        val originals = mutableListOf<Long>()
        val seen = mutableListOf<Long>()
        val sink = MotionFrameSink(VideoSink { seen += it.timestampNs }, { backend }, clock)

        repeat(120) { index ->
            backend.signature = 32 + index % 2 * 12
            originals += clock.now
            push(sink, 0L)
            clock.flush()
            clock.advance(16_666_667L)
        }

        assertEquals(originals, seen)
        assertEquals(0L, sink.snapshot().generated)
        assertTrue(backend.prepared < originals.size)
        sink.close()
        clock.flush()
    }

    @Test fun nativeThirtyAvoidsReadbackAndKeepsTimelyIntermediatesAboveTheSoftBudget() {
        val clock = Clock()
        val backend = NativeBackend(clock).apply { costNs = 9_000_000L }
        val originals = mutableListOf<Long>()
        val seen = mutableListOf<Long>()
        val sink = MotionFrameSink(VideoSink { seen += it.timestampNs }, { backend }, clock)
        val step = 33_333_333L
        var next = clock.now

        repeat(60) {
            clock.advance(next - clock.now)
            originals += next
            push(sink, -1_000L)
            clock.flush()
            next += step
        }
        clock.advance(next - clock.now)

        assertEquals(55, backend.gpuFrames)
        assertEquals(0, backend.prepared)
        assertEquals(54L, sink.snapshot().generated)
        assertTrue(seen.containsAll(originals))
        assertTrue(seen.zipWithNext().all { (a, b) -> a < b })
        assertTrue(sink.acceptingGeneration)
        sink.close()
        clock.flush()
    }

    @Test fun nativeThirtySuspendsAfterRepeatedMissedDeadlinesAndKeepsTheOriginals() {
        val clock = Clock()
        val backend = NativeBackend(clock).apply { costNs = 18_000_000L }
        val originals = mutableListOf<Long>()
        val seen = mutableListOf<Long>()
        val sink = MotionFrameSink(VideoSink { seen += it.timestampNs }, { backend }, clock)
        val step = 33_333_333L
        var next = clock.now

        repeat(62) {
            clock.advance(next - clock.now)
            originals += next
            push(sink, next)
            clock.flush()
            next += step
        }

        assertEquals(originals, seen)
        assertEquals(0L, sink.snapshot().generated)
        assertEquals(FrameGenerationPhase.PROTECTED, sink.snapshot().phase)
        assertTrue(sink.diagnostics().contains("repeated synthesis deadline misses"))
        assertEquals(0, backend.prepared)
        sink.close()
        clock.flush()
    }

    @Test fun nativeThirtyExitsImmediatelyWhenDistinctSixtyFpsReturns() {
        val clock = Clock()
        val backend = NativeBackend(clock)
        val seen = mutableListOf<Long>()
        val sink = MotionFrameSink(VideoSink { seen += it.timestampNs }, { backend }, clock)
        repeat(25) {
            push(sink, clock.now)
            clock.flush()
            clock.advance(33_333_333L)
        }
        val generatedBefore = sink.snapshot().generated
        val originals = (0 until 60).map { clock.now + it * 16_666_667L }
        originals.forEachIndexed { index, timestamp ->
            backend.signature = if (index % 2 == 0) 32 else 64
            push(sink, timestamp)
            clock.flush()
            clock.advance(16_666_667L)
        }

        // The first frame can still be in the previous timing window. The very next
        // 60 fps frame leaves the GPU-only path and the former history is discarded.
        assertEquals(generatedBefore + 1, sink.snapshot().generated)
        assertEquals(originals, seen.takeLast(originals.size))
        sink.close()
        clock.flush()
    }

    @Test fun trialKeepsTryingAfterMissedDeadlinesAndRendererPressure() {
        val clock = Clock()
        val backend = NativeBackend(clock).apply { costNs = 18_000_000L }
        val originals = mutableListOf<Long>()
        val seen = mutableListOf<Long>()
        val sink = MotionFrameSink(VideoSink { seen += it.timestampNs }, { backend }, clock, suspendOnPerformance = false)
        val step = 33_333_333L
        var next = clock.now
        fun feed(count: Int) {
            repeat(count) {
                clock.advance(next - clock.now)
                originals += next
                push(sink, next)
                clock.flush()
                next += step
            }
            clock.advance(next - clock.now)
        }
        feed(64)
        assertEquals(originals, seen)
        assertEquals(0L, sink.snapshot().generated)
        assertEquals(FrameGenerationPhase.LATE, sink.snapshot().phase)
        assertTrue(sink.acceptingGeneration)

        backend.costNs = 2_000_000L
        sink.observePresentation(0, 1000)
        clock.flush()
        repeat(3) { second ->
            feed(30)
            sink.observePresentation(30L * (second + 1), 2000L + second * 1000L)
            clock.flush()
        }
        assertTrue(sink.snapshot().generated > 0)
        assertTrue(sink.acceptingGeneration)
        assertTrue(sink.diagnostics().contains("performance suspension=false"))
        assertTrue(seen.containsAll(originals))
        assertTrue(seen.zipWithNext().all { (before, after) -> before < after })
        sink.close()
        clock.flush()
    }

    @Test fun weakDrawingCadenceOfOriginalFramesAloneDoesNotSuspendGeneration() {
        val clock = Clock()
        val backend = NativeBackend(clock)
        val sink = MotionFrameSink(VideoSink {}, { backend }, clock)
        sink.observePresentation(0, 1000)
        clock.flush()
        repeat(3) { second ->
            repeat(60) { index ->
                backend.signature = 32 + index % 2 * 24
                push(sink, clock.now)
                clock.flush()
                clock.advance(16_666_667L)
            }
            sink.observePresentation(40L * (second + 1), 2000L + second * 1000L)
            clock.flush()
        }
        assertEquals(0L, sink.snapshot().generated)
        assertTrue(sink.acceptingGeneration)
        sink.close()
        clock.flush()
    }

    @Test fun rendererPressureReducesThirtyFpsWorkBeforeSuspending() {
        val clock = Clock()
        var reductions = 0
        val backend = NativeBackend(clock).apply {
            onReduce = {
                if (reductions == 0) { reductions++; reset(); true } else false
            }
        }
        val originals = mutableListOf<Long>()
        val seen = mutableListOf<Long>()
        val sink = MotionFrameSink(VideoSink { seen += it.timestampNs }, { backend }, clock)
        sink.observePresentation(0, 1000)
        clock.flush()
        repeat(6) { second ->
            repeat(30) {
                originals += clock.now
                push(sink, clock.now)
                clock.flush()
                clock.advance(33_333_333L)
            }
            sink.observePresentation(30L * (second + 1), 2000L + second * 1000L, foreground = second >= 2)
            clock.flush()
            if (second == 1) assertEquals(0, reductions)
            if (second == 3) {
                assertEquals(1, reductions)
                assertTrue(sink.acceptingGeneration)
            }
        }
        assertEquals(1, reductions)
        assertEquals(FrameGenerationPhase.PROTECTED, sink.snapshot().phase)
        sink.setEnabled(false, FrameGenerationPhase.PROTECTED, "Android power saving enabled")
        clock.flush()
        assertTrue(sink.diagnostics().contains("renderer cadence budget exceeded; generation stopped"))
        assertTrue(seen.containsAll(originals))
        assertTrue(seen.zipWithNext().all { (before, after) -> before < after })
        sink.close()
        clock.flush()
    }

    @Test fun fullRateContentKeepsEveryOriginalAndProbesOnlyShortWindows() {
        val clock = Clock()
        val backend = Backend(clock)
        val seen = mutableListOf<Long>()
        val sink = MotionFrameSink(VideoSink { seen += it.timestampNs }, { backend }, clock)
        val timestamps = (0 until 240).map { 1_000_000_000L + it * 16_666_667L }
        timestamps.forEachIndexed { index, timestamp ->
            backend.signature = if (index % 2 == 0) 32 else 64
            val buffer = push(sink, timestamp)
            clock.flush()
            assertEquals(0, buffer.refs)
            clock.advance(16_666_667L)
        }

        assertEquals(timestamps, seen)
        assertEquals(52, backend.prepared)
        assertTrue(backend.buffers.isEmpty())
        assertTrue(sink.diagnostics().contains("signature probes=52 bypassed=188"))
        sink.close()
        clock.flush()
        assertEquals(1, clock.closes)
    }

    @Test fun aDropToNativeThirtyFpsRestartsProbingOnTheVeryNextFrame() {
        val clock = Clock()
        val backend = Backend(clock)
        val sink = MotionFrameSink(VideoSink {}, { backend }, clock)
        var timestamp = 1_000_000_000L
        repeat(24) { index ->
            backend.signature = if (index % 2 == 0) 32 else 64
            push(sink, timestamp)
            clock.flush()
            clock.advance(16_666_667L)
            timestamp += 16_666_667L
        }
        assertEquals(13, backend.prepared)

        timestamp += 16_666_666L
        clock.advance(16_666_666L)
        repeat(12) { index ->
            backend.signature = 44 + index * 4
            push(sink, timestamp)
            clock.flush()
            if (index == 0) assertEquals(14, backend.prepared)
            clock.advance(33_333_333L)
            timestamp += 33_333_333L
        }

        assertTrue(sink.snapshot().generated > 0)
        sink.close()
        clock.flush()
    }

    @Test fun periodicProbeRediscoversDuplicatedThirtyFpsAtSixtyFpsDelivery() {
        val clock = Clock()
        val backend = Backend(clock)
        val seen = mutableListOf<Long>()
        val sink = MotionFrameSink(VideoSink { seen += it.timestampNs }, { backend }, clock)
        repeat(110) { index ->
            backend.signature = if (index < 24) {
                if (index % 2 == 0) 32 else 64
            } else {
                32 + ((index - 24) / 2 % 20) * 4
            }
            push(sink, 1_000_000_000L + index * 16_666_667L)
            clock.flush()
            clock.advance(16_666_667L)
            if (index < 60) assertEquals(0L, sink.snapshot().generated)
        }

        assertTrue(sink.snapshot().generated > 0)
        assertTrue(seen.zipWithNext().all { (before, after) -> before < after })
        sink.close()
        clock.flush()
    }
    @Test fun duplicatedSixtyHzNeedsConfirmedAlternationAndKeepsTheFirstContentSample(){
        val probe=ContentFrameCadence();val decisions=(0 until 50).map {i->probe.observe(1_000_000_000L+i*16_666_667L,ByteArray(16){(20+i/2*4).toByte()})}
        assertTrue(decisions.take(12).none {it.action==ContentFrameCadence.Action.DUPLICATE})
        assertTrue(decisions.count {it.action==ContentFrameCadence.Action.INTERPOLATE}>12)
        val cut=probe.observe(2_000_000_000L,ByteArray(16){240.toByte()});assertEquals(ContentFrameCadence.Action.RESET,cut.action)
        assertFalse(probe.duplicateCadence)
        val noisy=ContentFrameCadence()
        repeat(100){i->assertNotEquals(ContentFrameCadence.Action.INTERPOLATE,noisy.observe(1_000_000_000L+i*16_666_667L,ByteArray(16){(100+i%2).toByte()}).action)}
    }
    @Test fun replacementAndCloseReleaseEveryInputWithoutAllocatingGpuForIneligibleDevices(){
        val clock=Clock();var opens=0;var real=0
        val sink=MotionFrameSink(VideoSink {real++},{opens++;Backend(clock)},clock,eligible=false)
        val first=push(sink,1);val second=push(sink,2)
        assertEquals(0,first.refs);assertEquals(1,second.refs);clock.flush();assertEquals(1,real);assertEquals(0,second.refs)
        val third=push(sink,3);sink.close();sink.close();clock.flush()
        assertEquals(0,third.refs);assertEquals(0,opens);assertEquals(1,clock.closes)
    }
    @Test fun eglFailureAndExcessProcessingCostFallBackToRealFramesInsteadOfEndingTheGame(){
        for(fails in listOf(true,false)){
            val clock=Clock();val backend=Backend(clock).apply {fail=fails;costNs=if(fails)0 else 12_000_000L}
            var opens=0;var received=0
            val sink=MotionFrameSink(VideoSink {received++},{opens++;backend},clock)
            val all=mutableListOf<Buffer>()
            repeat(60){i->backend.signature=20+i%20*4;all+=push(sink,1_000_000_000L+i*33_333_333L);clock.flush();clock.advance(33_333_333L)}
            assertEquals(1,opens);assertTrue(received>=60);assertTrue(sink.diagnostics().contains("enabled=false"));assertTrue(all.all {it.refs==0})
            sink.close();clock.flush();assertEquals(1,backend.closes);assertEquals(1,clock.closes)
        }
    }
    @Test fun shutdownWaitsForRetainedOutputTexturesAndNeverReusesALeasedBuffer(){
        val clock=Clock();val backend=Backend(clock);val retained=mutableListOf<VideoFrame>()
        val sink=MotionFrameSink(VideoSink {f->if(f.timestampNs%33_333_333L!=1_000_000_000L%33_333_333L){f.retain();retained+=f}},{backend},clock)
        repeat(10){i->backend.signature=20+i*4;push(sink,1_000_000_000L+i*33_333_333L);clock.flush();clock.advance(33_333_333L)}
        assertEquals(2,retained.size);assertEquals(2,backend.leases)
        sink.close();clock.flush();assertEquals(0,clock.closes)
        retained.forEach {it.release()};assertEquals(0,backend.leases);assertEquals(1,clock.closes)
    }
    @Test fun switchingTimingSourcesClearsHistoryAndPreservesEveryOriginalFrame() {
        val clock = Clock()
        val backend = Backend(clock)
        val seen = mutableListOf<Long>()
        val expected = mutableListOf<Long>()
        val sink = MotionFrameSink(VideoSink { seen += it.timestampNs }, { backend }, clock)

        for (timestamp in listOf(1_000_000_000L, 1_033_333_333L, 10L, 0L, -1_000L, 33_333_343L)) {
            expected += if (timestamp > 0) timestamp else clock.now
            push(sink, timestamp)
            clock.flush()
            clock.advance(33_333_333L)
        }

        assertEquals(expected, seen)
        assertEquals(2, backend.resets)
        assertEquals(0L, sink.snapshot().generated)
        sink.close()
        clock.flush()
        assertEquals(1, clock.closes)
    }
}
