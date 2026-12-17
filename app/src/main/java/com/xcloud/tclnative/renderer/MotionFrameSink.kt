package com.xcloud.tclnative.renderer

import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import com.xcloud.tclnative.diagnostics.GenerationSample
import org.webrtc.VideoFrame
import org.webrtc.VideoSink
import java.util.Locale

sealed interface MotionFrameResult {
    data class Generated(val frame: VideoFrame) : MotionFrameResult
    data object PreserveOriginal : MotionFrameResult
    data object Unavailable : MotionFrameResult
}

interface MotionInterpolationBackend {
    /** Copies into bounded private GPU storage; only a 32x18 luma signature leaves GPU. */
    fun prepare(frame: VideoFrame): ByteArray
    /** The signature decision is still authoritative, including cuts and repeats. */
    fun prepareExpectedPair(frame: VideoFrame): ByteArray = prepare(frame)
    fun interpolate(timestampNs: Long): MotionFrameResult
    fun commit()
    fun reset()
    fun reduceWorkload(): Boolean = false
    fun diagnostics(): String
    fun updateProtection(value: Int) {}
    /** Keep shared output textures alive until the renderer returns every retained buffer. */
    fun close(released: () -> Unit)
}
internal interface NativeThirtyMotionBackend {
    /** Prepares both frames for a GPU-only cut check. Returns false while history is being primed. */
    fun prepareNativeThirty(frame: VideoFrame): Boolean
}

internal class ImageLabGlScheduler: FramePacingScheduler {
    private val thread=HandlerThread("image-lab-motion",Process.THREAD_PRIORITY_DISPLAY).apply { start() }
    val handler=Handler(thread.looper)
    override fun nowNs()=System.nanoTime()
    override fun post(task: Runnable,delayMs: Long){handler.postDelayed(task,delayMs)}
    override fun remove(task: Runnable){handler.removeCallbacks(task)}
    override fun close(){handler.removeCallbacksAndMessages(null);thread.quitSafely()}
}

