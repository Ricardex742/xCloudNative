package com.xcloud.tclnative.renderer

import android.os.Handler
import android.os.HandlerThread
import android.os.Process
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
    private val suspendOnPerformance: Boolean = true): VideoSink,AutoCloseable {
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
    private val cadence=ContentFrameCadence(sourceFps)
    private val nativeThirtyCadence = NativeThirtyCadence()
    private var timingTimestampNs = 0L
    private var nativeThirtyPath = false
    private var consecutiveNativeMisses = 0
    private val probeGate = FrameSignatureProbeGate()
    private val waiting = if (sourceFps == 60) FrameGenerationPhase.WAITING_60 else FrameGenerationPhase.WAITING
    private val workBudgetMs = if (sourceFps == 60) 5.0 else 8.0
    @Volatile private var closed=false
    @Volatile private var enabled=eligible
    internal val acceptingGeneration get() = enabled && !closed
    @Volatile private var phase=if(eligible) waiting else FrameGenerationPhase.UNSUPPORTED
    @Volatile private var submittedRate: Double?=null
    @Volatile private var drawRate: Double?=null
    @Volatile private var generatedRate: Double?=null
    @Volatile private var reason=if(eligible) "waiting for stable $sourceFps fps content" else "device/display/memory policy"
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
            if (!closed && (enabled || why != FrameGenerationPhase.PROTECTED)) disable(message, why)
        },0)
    }
    private fun disable(message: String,why: FrameGenerationPhase=FrameGenerationPhase.PROTECTED){
        enabled=false;reason=message;phase=why;cadence.reset();probeGate.reset()
        flushHeld(true);retireBackend()
    }
    private fun reduceThirtyWorkload(cause: String): Boolean {
        if (sourceFps != 30 || backend?.reduceWorkload() != true) return false
        workloadReductions++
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
        target.onFrame(frame);lastTimestamp=frame.timestampNs
        if(synthetic)generated++ else real++
    }
    private fun drainLatest(){
        val input: VideoFrame;val arrival: Long
        synchronized(lock){queued=false;input=pending ?: return;pending=null;arrival=pendingAt}
        var frame = input
        try {
            if(closed)return
            if(held!=null&&scheduler.nowNs()>=heldDue)present.run()
            if (!enabled) { flushHeld(true); deliver(frame,false); return }
            if (scheduler.nowNs() - arrival > MAX_INPUT_AGE_NS) {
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
                    phase = waiting
                    reason = "frame timing source changed"
                }
                usingArrivalTime = useArrival
            }
            if (useArrival) {
                input.buffer.retain()
                frame = VideoFrame(input.buffer, input.rotation, arrival)
                arrivalTimedFrames++
            }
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
            val nativeCatchUp = useGpuCadence && useArrival && intervalNs <= ContentFrameCadence.FAST_INTERVAL_NS.last
            val decision = if (useGpuCadence && nativeBackend != null) {
                gpuCadenceFrames++
                val ready = nativeBackend.prepareNativeThirty(frame)
                ContentFrameCadence.Decision(
                    if (ready && !nativeCatchUp) ContentFrameCadence.Action.INTERPOLATE else ContentFrameCadence.Action.PASS,
                    intervalNs
                )
            } else {
                signatureProbes++
                cadence.observe(frame.timestampNs, engine.prepare(frame), arrivalTimed = useArrival)
            }
            when(decision.action){
                ContentFrameCadence.Action.RESET -> {flushHeld(sourceFps==60);lastTimestamp=Long.MIN_VALUE;engine.commit();deliver(frame,false);phase=waiting;reason="history reset/cut"}
                ContentFrameCadence.Action.PASS -> {
                    flushHeld(true)
                    engine.commit()
                    deliver(frame, false)
                    if (nativeCatchUp) reason = "closely spaced arrivals; original frame preserved"
                    else {
                        phase = waiting
                        reason = "source not confirmed as moving $sourceFps fps"
                    }
                }
                ContentFrameCadence.Action.DUPLICATE -> {duplicates++;reason="alternating duplicate pattern; estimated 30 fps content"}
                ContentFrameCadence.Action.INTERPOLATE -> {
                    if(held!=null){
                        flushHeld(sourceFps==60 || useGpuCadence);engine.commit();cadence.reset();deliver(frame,false);reason="arrival too early; reset"
                    }else{
                        val middle=frame.timestampNs-decision.intervalNs/2
                        val presentationInterval = if (useGpuCadence && useArrival) NativeThirtyCadence.NOMINAL_INTERVAL_NS
                            else decision.intervalNs
                        val deadline = arrival + presentationInterval / 2
                        val midpoint = engine.interpolate(middle)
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
                                synthesized?.release();expired++;synthesisMisses++;deliver(frame,false);phase=FrameGenerationPhase.LATE;reason="generated frame unavailable/late"
                                if (useGpuCadence) consecutiveNativeMisses++
                            }else{
                                consecutiveNativeMisses = 0
                                try {deliver(synthesized,true)}finally{synthesized.release()}
                                frame.retain();held=frame;heldDue=deadline
                                scheduler.post(present,((deadline-scheduler.nowNs()+999_999L)/1_000_000L).coerceAtLeast(0))
                                phase=FrameGenerationPhase.ACTIVE;reason="motion-compensated 2x; target up to ${sourceFps * 2} submitted fps"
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
                    val reduced = (ms <= 100 || !suspendOnPerformance) && reduceThirtyWorkload(cause)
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
                slowMs = if (enabled && foreground && generatedSinceLast > 0 && expected >= 10 &&
                    shown >= 0 && shown < expected * .85) slowMs + elapsed else 0
                if (slowMs >= 2000) {
                    slowMs = 0
                    val cause = "renderer cadence budget exceeded"
                    if (!reduceThirtyWorkload(cause) && suspendOnPerformance) disable("$cause; generation stopped")
                }
            }else { submittedRate=null;drawRate=null;generatedRate=null;slowMs=0 }
            lastObservation=nowMs;observedDraws=draws;observedSent=sent;observedGenerated=generated
            backend?.let { backendInfo = runCatching { it.diagnostics() }.getOrDefault("") }
        },0)
    }
    fun snapshot()=FrameGenerationSnapshot(when {
        !enabled -> phase
        phase==FrameGenerationPhase.ORIGINAL -> phase
        (generatedRate ?: 0.0)>0 -> FrameGenerationPhase.ACTIVE
        phase==FrameGenerationPhase.ACTIVE && generatedRate==0.0 -> waiting
        else -> phase
    },generated,submittedRate,drawRate,generatedRate)
    fun diagnostics()=String.format(Locale.US,"Frame generation: %s | enabled=%s | performance suspension=%s | input=%d real=%d generated=%d duplicate=%d replaced=%d expired=%d errors=%d | signature probes=%d bypassed=%d | GPU cadence frames=%d | preserved originals=%d | synthesis misses=%d | arrival-timed frames=%d | workload reductions=%d | GL work incl. waits mean/P95=%.2f/%.2f ms | counts are submissions, not physical FPS/input latency\n%s",
        reason,enabled,suspendOnPerformance,incoming,real,generated,duplicates,replaced,expired,errors,signatureProbes,bypassedProbes,gpuCadenceFrames,preservedOriginals,synthesisMisses,arrivalTimedFrames,workloadReductions,workMeanMs,workP95Ms,backendInfo)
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
        const val MAX_INPUT_AGE_NS = 50_000_000L
    }
}
