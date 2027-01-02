package com.xcloud.tclnative

import android.os.PowerManager
import com.xcloud.tclnative.renderer.*
import com.xcloud.tclnative.settings.ExperimentalFrameGeneration
import org.junit.Assert.*
import org.junit.Test
import org.webrtc.VideoFrame
import org.webrtc.VideoSink

class MotionFrameSinkTest {
    @Test fun memoryPressureFlushesAHeldOriginalAndRetiresInterpolationExactlyOnce() {
        val clock = Clock()
        val backend = Backend(clock)
        val output = mutableListOf<Long>()
        val sink = MotionFrameSink(VideoSink { output += it.timestampNs }, { backend }, clock)
        val originals = mutableListOf<Long>()
        val buffers = mutableListOf<Buffer>()
        repeat(30) { index ->
            backend.signature = 20 + index * 4
            originals += clock.now
            buffers += push(sink, clock.now)
            clock.flush()
            if (index < 29) clock.advance(33_333_333L)
        }
        assertTrue(output.last() < originals.last())
        val generated = sink.snapshot().generated
        assertTrue(generated > 0)
        repeat(2) { sink.setEnabled(false, FrameGenerationPhase.MEMORY, "memory pressure") }
        clock.flush()
        assertEquals(originals.last(), output.last())
        sink.updatePerformanceProtection(false)
        sink.updateDisplayTarget(60, null)
        repeat(30) {
            clock.advance(33_333_333L)
            originals += clock.now
            buffers += push(sink, clock.now)
            clock.flush()
        }
        assertEquals(FrameGenerationPhase.MEMORY, sink.snapshot().phase)
        assertEquals(sink.activeSourceFps, sink.targetFps)
        assertEquals(generated, sink.snapshot().generated)
        assertEquals(originals, output.filter { it in originals })
        assertTrue(output.zipWithNext().all { (a,b) -> a < b })
        assertEquals(1, backend.closes)
        sink.close()
        clock.flush()
        assertEquals(1, backend.closes)
        assertTrue((buffers + backend.buffers).all { it.refs == 0 })
    }

    @Test fun exhaustedPreparationNeverStartsAnotherSynthesisAtAnySourceRate() {
        for (fps in listOf(30, 60)) for (automatic in listOf(false, true)) {
            val clock = Clock()
            val backend = if (fps == 30) NativeBackend(clock) else Backend(clock)
            val originals = mutableListOf<Long>()
            val output = mutableListOf<Long>()
            val sink = MotionFrameSink(VideoSink { output += it.timestampNs }, { backend }, clock,
                sourceFps = if (automatic) 60 else fps, detectSource = automatic)
            val period = 1_000_000_000L / fps
            backend.costNs = period / 2 - 500_000L // Inside the existing 1 ms handoff margin.
            repeat(24) {
                backend.signature = 30 + it % 2 * 16
                originals += clock.now
                push(sink, clock.now)
                clock.advance(period)
            }
            val sample = sink.sample(120f)
            assertEquals(originals, output)
            assertTrue("fps=$fps auto=$automatic prepared late but synthesized", backend.buffers.isEmpty())
            assertTrue(sample.missed > 0)
            assertEquals(sample.missed, sample.lateDuringPrepare)
            assertEquals(0L, sample.unavailable)
            backend.costNs = 0
            val requalify = automatic && fps == 60
            if (requalify) assertTrue(sample.overloadSkips!! > 0)
            // Adaptive 60 has hit its 12-miss cooldown. It needs a new reference
            // and five intervals. No intermediate may bridge the pause.
            repeat(if (requalify) 6 else 1) {
                assertEquals(0L, sink.snapshot().generated)
                backend.signature = 30 + it % 2 * 16
                push(sink, clock.now)
                clock.advance(period)
            }
            assertEquals(1L, sink.snapshot().generated)
            sink.close()
            clock.flush()
        }
    }

    @Test fun anOverrunStopsSpeculativeGpuDrawsUntilOnePairMeetsItsDeadline() {
        val clock = Clock()
        var speculative = 0
        val backend = object : Backend(clock) {
            override fun prepareExpectedPair(frame: VideoFrame): ByteArray {
                speculative++
                return prepare(frame)
            }
        }
        val sink = MotionFrameSink(VideoSink {}, { backend }, clock,
            sourceFps = 60, initialTargetFps = 120, adaptiveCadence = true)
        var i = 0
        fun feed(frames: Int, cost: Long) {
            backend.costNs = cost
            repeat(frames) {
                backend.signature = 35 + i++ % 2 * 10
                push(sink, clock.now)
                clock.advance(16_666_667L)
            }
        }
        feed(12, 1_000_000L)
        val warm = speculative
        assertTrue(warm > 0)
        feed(5, 8_000_000L)
        assertEquals(warm + 1, speculative)
        assertEquals(5L, sink.sample(120f).lateDuringPrepare)
        feed(2, 1_000_000L)
        assertEquals(warm + 2, speculative)
        assertEquals(19L, sink.sample(120f).originals)
        assertEquals(9L, sink.snapshot().generated)
        sink.close()
        clock.flush()
    }

    @Test fun earlyCutOrFailureDoesNotEraseTheOriginalBehindAMidpoint() {
        for (failure in listOf(false, true)) {
            val clock = Clock()
            val backend = Backend(clock)
            val output = mutableListOf<Long>()
            val sink = MotionFrameSink(VideoSink { output += it.timestampNs }, { backend }, clock)
            repeat(12) {
                backend.signature = 40 + it % 2 * 20
                push(sink, clock.now)
                clock.advance(33_333_333L)
            }
            val before = clock.now
            backend.signature = 40
            val original = push(sink, before)
            clock.advance(12_000_000L)
            assertEquals(1, original.refs)
            backend.signature = 230
            backend.fail = failure
            val cut = push(sink, clock.now)
            clock.flush()
            assertEquals(listOf(before, clock.now), output.takeLast(2))
            assertTrue(output.zipWithNext().all { (a, b) -> a < b })
            assertEquals(0, original.refs + cut.refs + backend.leases)
            sink.close()
            clock.flush()
        }
    }