/** One latest input, one delayed original, two GPU history textures, two leased output slots. */
class MotionFrameSink(private val target: VideoSink,private val backendFactory: () -> MotionInterpolationBackend,
    private val scheduler: FramePacingScheduler, private val eligible: Boolean = true, private val sourceFps: Int = 30,
    private val suspendOnPerformance: Boolean = true, initialTargetFps: Int = sourceFps * 2,
    initialPause: FrameGenerationPhase = FrameGenerationPhase.WAITING_DISPLAY,
    adaptiveCadence: Boolean = false): VideoSink,AutoCloseable {
    @Volatile internal var targetFps = initialTargetFps.coerceIn(sourceFps, sourceFps * 2)
        private set
    private var requestedTarget = targetFps
    private var requestedPause = initialPause
    private var extraCredit = 0L
    private var lastSubmissionNs = 0L
    private var mildPressureMs = 0L
    @Volatile private var plannedPasses = 0L
    private val lock=Any()
    private var pending: VideoFrame?=null
    private var pendingAt=0L
    private var queued=false
    private var held: VideoFrame?=null
    private var heldDue=0L
    private var backend: MotionInterpolationBackend?=null
    private var protectionOverride: Int?=null
    private var retiring=0
    private var schedulerClosed=false
    private val cadence = ContentFrameCadence(sourceFps, adaptiveCadence)
    private val nativeThirtyCadence = NativeThirtyCadence()
    private var timingTimestampNs = 0L
    private var nativeThirtyPath = false
    private var consecutiveNativeMisses = 0
    private val adaptive = adaptiveCadence && sourceFps == 60
    private var movingPair = false
    private var consecutiveLate = 0
    private val probeGate = FrameSignatureProbeGate()
    private val waiting = if (sourceFps == 60) FrameGenerationPhase.WAITING_60 else FrameGenerationPhase.WAITING
    private val workBudgetMs get() = if (sourceFps == 60) minOf(8.0, 600.0 / targetFps) else 8.0
    @Volatile private var closed=false
    @Volatile private var enabled=eligible
    internal val acceptingGeneration get() = enabled && !closed
    @Volatile private var phase = when {
        !eligible -> FrameGenerationPhase.UNSUPPORTED
        targetFps == sourceFps -> initialPause
        else -> waiting
    }
    @Volatile private var submittedRate: Double?=null
    @Volatile private var drawRate: Double?=null
    @Volatile private var generatedRate: Double?=null
    @Volatile private var reason = phase.name
    @Volatile private var incoming=0L
    @Volatile private var real=0L
    @Volatile private var generated=0L
    @Volatile private var duplicates=0L
    @Volatile private var replaced=0L
    @Volatile private var expired=0L
    @Volatile private var errors=0L
    @Volatile private var workMeanMs=0.0
    @Volatile private var workP95Ms=0.0
    @Volatile private var backendInfo=""
    private val work=DoubleArray(32)
    private val sortedWork = DoubleArray(work.size)
    @Volatile private var signatureProbes = 0L
    @Volatile private var gpuCadenceFrames = 0L
    @Volatile private var preservedOriginals = 0L
    @Volatile private var synthesisMisses = 0L
    @Volatile private var latePairs = 0L
    @Volatile private var unavailablePairs = 0L
    @Volatile private var skippedLatePairs = 0L
    @Volatile private var timingSkips = 0L
    @Volatile private var bypassedProbes = 0L
    @Volatile private var arrivalTimedFrames = 0L
    @Volatile private var workloadReductions = 0
    private var usingArrivalTime: Boolean? = null
    private var samples=0;private var at=0;private var warmup=0
    private var lastTimestamp=Long.MIN_VALUE
    private var lastObservation=0L;private var observedDraws=0L;private var observedSent=0L;private var observedGenerated=0L;private var slowMs=0L
    private val present=Runnable {
        val frame=held;held=null;heldDue=0
        if(frame!=null)try { deliver(frame,false) }finally { frame.release() }
    }
    private val drain=Runnable { drainLatest() }
    override fun onFrame(frame: VideoFrame){
        synchronized(lock){
            if(closed)return
            frame.retain();pending?.also { replaced++;it.release() };pending=frame;pendingAt=scheduler.nowNs();incoming++
            if(!queued){queued=true;scheduler.post(drain,0)}
        }
    }
    fun updateProtection(value: Int){scheduler.post(Runnable {protectionOverride=value;backend?.updateProtection(value)},0)}
    fun setEnabled(value: Boolean, why: FrameGenerationPhase = FrameGenerationPhase.OFF,
                   message: String = "disabled or comparison selected") {
        if(value||closed)return // Enabling generation requires a fresh session/clock/history.
        scheduler.post(Runnable {
            if (!closed && (enabled || why == FrameGenerationPhase.COMPARISON || why == FrameGenerationPhase.OFF))
                disable(message, why)
        },0)
    }
    private fun disable(message: String,why: FrameGenerationPhase=FrameGenerationPhase.PROTECTED){
        enabled=false;reason=message;phase=why;cadence.reset();probeGate.reset()
        flushHeld(true);retireBackend()
    }
    internal fun updateDisplayTarget(fps: Int, pause: FrameGenerationPhase = FrameGenerationPhase.WAITING_DISPLAY) {
        if (!acceptingGeneration) return
        val next = fps.coerceIn(sourceFps, sourceFps * 2)
        // Called by the UI display listener and the once-per-second statistics loop.
        if (requestedTarget == next && requestedPause == pause) return
        requestedPause = pause
        requestedTarget = next
        scheduler.post(Runnable {
            if (!acceptingGeneration || (targetFps == next && (next > sourceFps || phase == pause))) return@Runnable
            flushHeld(true)
            targetFps = next
            extraCredit = 0
            movingPair = false
            consecutiveLate = 0
            lastSubmissionNs = 0L
            generatedRate = null
            slowMs = 0
            mildPressureMs = 0
            samples = 0
            warmup = 0
            at = 0
            cadence.reset()
            probeGate.reset()
            nativeThirtyCadence.reset()
            nativeThirtyPath = false
            timingTimestampNs = 0L
            consecutiveNativeMisses = 0
            backend?.reset()
            phase = if (next == sourceFps) pause else waiting
            reason = if (next == sourceFps) "generation paused: $pause" else "display rate changed"
        }, 0)
    }

    /** Fractional rates only compute the required intermediates (e.g. every other pair at 90 Hz). */
    private fun projectedCredit(intervalNs: Long) = extraCredit + intervalNs * targetFps - 1_000_000_000L

    private fun needsMidpoint(intervalNs: Long): Boolean {
        if (sourceFps == 30) return true
        // Reserve one slot for each original. A 61 fps input leaves 29 slots/s at 90 Hz.
        // Keep at most one spare slot and allow for nanosecond rounding of 1/60 s.
        extraCredit = projectedCredit(intervalNs)
        if (extraCredit < 999_900_000L) return false
        extraCredit = (extraCredit - 1_000_000_000L).coerceAtMost(1_000_000_000L)
        return true
    }

    private fun highRateWindowNs() = minOf(1_000_000_000L / targetFps, HIGH_HOLD_LIMIT_NS)

    private fun holdOriginal(frame: VideoFrame, due: Long) {
        val remaining = due - scheduler.nowNs()
        if (remaining <= 0) return deliver(frame, false)
        frame.retain()
        held = frame
        heldDue = due
        scheduler.post(present, (remaining + 499_999L) / 1_000_000L)
    }

    private fun reduceWorkload(cause: String): Boolean {
        if (backend?.reduceWorkload() != true) return false
        workloadReductions++
        movingPair = false
        consecutiveLate = 0
        mildPressureMs = 0
        extraCredit = 0
        cadence.reset()
        probeGate.reset()
        consecutiveNativeMisses = 0
        samples = 0
        warmup = 0
        at = 0
        slowMs = 0
        phase = waiting
        reason = "$cause; retrying with smaller interpolation textures"
        return true
    }
    private fun flushHeld(show: Boolean){
        scheduler.remove(present);val old=held;held=null;heldDue=0
        if(old!=null)try { if(show)deliver(old,false) else expired++ }finally { old.release() }
    }
    private fun deliver(frame: VideoFrame,synthetic: Boolean){
        if(closed||(synthetic&&frame.timestampNs>0&&lastTimestamp>0&&frame.timestampNs<=lastTimestamp))return
        lastSubmissionNs = scheduler.nowNs()
        target.onFrame(frame);lastTimestamp=frame.timestampNs
        if(synthetic)generated++ else real++
    }
    private fun drainLatest(){
        val input: VideoFrame;val arrival: Long
        synchronized(lock){queued=false;input=pending ?: return;pending=null;arrival=pendingAt}
        var frame = input
        try {
            if(closed)return
            if(held!=null && (sourceFps == 60 || scheduler.nowNs() >= heldDue)) flushHeld(true)
            if (!enabled) { flushHeld(true); deliver(frame,false); return }
            if (targetFps != sourceFps && scheduler.nowNs() - arrival > MAX_INPUT_AGE_NS) {
                flushHeld(false)
                backend?.reset()
                cadence.reset()
                probeGate.reset()
                nativeThirtyCadence.reset()
                timingTimestampNs = 0L
                expired++
                phase=FrameGenerationPhase.LATE
                reason="input frame too late"
                deliver(frame,false)
                return
            }
            // WebRTC M137 uses a nonpositive timestamp when it has no render time for the frame.
            val useArrival = input.timestampNs <= 0
            if (usingArrivalTime != useArrival) {
                if (usingArrivalTime != null) {
                    flushHeld(true)
                    backend?.reset()
                    cadence.reset()
                    probeGate.reset()
                    nativeThirtyCadence.reset()
                    timingTimestampNs = 0L
                    lastTimestamp = Long.MIN_VALUE
                    if (targetFps > sourceFps) {
                        phase = waiting
                        reason = "frame timing source changed"
                    }
                }
                usingArrivalTime = useArrival
            }
            if (useArrival) {
                input.buffer.retain()
                frame = VideoFrame(input.buffer, input.rotation, arrival)
                arrivalTimedFrames++
            }
            // During a temporary refresh restriction, keep the same timestamp domain
            // as the adjacent originals without doing GPU work.
            if (targetFps == sourceFps) { deliver(frame, false); return }
            if (!probeGate.shouldProbe(frame.timestampNs)) {
                bypassedProbes++
                deliver(frame,false)
                return
            }
            val start=scheduler.nowNs()
            val engine=backend ?: backendFactory().also { backend=it;protectionOverride?.let(it::updateProtection) }
            val nativeBackend = if (sourceFps == 30) engine as? NativeThirtyMotionBackend else null
            val intervalNs = frame.timestampNs - timingTimestampNs
            timingTimestampNs = frame.timestampNs
            val useGpuCadence = nativeBackend != null && nativeThirtyCadence.observe(intervalNs, useArrival)
            if (nativeThirtyPath != useGpuCadence) {
                flushHeld(true)
                nativeThirtyPath = useGpuCadence
                engine.reset()
                cadence.reset()
                probeGate.reset()
                consecutiveNativeMisses = 0
                samples = 0
                at = 0
            }
            if (nativeBackend != null && !useGpuCadence && intervalNs !in ContentFrameCadence.FAST_INTERVAL_NS) {
                // Until 30 fps is stable, only the 60 fps duplicate detector needs the signature.
                engine.reset()
                cadence.reset()
                phase = waiting
                reason = "waiting for stable 30 fps delivery"
                deliver(frame, false)
                return
            }
            val recovered = useGpuCadence && nativeThirtyCadence.compensatedArrival
            if (recovered && held != null) flushHeld(true)
            val nativeCatchUp = useGpuCadence && useArrival && !recovered &&
                (intervalNs <= ContentFrameCadence.FAST_INTERVAL_NS.last || intervalNs > 58_000_000L)
            if (nativeCatchUp) timingSkips++
            val decision = if (useGpuCadence && nativeBackend != null) {
                gpuCadenceFrames++
                val ready = nativeBackend.prepareNativeThirty(frame)
                ContentFrameCadence.Decision(
                    if (ready && !nativeCatchUp) ContentFrameCadence.Action.INTERPOLATE else ContentFrameCadence.Action.PASS,
                    intervalNs
                )
            } else {
                signatureProbes++
                // Only queue work ahead of readback on a continuing pan and a scheduled extra slot.
                // The current signature can still veto the result before any texture is published.
                val planAhead = adaptive && movingPair && intervalNs in 10_000_000L..27_000_000L &&
                    projectedCredit(intervalNs) >= 999_900_000L && start - arrival < highRateWindowNs() - 1_000_000L
                val signature = if (planAhead) engine.prepareExpectedPair(frame) else engine.prepare(frame)
                cadence.observe(frame.timestampNs, signature, arrivalTimed = useArrival)
            }
            movingPair = decision.action == ContentFrameCadence.Action.INTERPOLATE
            if (!movingPair) consecutiveLate = 0
            when(decision.action){
                ContentFrameCadence.Action.RESET -> {
                    flushHeld(sourceFps == 60)
                    extraCredit = 0
                    lastTimestamp = Long.MIN_VALUE
                    engine.commit()
                    deliver(frame, false)
                    phase = waiting
                    reason = "history reset/cut"
                }
                ContentFrameCadence.Action.PRESERVE -> {
                    engine.commit()
                    preservedOriginals++
                    deliver(frame, false)
                    phase = FrameGenerationPhase.ORIGINAL
                    reason = "still or repeated image; original frame preserved"
                }
                ContentFrameCadence.Action.PASS -> {
                    // A late callback often has a short counterpart. Both originals use
                    // display time even when neither pair is safe to interpolate. Carry
                    // only the fractional schedule, never extra frames across a cut.
                    if (decision.carryTiming) {
                        extraCredit = projectedCredit(decision.intervalNs).coerceIn(-1_000_000_000L, 2_000_000_000L)
                    } else if (adaptive) extraCredit = 0
                    flushHeld(true)
                    engine.commit()
                    deliver(frame, false)
                    if (nativeCatchUp) reason = "irregular arrival; original frame preserved"
                    else {
                        phase = waiting
                        reason = "waiting for distinct frames in the $sourceFps fps mode"
                    }
                }
                ContentFrameCadence.Action.DUPLICATE -> {duplicates++;reason="alternating duplicate pattern; estimated 30 fps content"}
                ContentFrameCadence.Action.INTERPOLATE -> {
                    if(held!=null){
                        timingSkips++
                        flushHeld(sourceFps==60 || useGpuCadence);engine.commit();cadence.reset();deliver(frame,false);reason="arrival too early; reset"
                    } else if (!needsMidpoint(decision.intervalNs)) {
                        // Keep this original on the presentation clock and in motion history.
                        // Bound its residence well below the next input interval.
                        engine.commit()
                        plannedPasses++
                        holdOriginal(frame, minOf(arrival + HIGH_HOLD_LIMIT_NS, lastSubmissionNs + 1_000_000_000L / targetFps))
                    } else {
                        val middle=frame.timestampNs-decision.intervalNs/2
                        val presentationInterval = if (useGpuCadence && useArrival) NativeThirtyCadence.NOMINAL_INTERVAL_NS
                            else decision.intervalNs
                        val deadline = arrival + when {
                            sourceFps == 60 -> highRateWindowNs()
                            else -> presentationInterval / 2
                        }
                        val tooLate = adaptive && scheduler.nowNs() > deadline - 1_000_000L
                        val midpoint = if (tooLate) MotionFrameResult.Unavailable else engine.interpolate(middle)
                        try {
                            engine.commit()
                        } catch (error: Exception) {
                            (midpoint as? MotionFrameResult.Generated)?.frame?.release()
                            throw error
                        }
                        if (midpoint == MotionFrameResult.PreserveOriginal) {
                            preservedOriginals++
                            consecutiveNativeMisses = 0
                            deliver(frame, false)
                            phase = FrameGenerationPhase.ORIGINAL
                            reason = "still scene or cut; original frame preserved"
                        } else {
                            val synthesized = (midpoint as? MotionFrameResult.Generated)?.frame
                            if(synthesized==null||scheduler.nowNs()>deadline-1_000_000L){
                                synthesized?.release()
                                expired++
                                synthesisMisses++
                                deliver(frame, false)
                                if (tooLate || synthesized != null) {
                                    phase = FrameGenerationPhase.LATE
                                    latePairs++
                                    if (tooLate) skippedLatePairs++
                                    reason = if (tooLate) "deadline passed during preparation" else "late midpoint"
                                } else {
                                    phase = FrameGenerationPhase.UNAVAILABLE
                                    unavailablePairs++
                                    reason = "midpoint unavailable"
                                }
                                if (useGpuCadence) consecutiveNativeMisses++
                                if (adaptive && ++consecutiveLate >= 4) {
                                    consecutiveLate = 0
                                    reduceWorkload("repeated high-rate midpoint misses")
                                }
                            }else{
                                consecutiveNativeMisses = 0
                                consecutiveLate = 0
                                try {deliver(synthesized,true)}finally{synthesized.release()}
                                // Space the pair from actual synthesis completion. Limit the extra
                                // wait so a decoder texture is returned before the next normal input.
                                val due = when {
                                    sourceFps == 60 -> minOf(arrival + HIGH_HOLD_LIMIT_NS, lastSubmissionNs + 1_000_000_000L / targetFps)
                                    useGpuCadence -> minOf(arrival + THIRTY_HOLD_LIMIT_NS, lastSubmissionNs + 16_666_667L)
                                    else -> deadline
                                }
                                holdOriginal(frame, due)
                                phase=FrameGenerationPhase.ACTIVE;reason="motion-compensated interpolation"
                            }
                        }
                    }
                }
            }
            if (probeGate.observe(decision.uniqueFastFrame)) {
                engine.reset()
                cadence.reset()
                reason = "full-rate source; signature probes paused"
            }
            val ms=(scheduler.nowNs()-start)/1e6
            if(++warmup>24){
                work[at]=ms;at=(at+1)%work.size;samples=minOf(samples+1,work.size)
                work.copyInto(sortedWork, endIndex = samples)
                java.util.Arrays.sort(sortedWork, 0, samples)
                var sum = 0.0
                for (index in 0 until samples) sum += sortedWork[index]
                workMeanMs = sum / samples
                workP95Ms = sortedWork[((samples-1)*.95).toInt()]
                val missedDeadlines = useGpuCadence && consecutiveNativeMisses >= 6
                val overBudget = workP95Ms > workBudgetMs
                if (samples >= 12 && (overBudget || missedDeadlines || ms > 100)) {
                    val cause = if (missedDeadlines) "repeated synthesis deadline misses" else "processing budget exceeded"
                    val reduced = (ms <= 100 || !suspendOnPerformance) && reduceWorkload(cause)
                    if (suspendOnPerformance && !reduced && (!useGpuCadence || missedDeadlines || ms > 100)) {
                        disable("$cause; original frames preserved")
                    }
                    // For native 30 fps, meeting the midpoint deadline and keeping real-frame
                    // cadence are required. A P95 above the 8 ms target alone selects lower quality.
                }
            }
        }catch(error: Exception){
            errors++;enabled=false;phase=FrameGenerationPhase.ERROR;reason="fallback: ${error.javaClass.simpleName}";flushHeld(false)
            runCatching {deliver(frame,false)}.onFailure {close()};retireBackend()
        } finally {
            if (frame !== input) frame.release()
            input.release()
        }
    }
    /** Actual renderer draws, not generated submissions, detect downstream saturation. */
    fun observePresentation(draws: Long, nowMs: Long, foreground: Boolean = true) {
        scheduler.post(Runnable {
            if(closed)return@Runnable
            val sent=real+generated;val elapsed=nowMs-lastObservation
            if(lastObservation>0&&elapsed in 500..2000){
                val expected=sent-observedSent;val shown=draws-observedDraws
                submittedRate=expected.coerceAtLeast(0)*1000.0/elapsed
                drawRate=shown.takeIf { it>=0 }?.let { it*1000.0/elapsed }
                val generatedSinceLast = generated - observedGenerated
                generatedRate=generatedSinceLast.coerceAtLeast(0)*1000.0/elapsed
                slowMs = if (enabled && targetFps > sourceFps && foreground && generatedSinceLast > 0 && expected >= 10 &&
                    shown >= 0 && shown < expected * .85) slowMs + elapsed else 0
                // A smaller interpolation buffer can recover occasional renderer drops.
                // Mild pressure by itself never suspends generation.
                mildPressureMs = if (enabled && targetFps > sourceFps && foreground && generatedSinceLast >= 5 && expected >= 20 &&
                    shown >= 0 && shown < expected * .95) mildPressureMs + elapsed else 0
                if (slowMs >= 2000) {
                    slowMs = 0
                    val cause = "renderer cadence budget exceeded"
                    if (!reduceWorkload(cause) && suspendOnPerformance) disable("$cause; generation stopped")
                } else if (mildPressureMs >= 3000) {
                    mildPressureMs = 0
                    reduceWorkload("sustained renderer frame loss")
                }
            }else { submittedRate=null;drawRate=null;generatedRate=null;slowMs=0;mildPressureMs=0 }
            lastObservation=nowMs;observedDraws=draws;observedSent=sent;observedGenerated=generated
            backend?.let { backendInfo = runCatching { it.diagnostics() }.getOrDefault("") }
        },0)
    }
    internal fun sample(displayHz: Float?, thermalStatus: Int? = null) = GenerationSample(displayHz?.toDouble(), targetFps,
        snapshot().phase, generated, preservedOriginals, synthesisMisses,
        timingSkips, replaced, workloadReductions, workP95Ms.takeIf { it > 0.0 }, sourceFps, thermalStatus,
        latePairs, unavailablePairs, skippedLatePairs)

    fun snapshot()=FrameGenerationSnapshot(when {
        !enabled || targetFps == sourceFps -> phase
        phase==FrameGenerationPhase.ORIGINAL -> phase
        (generatedRate ?: 0.0)>0 -> FrameGenerationPhase.ACTIVE
        phase==FrameGenerationPhase.ACTIVE && generatedRate==0.0 -> waiting
        else -> phase
    },generated,submittedRate,drawRate,generatedRate)
    fun diagnostics()=String.format(Locale.US,"Frame generation: %s | enabled=%s | performance suspension=%s | input=%d real=%d generated=%d duplicate=%d replaced=%d expired=%d errors=%d | signature probes=%d bypassed=%d | GPU cadence frames=%d | preserved originals=%d | synthesis misses=%d | late=%d (preparation=%d) unavailable=%d | arrival-timed frames=%d | workload reductions=%d | GL work incl. waits mean/P95=%.2f/%.2f ms | target=%d fps planned passes=%d | counts are submissions, not physical FPS/input latency\n%s",
        reason,enabled,suspendOnPerformance,incoming,real,generated,duplicates,replaced,expired,errors,signatureProbes,bypassedProbes,gpuCadenceFrames,preservedOriginals,synthesisMisses,latePairs,skippedLatePairs,unavailablePairs,arrivalTimedFrames,workloadReductions,workMeanMs,workP95Ms,targetFps,plannedPasses,backendInfo)
    private fun retireBackend(){
        val old=backend ?: return;backend=null;retiring++
        old.close {retiring--;finishShutdown()}
    }
    private fun finishShutdown(){if(closed&&retiring==0&&!schedulerClosed){schedulerClosed=true;scheduler.close()}}
    override fun close(){
        synchronized(lock){if(closed)return;closed=true;pending?.release();pending=null;scheduler.remove(drain)}
        scheduler.post(Runnable {
            flushHeld(false)
            retireBackend()
            finishShutdown()
        },0)
    }

    private companion object {
        const val THIRTY_HOLD_LIMIT_NS = 21_000_000L
        const val HIGH_HOLD_LIMIT_NS = 14_000_000L
        const val MAX_INPUT_AGE_NS = 50_000_000L
    }
}