    @Test fun aQueuedSuccessorTakesPriorityBeforeAndAfterSynthesis() {
        for (duringSynthesis in listOf(false, true)) {
            val clock = Clock()
            val output = mutableListOf<Long>()
            lateinit var sink: MotionFrameSink
            var queued: Buffer? = null
            var next = 0L
            val backend = object : Backend(clock) {
                fun queueNext() {
                    if (next == 0L || queued != null) return
                    signature = 40
                    queued = push(sink, next)
                }
                override fun prepare(frame: VideoFrame): ByteArray {
                    val data = super.prepare(frame)
                    if (!duringSynthesis) queueNext()
                    return data
                }
                override fun interpolate(timestampNs: Long): MotionFrameResult {
                    if (duringSynthesis) queueNext()
                    return super.interpolate(timestampNs)
                }
            }
            sink = MotionFrameSink(VideoSink { output += it.timestampNs }, { backend }, clock,
                sourceFps = 60, adaptiveCadence = true)
            repeat(12) {
                backend.signature = 40 + it % 2 * 20
                push(sink, clock.now)
                clock.advance(16_666_667L)
            }
            val before = output.size
            val allocated = backend.buffers.size
            next = clock.now + 16_666_667L
            backend.signature = 40
            val original = push(sink, clock.now)
            clock.flush()
            clock.advance(20_000_000L)
            assertEquals(listOf(clock.now - 20_000_000L, next), output.drop(before))
            assertEquals(allocated + (if (duringSynthesis) 1 else 0), backend.buffers.size)
            assertEquals(0, original.refs + queued!!.refs + backend.leases)
            val sample = sink.sample(120f)
            assertEquals(14L, sample.inputFrames)
            assertEquals(14L, sample.originals)
            assertEquals(1L, sample.backlogSkips)
            assertEquals(if (duringSynthesis) 1L else 0L, sample.backlogDiscards)
            assertEquals(0L, sample.missed)
            sink.close()
            clock.flush()
        }
    }

    @Test fun originalAndQueueTimesUseTheSameFrameAtThirtyAndSixty() {
        for (fps in listOf(30, 60)) {
            val clock = Clock()
            val backend = Backend(clock).apply { costNs = 1_000_000L }
            val sink = MotionFrameSink(VideoSink {}, { backend }, clock, sourceFps = fps)
            val period = 1_000_000_000L / fps
            repeat(100) {
                val arrival = clock.now
                backend.signature = 20 + it % 2 * 10
                push(sink, arrival)
                clock.now += 2_000_000L
                clock.advance(period - 2_000_000L)
            }
            sink.observePresentation(0L, 1000)
            clock.flush()
            val sample = sink.sample(120f)
            assertEquals(2.0, sample.queueP95Ms!!, .001)
            assertEquals(if (fps == 30) 17.0 else 11.0, sample.originalSubmitP95Ms!!, .001)
            sink.observePresentation(0L, 2000)
            clock.flush()
            assertNull(sink.sample(120f).queueP95Ms)
            assertNull(sink.sample(120f).originalSubmitP95Ms)
            sink.close()
            clock.flush()
        }
    }

    @Test fun aChangeOfContentRateInvalidatesPreviousDelayReadings() {
        val clock = Clock()
        val backend = NativeBackend(clock)
        val sink = MotionFrameSink(VideoSink {}, { backend }, clock, sourceFps = 60, detectSource = true)
        repeat(40) { push(sink, clock.now); clock.advance(33_333_333L) }
        sink.observePresentation(0L, 1000)
        clock.flush()
        assertEquals(30, sink.activeSourceFps)
        assertNotNull(sink.sample(120f).originalSubmitP95Ms)
        repeat(20) {
            backend.signature = 20 + it % 2 * 10
            push(sink, clock.now)
            clock.advance(16_666_667L)
        }
        assertEquals(60, sink.activeSourceFps)
        assertNull(sink.sample(120f).queueP95Ms)
        assertNull(sink.sample(120f).originalSubmitP95Ms)
        sink.close()
        clock.flush()
    }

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
        var drawNs = 0L
        override fun interpolate(timestampNs: Long): MotionFrameResult {
            clock.now += drawNs
            return if (still) MotionFrameResult.PreserveOriginal else super.interpolate(timestampNs)
        }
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

    @Test fun autoFollowsThirtySixtyAndThirtyInsideSixtyWithoutExtraReadbacks() {
        for (hz in listOf(60,90,120)) {
            val clock=Clock()
            val backend=Backend(clock)
            val seen=mutableListOf<Long>()
            val sink=MotionFrameSink(VideoSink {seen+=it.timestampNs},{backend},clock,sourceFps=60,
                initialTargetFps=hz,initialPause=null,detectSource=true)
            fun play(count:Int, period:Long, repeated:Boolean=false): Long {
                val before=sink.snapshot().generated
                repeat(count) { i ->
                    backend.signature=20+(if (repeated) i/2 else i)%2*12
                    push(sink,clock.now)
                    clock.advance(period)
                }
                return sink.snapshot().generated-before
            }
            assertTrue(play(40,33_333_333L) in 30L..35L)
            assertEquals(30,sink.activeSourceFps)
            assertEquals(60,sink.targetFps)
            // The first interval after play() is still a full 33 ms. Measure from the next timestamp.
            play(1,16_666_667L)
            val high=play(90,16_666_667L)
            assertEquals(60,sink.activeSourceFps)
            assertEquals(hz,sink.targetFps)
            assertTrue("hz=$hz generated=$high",high in when(hz) {60->0L..0L;90->39L..45L;else->80L..89L})
            assertTrue(play(160,16_666_667L,true)>35)
            assertEquals(30,sink.activeSourceFps)
            assertEquals(60,sink.targetFps)
            assertTrue(backend.prepared<=40+1+90+160)
            assertTrue(seen.zipWithNext().all {it.first<it.second})
            val previous=backend.prepared
            sink.updateDisplayTarget(60, FrameGenerationPhase.POWER_SAVE)
            assertEquals(0L,play(30,33_333_333L))
            assertEquals(previous, backend.prepared)
            sink.updateDisplayTarget(hz,null)
            assertTrue(play(30,33_333_333L)>20)
            sink.close();clock.flush()
        }
    }

    @Test fun automaticNativeThirtyUsesGpuHistoryAndCanChangeRate() {
        val clock=Clock()
        val backend=NativeBackend(clock)
        val sink=MotionFrameSink(VideoSink {},{backend},clock,sourceFps=60,initialTargetFps=120,detectSource=true)
        repeat(50) {push(sink,clock.now);clock.advance(33_333_333L)}
        assertTrue(backend.gpuFrames>=44)
        assertTrue(backend.prepared<=6)
        assertEquals(30,sink.activeSourceFps)
        val before=sink.snapshot().generated
        repeat(60) {backend.signature=20+it%2*12;push(sink,clock.now);clock.advance(16_666_667L)}
        assertEquals(60,sink.activeSourceFps)
        assertTrue(sink.snapshot().generated-before>=50)
        sink.close();clock.flush()
    }

    @Test fun customMultiplierAndDisplayAreBothCeilings() {
        for (rate in listOf(30,60)) {
            val clock=Clock()
            val backend=Backend(clock)
            val sink=MotionFrameSink(VideoSink {},{backend},clock,sourceFps=rate,adaptiveCadence=rate==60,
                multiplier=com.xcloud.tclnative.settings.GenerationMultiplier.X150)
            repeat(106) {backend.signature=20+it%2*12;push(sink,clock.now);clock.advance(1_000_000_000L/rate)}
            assertEquals(rate*3/2,sink.targetFps)
            assertTrue(sink.snapshot().generated in 49L..51L)
            sink.close();clock.flush()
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

    @Test fun thermalSavingsAtLowExtraRatesKeepTheSameOriginalsAndMidpoints() {
        for (hz in listOf(68,75,90,120)) {
            fun run(hot: Boolean, arrivalClock: Boolean): Pair<List<Pair<Long,Long>>,Int> {
                val clock = Clock()
                val output = mutableListOf<Pair<Long,Long>>()
                val backend = object : Backend(clock) {
                    var previous = 0L
                    var current = 0L
                    override fun prepare(frame: VideoFrame): ByteArray {
                        previous = current
                        current = frame.timestampNs
                        return super.prepare(frame)
                    }
                    override fun reset() { current = 0; super.reset() }
                    override fun interpolate(timestampNs: Long): MotionFrameResult {
                        assertEquals(16_666_667L,current - previous)
                        return super.interpolate(timestampNs)
                    }
                }
                val sink = MotionFrameSink(VideoSink { output += it.timestampNs to clock.now },
                    { backend },clock,sourceFps=60,initialTargetFps=hz,adaptiveCadence=true,detectSource=true)
                sink.updateThermalBudget(if (hot) PowerManager.THERMAL_STATUS_MODERATE else 0,true,0)
                val inputs = mutableListOf<Long>()
                repeat(600) {
                    inputs += clock.now
                    backend.signature = 44 + it%2*10
                    push(sink,if (arrivalClock) 0L else clock.now)
                    clock.advance(16_666_667L)
                }
                sink.close()
                clock.flush()
                assertTrue(output.map { it.first }.containsAll(inputs))
                assertTrue(output.zipWithNext().all { it.first.first < it.second.first })
                assertEquals(0,backend.leases)
                return output to backend.prepared
            }
            for (arrival in listOf(true,false)) {
                val (base, full) = run(false,arrival)
                val (hot, reduced) = run(true,arrival)
                assertEquals(base,hot)
                assertEquals(600,full)
                when(hz) {
                    68 -> assertTrue(reduced <= 380)
                    75 -> assertTrue(reduced <= 460)
                    else -> assertEquals(full,reduced)
                }
            }
        }
    }

    @Test fun skippedThermalCopyAlwaysRequiresANewReferenceAndCannotBridgeAStall() {
        val cadence = ContentFrameCadence(60,adaptive=true,detectSource=true)
        val step = 16_666_667L
        fun observe(n: Int) = cadence.observe(n*step,byteArrayOf((40 + n%2*14).toByte()))
        repeat(10) { observe(it) }
        assertTrue(cadence.steadyMotion)
        cadence.omitUnpaired(10*step)
        assertEquals(ContentFrameCadence.Action.PRIME,observe(11).action)
        assertEquals(ContentFrameCadence.Action.INTERPOLATE,observe(12).action)
        cadence.omitUnpaired(13*step)
        assertEquals(ContentFrameCadence.Action.RESET,observe(17).action)
        assertFalse(cadence.steadyMotion)
        repeat(10) { observe(18 + it) }
        cadence.omitUnpaired(28*step)
        cadence.reset()
        assertEquals(ContentFrameCadence.Action.RESET,observe(29).action)
    }

    @Test fun queuedNativePairsReadOnceAndOnlySubmitAcceptedMotion() {
        val gate = NativeSceneGate()
        var reads = 0
        var draws = 0
        repeat(300) { index ->
            val moving = index in 100..179 || index == 260
            val accepted = gate.evaluate(true, { reads++; moving }, {
                assertEquals(index + 1, reads)
                draws++
            })
            assertEquals(moving, accepted)
        }
        assertEquals(300, reads)
        assertEquals(81, draws)
        assertEquals(219L, gate.avoided)
        // A lost handoff returns to the synchronous policy.
        var rendered = false
        assertTrue(gate.evaluate(false, { rendered }, { rendered = true }))
    }

    @Test fun aGapInThermalReadingsCannotProveEitherHeatingOrCooling() {
        val budget = MotionThermalBudget()
        val light = PowerManager.THERMAL_STATUS_LIGHT
        val normal = PowerManager.THERMAL_STATUS_NONE
        assertFalse(budget.observe(light,true,0))
        assertFalse(budget.observe(light,true,60_000))
        assertTrue(budget.observe(light,true,63_000))
        assertTrue(budget.observe(normal,true,64_000))
        assertTrue(budget.observe(normal,true,95_000))
        assertTrue(budget.observe(normal,true,100_000))
        assertTrue(budget.observe(normal,true,104_000))
        assertFalse(budget.observe(normal,true,107_000))
    }

    @Test fun sustainedOverloadSpacesRetriesAndOneSuccessfulPairClearsThePenalty() {
        for (hz in listOf(75,90,120)) {
            val clock = Clock()
            var slow = true
            var attempts = 0
            val backend = object: Backend(clock) {
                override fun interpolate(timestampNs: Long): MotionFrameResult {
                    attempts++
                    if (slow) clock.now += 14_000_000L
                    return super.interpolate(timestampNs)
                }
            }
            val input = mutableListOf<Long>()
            val output = mutableListOf<Long>()
            val sink = MotionFrameSink(VideoSink { output += it.timestampNs }, { backend }, clock,
                sourceFps=60,initialTargetFps=hz,adaptiveCadence=true,suspendOnPerformance=false)
            val start = clock.now
            fun send() {
                val pts = start + input.size * 16_666_667L
                clock.advance(pts-clock.now)
                backend.signature = 40 + input.size%2*12
                input += pts
                push(sink,pts)
                clock.flush()
            }
            repeat(600) { send() }
            assertEquals(input,output)
            // At lower targets it takes more originals to probe two midpoints.
            val maxAttempts = when (hz) { 75 -> 66; 90 -> 80; else -> 90 }
            val minSkips = when (hz) { 75 -> 200L; 90 -> 250L; else -> 290L }
            val skippedInputs = sink.sample(hz.toFloat()).overloadSkips!!
            assertTrue("rate=$hz attempts=$attempts", attempts in 50..maxAttempts)
            assertTrue("rate=$hz skipped=$skippedInputs", skippedInputs >= minSkips)
            slow = false
            repeat(48) { send() }
            assertTrue(sink.snapshot().generated > 0)
            val previous = attempts
            slow = true
            val skipped = sink.sample(hz.toFloat()).overloadSkips!!
            while (attempts-previous < 12 && input.size < 730) send()
            assertEquals(12, attempts-previous)
            assertEquals(skipped, sink.sample(hz.toFloat()).overloadSkips)
            send()
            assertEquals(skipped + 1, sink.sample(hz.toFloat()).overloadSkips)
            clock.advance(20_000_000L)
            assertTrue(output.containsAll(input))
            assertTrue(output.zipWithNext().all { it.first < it.second })
            assertEquals(0,backend.leases)
            sink.close()
            clock.flush()
        }
    }

    @Test fun nativeMaskKeepsEveryDecisionWithOneReadAndNoExtraDrawsOnMovingPairs() {
        for (sequence in listOf(List(300) { false }, List(300) { true },
                List(300) { it in 50..99 || it == 115 || it in 260..299 })) {
            val gate = NativeSceneGate()
            var reads = 0
            var draws = 0
            var rejected = 0
            for (motion in sequence) {
                val calls = StringBuilder()
                val result = gate.evaluate(
                    read = { reads++; calls.append('R'); motion },
                    draw = { draws++; calls.append('D') })
                assertEquals(motion, result)
                assertEquals(when {
                    rejected < 8 -> "DR"
                    motion -> "RD"
                    else -> "R"
                }, calls.toString())
                rejected = if (motion) 0 else rejected + 1
            }
            assertEquals(300, reads)
            assertEquals(300L - draws, gate.avoided)
            assertEquals(when {
                sequence.none { it } -> 8
                sequence.all { it } -> 300
                else -> 115
            }, draws)
        }
    }

    @Test fun resettingMotionHistoryAlsoResetsTheEarlyGate() {
        val gate = NativeSceneGate()
        repeat(10) { gate.evaluate({ false }, {}) }
        assertEquals(2L, gate.avoided)
        gate.reset()
        var drawn = false
        assertFalse(gate.evaluate({ assertTrue(drawn); false }, { drawn = true }))
        assertEquals(2L, gate.avoided)
    }

    @Test fun reusedSignatureStorageCannotLeakAcrossResetsSizeChangesOrEmptyInput() {
        val cadence = ContentFrameCadence(60)
        val signature = ByteArray(576) { 8 }
        repeat(4) { cycle ->
            cadence.reset()
            val input = if (cycle == 2) ByteArray(0) else signature.copyOf(if (cycle == 1) 144 else 576)
            assertEquals(ContentFrameCadence.Action.RESET, cadence.observe(100, input).action)
            input.fill(12)
            val next = cadence.observe(16_666_767, input)
            if (input.isEmpty()) assertEquals(ContentFrameCadence.Action.RESET, next.action)
            else assertEquals(4.0, next.difference, 0.0)
        }
    }

    @Test fun longPausesTrimOnceAndResumeWithoutLosingOriginalsOrChangingTheTarget() {
        for (pause in listOf(FrameGenerationPhase.THERMAL, FrameGenerationPhase.POWER_SAVE,
                FrameGenerationPhase.WAITING_DISPLAY)) {
            val clock = Clock()
            var trims = 0
            val backend = object : Backend(clock) {
                override fun trimIdleTextures() { trims++ }
            }
            val seen = mutableListOf<Long>()
            val originals = mutableListOf<Long>()
            val sink = MotionFrameSink(VideoSink { seen += it.timestampNs }, { backend }, clock,
                sourceFps = 60, initialTargetFps = 120, adaptiveCadence = true)
            fun feed(count: Int) = repeat(count) {
                backend.signature = 15 + (originals.size % 2) * 10
                originals += clock.now
                push(sink, clock.now)
                clock.advance(16_666_667L)
            }
            fun observe() {
                sink.observePresentation(seen.size.toLong(), clock.now / 1_000_000)
                clock.flush()
            }
            feed(30)
            val initial = sink.snapshot().generated
            assertTrue(initial > 0)
            sink.updateDisplayTarget(60, pause)
            feed(240)
            observe()
            assertEquals(0, trims)
            sink.updateDisplayTarget(120)
            feed(30)
            observe()
            assertEquals(0, trims)
            val generated = sink.snapshot().generated
            val prepared = backend.prepared
            sink.updateDisplayTarget(60, pause)
            repeat(8) { feed(60); observe() }
            assertEquals(1, trims)
            assertEquals(prepared, backend.prepared)
            assertEquals(generated, sink.snapshot().generated)
            sink.updateDisplayTarget(120)
            feed(60)
            assertTrue(sink.snapshot().generated > generated)
            assertEquals(120, sink.targetFps)
            assertEquals(0, sink.sample(120f).workloadReductions)
            assertTrue(seen.containsAll(originals))
            assertTrue(seen.zipWithNext().all { (a, b) -> a < b })
            sink.close()
            clock.flush()
            assertEquals(1, backend.closes)
        }
    }

    @Test fun pausedGenerationStillWaitsForBothLeasedOutputsOnShutdown() {
        val clock = Clock()
        val retained = mutableListOf<VideoFrame>()
        var trims = 0
        val backend = object : Backend(clock) {
            override fun trimIdleTextures() { trims++ }
        }
        val step = 33_333_333L
        val start = clock.now
        val sink = MotionFrameSink(VideoSink { frame ->
            if ((frame.timestampNs - start) % step != 0L) {
                frame.retain()
                retained += frame
            }
        }, { backend }, clock)
        repeat(10) { i ->
            backend.signature = 20 + i * 4
            push(sink, clock.now)
            clock.advance(step)
        }
        assertEquals(2, retained.size)
        sink.updateDisplayTarget(30, FrameGenerationPhase.THERMAL)
        clock.advance(5_000_000_000)
        sink.observePresentation(12, 6500)
        clock.flush()
        assertEquals(1, trims)
        assertEquals(2, backend.leases)
        sink.close()
        clock.flush()
        retained.first().release()
        assertEquals(0, clock.closes)
        retained.last().release()
        assertEquals(1, clock.closes)
        assertEquals(0, backend.leases)
    }

    @Test fun failureDuringIdleTrimKeepsOriginalFramesAndReleasesTheBackendOnce() {
        val clock = Clock()
        val backend = object : Backend(clock) {
            override fun trimIdleTextures(): Unit = error("driver failure")
        }
        val seen = mutableListOf<Long>()
        val sink = MotionFrameSink(VideoSink { seen += it.timestampNs }, { backend }, clock)
        push(sink, clock.now)
        clock.flush()
        sink.updateDisplayTarget(30, FrameGenerationPhase.THERMAL)
        clock.advance(6_000_000_000)
        sink.observePresentation(1, 7000)
        clock.flush()
        assertEquals(FrameGenerationPhase.ERROR, sink.snapshot().phase)
        push(sink, clock.now)
        clock.flush()
        assertEquals(2, seen.size)
        sink.close()
        clock.flush()
        assertEquals(1, backend.closes)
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
            // 13 initial inputs, 30 complete 19-frame windows, four final probes.
            assertEquals(13 + 30 * 6 + 4,backend.prepared)
            assertEquals(backend.prepared,backend.committed)
            assertTrue(sink.diagnostics().contains("idleSkips=${600-backend.prepared}"))
            assertEquals(600L - backend.prepared, sink.sample(120f).idleSkips)
            assertEquals(600L, sink.sample(120f).originals)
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
        assertEquals(7L, sink.sample(120f).overloadSkips)
        backend.costNs=1_000_000L
        repeat(65) { feed() }
        clock.advance(30_000_000L)
        assertTrue(sink.snapshot().generated >= 58)
        assertTrue(output.containsAll(originals))
        assertTrue(output.zipWithNext().all { it.first < it.second })
        assertEquals(0,backend.leases)
        sink.close();clock.flush()
    }

    @Test fun moderateCapEndsBeforeSearchRecoversAndClearsOnMissingSampleOrOptOut() {
        val budget = MotionThermalBudget()
        assertTrue(budget.observe(PowerManager.THERMAL_STATUS_MODERATE, true, 0))
        assertTrue(budget.moderate)
        assertTrue(budget.observe(PowerManager.THERMAL_STATUS_NONE, true, 100))
        assertFalse(budget.moderate)
        assertTrue(budget.observe(PowerManager.THERMAL_STATUS_SEVERE, true, 200))
        assertTrue(budget.moderate)
        assertFalse(budget.observe(null, true, 300))
        assertFalse(budget.moderate)
        assertTrue(budget.observe(PowerManager.THERMAL_STATUS_MODERATE, true, 400))
        assertFalse(budget.observe(PowerManager.THERMAL_STATUS_MODERATE, false, 500))
        assertFalse(budget.moderate)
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
        sample(12000,PowerManager.THERMAL_STATUS_NONE)
        sample(16000,PowerManager.THERMAL_STATUS_NONE)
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

    @Test fun fractionalNinetyKeepsBothHalvesOfQuantizedIntervalsWithoutBursting() {
        for (mediaClock in listOf(true, false)) {
            val clock = Clock()
            val backend = Backend(clock)
            val arrivals = mutableMapOf<Long, Long>()
            val seen = mutableListOf<Long>()
            val delays = mutableListOf<Long>()
            val extraAt = mutableListOf<Int>()
            val sink = MotionFrameSink(VideoSink { frame ->
                seen += frame.timestampNs
                arrivals[frame.timestampNs]?.let { delays += clock.now - it }
                    ?: extraAt.add(arrivals.size)
            }, { backend }, clock, sourceFps = 60, initialTargetFps = 120, adaptiveCadence = true,
                multiplier = com.xcloud.tclnative.settings.GenerationMultiplier.X150)
            val origin = clock.now
            repeat(605) { i ->
                val stamp = origin + i * 1_000_000_000L / 60
                val quantized = stamp / 1_000_000L * 1_000_000L
                clock.advance((if (mediaClock) stamp else quantized) - clock.now)
                arrivals[quantized] = clock.now
                backend.signature = 20 + i % 2 * 16
                backend.costNs = 2_000_000L
                push(sink, if (mediaClock) quantized else 0L)
                clock.flush()
            }
            clock.advance(20_000_000L)
            assertEquals(90, sink.targetFps)
            assertEquals(300, extraAt.size)
            assertTrue(extraAt.zipWithNext().all { (a, b) -> b - a == 2 })
            assertTrue(seen.zipWithNext().all { (a, b) -> b > a })
            assertEquals(arrivals.keys.toList(), seen.filter { it in arrivals })
            assertTrue(delays.all { it in 0L..14_000_000L })
            assertTrue(delays.average() < 9_000_000.0)
            sink.close()
            clock.flush()
            assertTrue(backend.buffers.all { it.refs == 0 })
        }
    }

    @Test fun arrivalClockRejectsSingleStallsAndRegularPairsAndRelearnsAfterReset() {
        val clock = MotionArrivalClock()
        val step = 1_000_000_000L / 60
        var now = 1_000_000_000L
        fun observe(offset: Long) {
            now += step
            clock.observe(now + offset, 60, 90)
            clock.submitted(2_000_000L, localClock = false)
        }
        repeat(300) { observe(if (it == 201) 5_000_000L else 0L) }
        assertFalse(clock.uneven)
        // Short and long callbacks cancel at every other source frame.
        repeat(300) { observe(if (it % 2 == 0) 3_000_000L else -3_000_000L) }
        assertFalse(clock.uneven)
        assertTrue(clock.symmetricPair)
        val jitter = longArrayOf(0, 4_000_000, -4_000_000, 0)
        repeat(120) { observe(jitter[it % 4]) }
        assertTrue(clock.uneven)
        assertFalse(clock.symmetricPair)
        clock.submitted(6_000_000L, localClock = true)
        assertFalse(clock.uneven)
        repeat(120) { observe(jitter[it % 4]) }
        assertTrue(clock.uneven)
        now += 100_000_000L
        observe(0L)
        assertFalse(clock.uneven)
        assertEquals(now, clock.predictedNs)
        repeat(120) { observe(jitter[it % 4]) }
        assertFalse(clock.uneven)
        repeat(120) { observe(jitter[it % 4]) }
        assertTrue(clock.uneven)
        repeat(12) { observe(0L) }
        assertFalse(clock.uneven)
        clock.reset()
        assertEquals(0L, clock.meanWorkNs)
        assertEquals(0L, clock.spreadNs)
    }

    @Test fun fractionalNinetyHandlesUnevenDecoderArrivalsWithoutTradingAwayOriginals() {
        checkPacedDelivery(191L, 90, 185)
    }

    @Test fun fractionalNinetyKeepsTheDecoderFromPassingJitterToTheNextPair() {
        // Fixed traces with regular media times and early/late decoder callbacks.
        // Use one bound for every trace, so an improvement in an easier sequence
        // cannot conceal a regression on another.
        for (seed in listOf(101, 110, 120, 121, 124, 127, 137, 142, 143, 152)) {
            checkPacedDelivery(1001L * seed + 4, 90, 159)
        }
    }

    @Test fun doubleRateHandlesUnevenArrivalsWithoutQueuingAnotherOriginal() {
        checkPacedDelivery(101105L, 60, 15)
        checkPacedDelivery(101105L, 120, 525)
    }

    @Test fun earlyPairsDoNotLeaveLongGapsWithEitherTimestampSource() {
        for (arrivalOnly in listOf(false, true)) {
            checkPacedDelivery(511515L, 60, 4, arrivalOnly, gaussian = true)
        }
        checkPacedDelivery(504510L, 90, 434, arrivalOnly = true)
    }

    @Test fun alternatingDecoderArrivalsShareTheShortGapWithoutDroppingOriginals() {
        checkPacedDelivery(501503L, 120, 1100, alternating = true)
        checkPacedDelivery(501503L, 90, 1000, arrivalOnly = true, alternating = true)
    }

    private fun checkPacedDelivery(
        seed: Long, target: Int, maximumOutliers: Int,
        arrivalOnly: Boolean = false, gaussian: Boolean = false, alternating: Boolean = false
    ) {
        val source = if (target == 60) 30 else 60
        val count = 30 * source
        val clock = Clock()
        val backend = if (source == 30) NativeBackend(clock) else Backend(clock)
        val origin = clock.now
        val arrivals = mutableMapOf<Long, Long>()
        val gaps = mutableListOf<Long>()
        val delays = mutableListOf<Long>()
        var previous = origin
        val sink = MotionFrameSink(VideoSink { frame ->
            gaps += clock.now - previous
            previous = clock.now
            arrivals.remove(frame.timestampNs)?.let { delays += clock.now - it }
        }, { backend }, clock, sourceFps = source, initialTargetFps = target, adaptiveCadence = true,
            multiplier = if (target == 90) com.xcloud.tclnative.settings.GenerationMultiplier.X150
                else com.xcloud.tclnative.settings.GenerationMultiplier.X200)
        val random = java.util.Random(seed)
        repeat(count) { i ->
            val pts = i * 1_000_000_000L / source
            val offset = when {
                alternating -> (2200 + random.nextInt(2000)) * (if (i % 2 == 0) 1000L else -1000L)
                gaussian -> (random.nextGaussian() * 2_600_000).toLong().coerceIn(-5_000_000L, 5_000_000L)
                i % (if (arrivalOnly) 10 else 5) == 0 -> 0L
                else -> (random.nextInt(11_000) - 5500) * 1000L
            }
            clock.advance(origin + pts + offset - clock.now)
            val stamp = if (arrivalOnly) 0L else origin + pts / 1_000_000L * 1_000_000L
            arrivals[if (arrivalOnly) clock.now else stamp] = clock.now
            backend.signature = 20 + i % 2 * 16
            backend.costNs = when {
                alternating -> (1400 + random.nextInt(2000)) * 1000L
                gaussian -> (1000 + random.nextInt(1950)) * 1000L
                else -> (800 + random.nextInt(2700)) * 1000L
            }
            push(sink, stamp)
            clock.flush()
        }
        clock.advance(50_000_000L)
        assertTrue(arrivals.isEmpty())
        assertEquals(count, delays.size)
        val maxDelay = if (source == 30) 22_000_000L else 14_000_000L
        assertTrue(delays.all { it in 0L..maxDelay })
        val p95 = delays.sorted()[count * 95 / 100]
        when (target) {
            60 -> {
                assertTrue(p95 <= 20_000_000L)
                assertEquals(894L, sink.snapshot().generated)
            }
            90 -> {
                assertTrue(p95 <= 13_000_000L)
                assertTrue(delays.average() < 8_600_000.0)
                assertEquals(if (arrivalOnly && !alternating) 867L else 897L, sink.snapshot().generated)
            }
            120 -> {
                assertTrue(p95 <= 11_200_000L)
                assertEquals(1795L, sink.snapshot().generated)
            }
        }
        // Drop 40 outputs and count gaps outside half to 1.5 display periods.
        val outliers = gaps.drop(41).count { it * 2 * target !in 1_000_000_000L..3_000_000_000L }
        assertTrue("target=$target seed=$seed gaps=$outliers", outliers <= maximumOutliers)
        sink.close()
        clock.flush()
        assertTrue(backend.buffers.all { it.refs == 0 })
    }

    @Test fun nativeThirtyAbsorbsALateMidpointWithoutPushingTheNextOriginalBack() {
        val clock = Clock()
        val backend = NativeBackend(clock)
        val times = mutableMapOf<Long, Long>()
        val sink = MotionFrameSink(VideoSink { times[it.timestampNs] = clock.now }, { backend }, clock)
        val start = clock.now
        repeat(80) { i ->
            val stamp = start + i * 33_333_333L
            val late = i == 70
            val arrival = stamp + if (late) 2_800_000L else 0L
            clock.advance(arrival - clock.now)
            backend.costNs = if (late) 3_000_000L else 1_500_000L
            push(sink, stamp)
            clock.flush()
            clock.advance(22_000_000L)
            val elapsed = times.getValue(stamp) - arrival
            assertTrue(elapsed in 0L..19_000_000L)
            if (late) assertTrue(elapsed <= 18_000_000L)
        }
        assertEquals(74L, sink.snapshot().generated)
        sink.close()
        clock.flush()
    }

    @Test fun budgetRequiresAFullWindowAndProbesAgainAfterEachSkip() {
        val budget = SynthesisBudget(1_000_000L)
        repeat(47) { budget.record(3_000_000L) }
        assertFalse(budget.shouldSkip(1_000_000L))
        budget.record(3_000_000L)
        assertFalse(budget.shouldSkip(2_100_000L))
        assertTrue(budget.shouldSkip(1_500_000L))
        assertFalse(budget.shouldSkip(1_500_000L))
        budget.record(600_000L)
        repeat(47) { budget.record(6_000_000L) }
        assertFalse(budget.shouldSkip(1_500_000L))
        budget.record(6_000_000L)
        assertTrue(budget.shouldSkip(1_500_000L))
        budget.clear()
        assertFalse(budget.shouldSkip(1_500_000L))
    }

    @Test fun slowNativeCopySkipsAnUnfinishableDrawAndProbesTheVeryNextPair() {
        checkSlowNativeCopy(10_100_000L)
    }

    @Test fun nativeCopyBeyondTwoThirdsOfTheSlotCanStillSaveTheDraw() {
        checkSlowNativeCopy(11_600_000L)
    }

    private fun checkSlowNativeCopy(copyNs: Long) {
        val clock = Clock()
        val backend = NativeBackend(clock)
        val delivered = mutableMapOf<Long, Long>()
        val origin = clock.now
        val sink = MotionFrameSink(VideoSink { delivered[it.timestampNs] = clock.now },
            { backend }, clock, sourceFps = 30, initialTargetFps = 60)
        val inputs = mutableListOf<Buffer>()
        repeat(76) { i ->
            val stamp = origin + i * 33_333_333L
            clock.advance(stamp - clock.now)
            backend.drawNs = if (i < 71) 9_800_000L else 500_000L
            backend.costNs = if (i in 70..72) copyNs else 1_200_000L
            val draws = backend.buffers.size
            inputs += push(sink, stamp)
            clock.advance(25_000_000L)
            if (i == 70) {
                assertEquals(draws, backend.buffers.size)
                assertTrue(delivered.getValue(stamp) - stamp <= 16_666_667L)
            }
            if (i in 71..72) assertEquals(draws + 1, backend.buffers.size)
        }
        assertEquals(76L, sink.sample(60f).originals)
        assertEquals(1L, sink.sample(60f).timingSkips)
        assertEquals(0L, sink.sample(60f).missed)
        assertTrue(delivered.keys.zipWithNext().all { (a, b) -> b > a })
        sink.close()
        clock.flush()
        assertTrue((inputs + backend.buffers).all { it.refs == 0 })
    }

    @Test fun lateQueuedOriginalUsesTheExtraSlotWithoutDrawingAnExpiredFrame() {
        checkShortHighRateSlot(slowCopy = false)
    }

    @Test fun slowHighRateCopyAlsoReclaimsTheExpiredSlotWithAnEmptyQueue() {
        checkShortHighRateSlot(slowCopy = true)
    }

    @Test fun adaptive120SkipsWhenOnlyThreeAndAThirdMillisecondsRemain() {
        checkShortHighRateSlot(slowCopy = true, stallNs = 4_000_000L, workNs = 4_800_000L)
    }

    @Test fun theLongerBudgetCheckOnlyAppliesToDoubleRateAfterSustainedSlowDraws() {
        val budget = SynthesisBudget(1_000_000L)
        repeat(48) { budget.record(5_000_000L) }
        assertFalse(budget.shouldSkip(3_400_000L))
        assertFalse(budget.shouldSkip(3_800_000L, doubleRate = true))
        assertTrue(budget.shouldSkip(3_400_000L, doubleRate = true))
        assertFalse(budget.shouldSkip(3_400_000L, doubleRate = true))
        budget.record(500_000L)
        assertFalse(budget.shouldSkip(3_400_000L, doubleRate = true))
    }

    private fun checkShortHighRateSlot(slowCopy: Boolean, stallNs: Long = 6_000_000L, workNs: Long = 3_600_000L) {
        val clock = Clock()
        val backend = object : Backend(clock) {
            var drawNs = workNs
            override fun interpolate(timestampNs: Long): MotionFrameResult {
                clock.now += drawNs
                return super.interpolate(timestampNs)
            }
        }
        val times = mutableMapOf<Long, Long>()
        val sink = MotionFrameSink(VideoSink { times[it.timestampNs] = clock.now }, { backend }, clock,
            sourceFps = 60, initialTargetFps = 120, adaptiveCadence = true)
        val origin = clock.now
        val inputs = mutableListOf<Buffer>()
        repeat(74) { i ->
            val stamp = origin + i * 16_666_667L
            clock.advance(stamp - clock.now)
            backend.signature = 20 + i % 2 * 12
            val before = backend.buffers.size
            inputs += push(sink, stamp)
            val delay = if (i in 70..71) stallNs else 0L
            if (slowCopy) backend.costNs = delay else clock.now += delay
            if (i == 71) backend.drawNs = 500_000L
            clock.advance(if (i in 70..71) 9_000_000L else 15_000_000L)
            if (i == 70) {
                assertEquals(before, backend.buffers.size)
                assertTrue(times.getValue(stamp) - stamp in stallNs..8_333_333L)
            }
            if (i == 71) assertEquals(before + 1, backend.buffers.size)
        }
        assertEquals(1L, sink.sample(120f).timingSkips)
        assertEquals(0L, sink.sample(120f).missed)
        assertEquals(74L, sink.sample(120f).originals)
        assertTrue(sink.diagnostics().contains("budgetSkips=1"))
        assertTrue(times.keys.zipWithNext().all { (a, b) -> b > a })
        sink.close()
        clock.flush()
        assertTrue((inputs + backend.buffers).all { it.refs == 0 })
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
            sink.updateDisplayTarget(target.fps, target.pause)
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
        assertTrue(sink.acceptingGeneration)
        assertTrue(sink.diagnostics().contains("renderer cadence budget exceeded; retry after 2 s"))
        val generated = sink.snapshot().generated
        clock.advance(2_100_000_000L)
        repeat(15) {
            push(sink,clock.now)
            clock.advance(33_333_333L)
        }
        assertTrue(sink.snapshot().generated > generated)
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
            assertEquals(1,opens);assertTrue(received>=60);assertTrue(all.all {it.refs==0})
            assertEquals(!fails, sink.acceptingGeneration)
            if (!fails) {
                assertEquals(FrameGenerationPhase.PROTECTED,sink.snapshot().phase)
                backend.costNs=0
                val before=sink.snapshot().generated
                clock.advance(2_100_000_000L)
                repeat(20) { i -> backend.signature=20+i%2*10;push(sink,clock.now);clock.advance(33_333_333L) }
                assertTrue(sink.snapshot().generated>before)
            }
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
