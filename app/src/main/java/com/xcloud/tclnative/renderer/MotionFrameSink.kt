package com.xcloud.tclnative.renderer

import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import com.xcloud.tclnative.diagnostics.GenerationSample
import com.xcloud.tclnative.settings.GenerationMultiplier
import org.webrtc.VideoFrame
import org.webrtc.VideoSink
import java.util.Locale
import kotlin.math.abs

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
    fun trimIdleTextures() {}
    fun reduceWorkload(): Boolean = false
    fun restoreWorkload(): Boolean = false
    fun diagnostics(): String
    fun updateProtection(value: Int) {}
    fun setThermalSearchLimit(limited: Boolean) {}
    fun reducedSearchActive(): Boolean? = null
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

/** For 1..32 samples floor((n-1)*.95) is one of the three largest values. */
internal fun motionP95(work: DoubleArray, count: Int): Double {
    require(count in 1..32)
    var first=0.0
    var second=0.0
    var third=0.0
    for (i in 0 until count) {
        val value=work[i]
        if (value>=first) { third=second; second=first; first=value }
        else if (value>=second) { third=second; second=value }
        else if (value>third) third=value
    }
    return when {
        count == 1 -> first
        count <= 21 -> second
        else -> third
    }
}

/** Short history of elapsed draw calls, excluding queue and decoder copies.
 * Never predict from a single stall. After a skip sample the next pair even
 * under pressure, so a cheaper scene or a lower workload can recover. */
internal class SynthesisBudget(private val handoffNs: Long) {
    private val samples = LongArray(48)
    private var next = 0
    private var count = 0
    private var probe = false

    fun clear() {
        next = 0
        count = 0
        probe = false
    }

    fun record(elapsedNs: Long) {
        samples[next] = elapsedNs.coerceAtLeast(0L)
        next = (next + 1) % samples.size
        count = minOf(count + 1, samples.size)
        probe = false
    }

    fun shouldSkip(availableNs: Long, earlyNative: Boolean = false, doubleRate: Boolean = false): Boolean {
        val limitNs = when {
            earlyNative -> 7_000_000L
            doubleRate -> 4_000_000L
            else -> 3_000_000L
        }
        if (probe || count < samples.size || availableNs >= limitNs) return false
        // Require at least 25% headroom below the fastest recent observation.
        for (elapsed in samples) {
            if (availableNs >= elapsed * 3 / 4 || availableNs + handoffNs > elapsed) return false
        }
        probe = true
        return true
    }
}

/**
 * Tracks actual decoder callbacks independently of media timestamps. Only the
 * pacing thread touches this clock. No frame references or additional timers.
 */
internal class MotionArrivalClock {
    private var windowStartNs = 0L
    private var previousNs = 0L
    private var priorIntervalNs = 0L
    private var alternating = 0
    private var pairErrorNs = 0L
    private var jitterNs = 0L
    private var target = 0
    var predictedNs = 0L
        private set
    var meanWorkNs = 0L
        private set
    var spreadNs = 0L
        private set

    // Require sustained jitter and a coherent source clock before changing
    // phase. Isolated bursts and long gaps stay on the usual schedule.
    val uneven get() = jitterNs > 2_400_000L && previousNs - windowStartNs > 3_000_000_000L

    fun reset() {
        alternating = 0
        pairErrorNs = 0L
        previousNs = 0L
        jitterNs = 0L
        meanWorkNs = 0L
        spreadNs = 0L
    }

    fun observe(arrival: Long, sourceFps: Int, targetFps: Int) {
        val nominal = 1_000_000_000L / sourceFps
        val interval = arrival - previousNs
        if (previousNs == 0L || target != targetFps || interval !in nominal / 3..nominal * 5 / 3) {
            reset()
            target = targetFps
            previousNs = arrival
            windowStartNs = arrival
            predictedNs = arrival
            priorIntervalNs = nominal
            return
        }
        previousNs = arrival
        val next = predictedNs + nominal
        predictedNs = next + (arrival - next) / 16
        if (abs(predictedNs - arrival) > nominal) {
            // A different sustained input rate makes the old phase unreliable.
            reset()
            return
        }
        val deviation = abs(interval - nominal)
        if (deviation < 500_000L && abs(priorIntervalNs - nominal) < 500_000L) {
            jitterNs -= jitterNs / 8
        }
        // A short interval followed by a long one can still be on time
        // at the next 90 Hz midpoint. Measure over both originals there.
        val pairDrift = abs(interval + priorIntervalNs - nominal * 2)
        val error = if (targetFps == 90) pairDrift else deviation
        // Decode callbacks sometimes alternate early/late at a stable mean.
        // Require six full pairs. A gap, rate change or loss of phase disarms
        // immediately, even if the broader jitter window still says "uneven".
        val opposite = (interval > nominal) != (priorIntervalNs > nominal)
        if (opposite && deviation >= nominal / 6 && pairDrift <= nominal / 6) {
            alternating = minOf(12, alternating + 1)
            pairErrorNs += (deviation - pairErrorNs) / 4
        } else {
            alternating = 0
            pairErrorNs = 0L
        }
        priorIntervalNs = interval
        jitterNs += (minOf(error, 5_000_000L) - jitterNs) / 32
    }

    val symmetricPair get() = alternating >= 12

    fun doubleRateAdvance(period: Long): Long {
        if (!symmetricPair || priorIntervalNs <= 2 * period) return 0L
        return minOf(pairErrorNs / 2, period * 2 / 5)
    }

    fun submitted(workNs: Long, localClock: Boolean) {
        // Without media times, a slow draw may look like decoder jitter.
        // Requalify before borrowing the phase of the previous pair.
        if (localClock && ((target == 90 && workNs > 4_000_000L) ||
                (target == 120 && workNs > 5_400_000L))) jitterNs = 0L
        meanWorkNs = if (meanWorkNs == 0L) workNs else meanWorkNs + (workNs - meanWorkNs) / 32
        spreadNs += (abs(workNs - meanWorkNs) - spreadNs) / 32
    }
}

/** One latest input, one delayed original, two GPU history textures, two leased output slots. */
class MotionFrameSink(private val target: VideoSink,private val backendFactory: () -> MotionInterpolationBackend,
    private val scheduler: FramePacingScheduler, private val eligible: Boolean = true, private val sourceFps: Int = 30,
    @Volatile private var suspendOnPerformance: Boolean = true, initialTargetFps: Int = sourceFps * 2,
    initialPause: FrameGenerationPhase? = if (initialTargetFps <= sourceFps) FrameGenerationPhase.WAITING_DISPLAY else null,
    adaptiveCadence: Boolean = false, private val detectSource: Boolean = false,
    private val multiplier: GenerationMultiplier = GenerationMultiplier.X200): VideoSink,AutoCloseable {
    @Volatile internal var activeSourceFps = sourceFps
        private set
    @Volatile private var displayTarget = initialTargetFps.coerceIn(sourceFps, sourceFps * 2)
    @Volatile private var displayPause = initialPause
    private var requestedTarget = displayTarget
    private var requestedPause = initialPause
    private var pausedSinceNs: Long? = null
    private val fractional get() = multiplier == GenerationMultiplier.X150 ||
        (multiplier == GenerationMultiplier.AUTO && thermalSearch)
    internal val targetFps: Int get() = when {
        !enabled || displayPause != null -> activeSourceFps
        activeSourceFps == 30 -> minOf(displayTarget, if (fractional || thermalBudget.moderate) 45 else 60)
        fractional -> minOf(displayTarget, 90)
        else -> displayTarget
    }
    private var lastSubmissionNs = 0L
    private var mildPressureMs = 0L
    // Measured at submission to WebRTC, not display scanout or input latency.
    private var originalArrivalNs = 0L
    private var queueDelayNs = 0L
    private val originalDelays = LongArray(64)
    private val queueDelays = LongArray(originalDelays.size)
    @Volatile private var queueP95Ms: Double? = null
    private var originalSamples = 0
    private var originalIndex = 0
    @Volatile private var originalP95Ms: Double? = null
    private var expectedMidpointNs = 0L
    private var lastTimelyNs = 0L
    private var recoveryMs = 0L
    private var recoveryWindowMs = 12_000L
    private var observedMisses = 0L
    private var observedReplacements = 0L
    private var observedBacklogSkips = 0L
    @Volatile private var workloadRecoveries = 0
    @Volatile private var plannedPasses = 0L
    private val lock=Any()
    // Ownership transfers under lock. The GL thread can also check for pressure
    // without blocking the decoder callback or touching the pending buffer.
    @Volatile private var pending: VideoFrame?=null
    private var pendingAt=0L
    private var queued=false
    private var held: VideoFrame?=null
    private var heldArrivalNs = 0L
    private var heldQueueNs = 0L
    private var heldDue=0L
    private var backend: MotionInterpolationBackend?=null
    private var protectionOverride: Int?=null
    private var retiring=0
    private var schedulerClosed=false
    private val cadence = ContentFrameCadence(sourceFps, adaptiveCadence, detectSource)
    private val nativeThirtyCadence = NativeThirtyCadence()
    private var timingTimestampNs = 0L
    private var nativeThirtyPath = false
    private var consecutiveNativeMisses = 0
    private val variableCadence = adaptiveCadence || detectSource
    private val adaptive get() = variableCadence && activeSourceFps == 60
    private var movingPair = false
    private var consecutiveLate = 0
    private var retryingOverload = false
    @Volatile private var overloadRests = 0L
    @Volatile private var thermalSkips = 0L
    private val probeGate = FrameSignatureProbeGate()
    private val waiting get() = if (activeSourceFps == 60) FrameGenerationPhase.WAITING_60 else FrameGenerationPhase.WAITING
    private val workBudgetMs get() = if (activeSourceFps == 60) minOf(8.0, 600.0 / targetFps) else 8.0
    @Volatile private var closed=false
    @Volatile private var enabled=eligible
    internal val acceptingGeneration get() = enabled && !closed
    @Volatile private var phase = when {
        !eligible -> FrameGenerationPhase.UNSUPPORTED
        initialPause != null -> initialPause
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
    private val synthesisBudget = SynthesisBudget(HANDOFF_MARGIN_NS)
    @Volatile private var budgetSkips = 0L
    private val thermalBudget = MotionThermalBudget()
    @Volatile private var thermalSearch = false
    @Volatile private var reducedSearch: Boolean? = null
    private var appliedThermalSearch = false
    @Volatile private var idleSkips = 0L
    @Volatile private var overloadSkips = 0L
    private var retryAtNs = 0L
    @Volatile private var signatureProbes = 0L
    @Volatile private var gpuCadenceFrames = 0L
    @Volatile private var preservedOriginals = 0L
    @Volatile private var synthesisMisses = 0L
    @Volatile private var latePairs = 0L
    @Volatile private var unavailablePairs = 0L
    @Volatile private var skippedLatePairs = 0L
    @Volatile private var timingSkips = 0L
    @Volatile private var backlogSkips = 0L
    @Volatile private var backlogDiscards = 0L
    @Volatile private var bypassedProbes = 0L
    @Volatile private var arrivalTimedFrames = 0L
    @Volatile private var workloadReductions = 0
    private var usingArrivalTime: Boolean? = null
    private var samples=0;private var at=0;private var warmup=0
    private var lastTimestamp=Long.MIN_VALUE
    private var lastObservation=0L;private var observedDraws=0L;private var observedSent=0L;private var observedGenerated=0L;private var slowMs=0L
    private val present=Runnable {
        val frame=held;held=null;heldDue=0
        if(frame!=null)try { deliver(frame,false,heldArrivalNs,heldQueueNs) }finally { frame.release() }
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
    internal fun updateThermalBudget(status: Int?, protection: Boolean, nowMs: Long) {
        thermalSearch = thermalBudget.observe(status,protection,nowMs)
    }

    internal fun updatePerformanceProtection(enabled: Boolean) {
        if (suspendOnPerformance == enabled) return
        suspendOnPerformance = enabled
        if (!enabled) scheduler.post(Runnable {
            if (acceptingGeneration && phase == FrameGenerationPhase.PROTECTED) {
                retryAtNs = 0L
                phase = displayPause ?: waiting
            }
        }, 0)
    }

    internal fun updateDisplayTarget(fps: Int, pause: FrameGenerationPhase? =
        if (fps <= sourceFps) FrameGenerationPhase.WAITING_DISPLAY else null) {
        if (!acceptingGeneration) return
        val next = fps.coerceIn(sourceFps, sourceFps * 2)
        // Called by the UI display listener and the once-per-second statistics loop.
        if (requestedTarget == next && requestedPause == pause) return
        requestedPause = pause
        requestedTarget = next
        scheduler.post(Runnable {
            if (!acceptingGeneration || (displayTarget == next && displayPause == pause)) return@Runnable
            flushHeld(true)
            displayTarget = next
            if (pause == null) pausedSinceNs = null
            else if (displayPause == null && backend != null) pausedSinceNs = scheduler.nowNs()
            displayPause = pause
            resetCredit()
            movingPair = false
            consecutiveLate = 0
            lastSubmissionNs = 0L
            resetPacing()
            submittedRate = null
            generatedRate = null
            drawRate = null
            lastObservation = 0
            finishDelayWindow(false)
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
            phase = pause ?: waiting
            reason = if (pause != null) "generation paused: $pause" else "display rate changed"
        }, 0)
    }

    // An alternating 16/17 ms stream earns a full display slot across two
    // originals. Capping each interval independently loses the 17 ms surplus.
    // Keep the two limits separately. Never bank a second half-rate slot.
    private val halfRate get() = fractional && activeSourceFps == 60 && targetFps == 90
    private var extraCredit = 0L
    private var halfRateCredit = 0L
    private var intervalJitterNs = 0L

    private val arrivalClock = MotionArrivalClock()
    private var followMidpoint = false
    private val localAlternatingHalfRate get() =
        halfRate && usingArrivalTime == true && arrivalClock.symmetricPair

    private fun resetCredit() {
        arrivalClock.reset()
        followMidpoint = false
        extraCredit = 0L
        halfRateCredit = 0L
        intervalJitterNs = 0L
    }

    private fun displayCredit(intervalNs: Long): Long {
        val available = intervalNs * targetFps - 1_000_000_000L
        return extraCredit + if (fractional && !halfRate) minOf(500_000_000L, available + 100L) else available
    }

    private fun projectedCredit(intervalNs: Long): Long {
        val budget = displayCredit(intervalNs)
        return if (halfRate) minOf(halfRateCredit + 500_000_000L, budget) else budget
    }

    private fun accrue(intervalNs: Long, cap: Long) {
        extraCredit = displayCredit(intervalNs).coerceIn(-1_000_000_000L, cap)
        if (halfRate) {
            halfRateCredit = minOf(1_000_000_000L, halfRateCredit + 500_000_000L)
            intervalJitterNs += (abs(intervalNs - 16_666_667L) - intervalJitterNs) / 8
        } else {
            halfRateCredit = 0L
            intervalJitterNs = 0L
        }
    }

    // Quantized 16/17 ms timestamps and callback jitter can otherwise alternate
    // adjacent extras and empty slots. Center the decision between the two
    // nominal pairs. Subtract the full slot on use, including any borrowed time.
    private fun slotThreshold() = if (adaptive || halfRate)
        1_000_000_000L - (targetFps - activeSourceFps) * 8_333_333L else 999_900_000L

    private fun resetPacing() {
        synthesisBudget.clear()
        expectedMidpointNs = 0L
        lastTimelyNs = 0L
        recoveryMs = 0L
        retryAtNs = 0L
        retryingOverload = false
    }

    private fun originalDue(arrival: Long, afterMidpoint: Boolean): Long {
        val period = 1_000_000_000L / targetFps
        // A more regular 1.5x sequence should not amplify decoder jitter.
        // Shorten both residence limits in proportion to measured variation.
        val cap = if (halfRate)
            HIGH_HOLD_LIMIT_NS - minOf(intervalJitterNs * 2, period / 8) else HIGH_HOLD_LIMIT_NS
        val latest = minOf(arrival + cap, lastSubmissionNs + period)
        if (!adaptive) return latest
        if (!afterMidpoint) {
            if (expectedMidpointNs == 0L) return latest
            // At 90 Hz the next slot after a pair belongs to an unpaired
            // original. Do not copy the previous timer's lateness into it.
            val ideal = expectedMidpointNs
            expectedMidpointNs += period
            if (followMidpoint) {
                followMidpoint = false
                if (targetFps == 90 && arrivalClock.uneven) return unpairedDue(arrival, period, ideal)
            }
            // A lone original needs no full pair's worth of residence.
            // With a local clock a short callback can precede a long one.
            val limit = if (halfRate) {
                val reserve = if (usingArrivalTime == true) minOf(intervalJitterNs / 4, period / 12) else 0L
                minOf(latest, arrival + period * 3 / 4, lastSubmissionNs + period - reserve)
            } else latest
            val due = ideal.coerceIn(minOf(limit, lastSubmissionNs + period * 3 / 4), limit)
            if (localAlternatingHalfRate && arrival < arrivalClock.predictedNs) {
                // At 90 Hz, do not pull this lone early original forward by
                // the entire advance of its predecessor. Keep its residence
                // below a full period and within the usual high-rate cap.
                val work = arrivalClock.meanWorkNs
                // Allow at most a normal pair's residence. Also reserve the
                // measured cost of the next draw, less a timer tick because
                // the local scheduler always rounds the delay down.
                val normalPair = period * 2 / 3 + work - arrivalClock.spreadNs
                val capNs = minOf(normalPair, period - work + 1_000_000L)
                return minOf(due + period / 8, arrival + maxOf(period * 3 / 4, capNs))
            }
            return due
        }
        lastTimelyNs = lastSubmissionNs
        // Correct a late midpoint over the adjacent gaps instead of propagating
        // its entire delay to the decoder's original. Ignore discontinuities.
        val drift = lastSubmissionNs - expectedMidpointNs
        val error = if (expectedMidpointNs != 0L && drift in -period..period) drift else 0L
        followMidpoint = targetFps == 90 && arrivalClock.uneven &&
            (usingArrivalTime == false || (halfRate && intervalJitterNs > 1_800_000L))
        if (targetFps == 120 && arrivalClock.uneven) return doubleRateDue(arrival, period, error)
        if (followMidpoint) {
            expectedMidpointNs = lastSubmissionNs + 2 * period - error * 7 / 8
            return pairedDue(arrival, period, error)
        }
        expectedMidpointNs = lastSubmissionNs + 2 * period - error * 3 / 4
        // Use a smaller correction on the noisier local clock, where the
        // timer is already rounded down. Preserve at least 2/3 of a slot.
        val shorten = if (halfRate) {
            // With media timestamps, share a quarter of the measured phase
            // error with this gap. Early extras may give back the advance,
            // but cannot push the original beyond its existing limit.
            val advance = if (usingArrivalTime == true) intervalJitterNs * 5 / 2
                else intervalJitterNs * 18 / 5 + error / 4
            advance.coerceIn(0L, period / 3)
        } else 0L
        return minOf(latest, lastSubmissionNs + period - maxOf(shorten, error.coerceAtLeast(0L) / 2))
    }

    // One extra, its original, then an unpaired original. Share a late
    // midpoint's drift across those gaps instead of pushing both originals
    // back. Without media time, cap the first wait by recent work as well.
    private fun pairedDue(arrival: Long, period: Long, error: Long): Long {
        val local = usingArrivalTime == true
        val advance = when {
            !halfRate -> arrivalClock.meanWorkNs / 3 + error / 2
            local -> period / 3 + (arrival - arrivalClock.predictedNs) / 4
            else -> period / 6 + error / 2
        }
        val limit = when {
            !halfRate -> HIGH_HOLD_LIMIT_NS - period / 16
            local -> minOf(period * 9 / 10, period / 2 + arrivalClock.meanWorkNs * 2)
            else -> HIGH_HOLD_LIMIT_NS - period / 8
        }
        return minOf(arrival + limit, lastSubmissionNs + period - advance.coerceIn(0L, period / 2))
    }

    private fun unpairedDue(arrival: Long, period: Long, ideal: Long): Long {
        // Anchor to the next slot instead of copying the first original's
        // early release. Keep the gap within a quarter of a display tick
        // whenever the arrival deadline permits it.
        val local = usingArrivalTime == true
        val predicted = when {
            !halfRate -> ideal - period / 10
            local -> {
                // Do not advance both originals when a pair arrives early.
                // A late callback still repays half its delay in this slot.
                val late = (arrival - arrivalClock.predictedNs).coerceAtLeast(0L)
                arrivalClock.predictedNs + period * 5 / 12 - late / 2
            }
            else -> ideal - period / 7
        }
        val limit = when {
            !halfRate -> period
            local -> period * 3 / 4
            else -> period * 13 / 16
        }
        val end = minOf(arrival + limit, lastSubmissionNs + period * 5 / 4)
        return predicted.coerceIn(minOf(end, lastSubmissionNs + period * 3 / 4), end)
    }

    // The only retained frame is still the original. Split the phase error
    // between its two adjacent gaps, bounded by measured work and the normal
    // residence cap. Pending input continues to bypass the timer.
    private fun doubleRateDue(arrival: Long, period: Long, error: Long): Long {
        expectedMidpointNs = lastSubmissionNs + 2 * period - error * 7 / 8
        val thirty = activeSourceFps == 30
        val local = usingArrivalTime == true
        val work = arrivalClock.meanWorkNs
        val spread = arrivalClock.spreadNs
        val phase = if (thirty) error else
            (lastSubmissionNs - arrivalClock.predictedNs - work).coerceIn(-period, period)
        val advance = when {
            thirty -> work / 6
            local -> period / 16
            else -> period / 11
        }
        val margin = when {
            thirty -> spread * 5 / 4
            local -> spread
            else -> spread - 500_000L // nearest-ms timer can round upward
        }
        val cap = if (thirty) THIRTY_HOLD_LIMIT_NS else HIGH_HOLD_LIMIT_NS
        // An early midpoint followed by an early original can leave an
        // oversized gap. Absorb at most half a timer tick, but never extend
        // that correction into the last millisecond of the 30 Hz budget.
        val budget = period + work + margin
        val slack = if (thirty && phase < -period / 8) {
            (cap - 1_500_000L - budget).coerceIn(0L, 500_000L)
        } else 0L
        val end = arrival + minOf(budget + slack, cap)
        return minOf(end, lastSubmissionNs + period - (phase / 2 + advance).coerceIn(-period / 4, period / 2))
    }

    // On a long callback the next midpoint is likely early. Share the
    // compression of that interval instead of bunching both submissions
    // together. Never delay the paired original or schedule another timer.
    private fun adjustForAlternatingArrivals(due: Long, arrival: Long): Long {
        if (!arrivalClock.symmetricPair) return due
        val period = 1_000_000_000L / targetFps
        val advance = when {
            localAlternatingHalfRate && arrival > arrivalClock.predictedNs -> period * 3 / 8
            targetFps == 2 * activeSourceFps -> arrivalClock.doubleRateAdvance(period)
            else -> 0L
        }
        return if (advance > 0L) minOf(due, lastSubmissionNs + period - advance) else due
    }

    private fun nativeDue(arrival: Long): Long {
        val latest = minOf(arrival + THIRTY_HOLD_LIMIT_NS, lastSubmissionNs + 16_666_667L)
        if (targetFps != 60) return latest
        val drift = lastSubmissionNs - expectedMidpointNs
        val error = if (expectedMidpointNs != 0L && drift in -16_666_667L..16_666_667L) drift else 0L
        if (arrivalClock.uneven && arrivalClock.meanWorkNs > 2_000_000L) {
            return doubleRateDue(arrival, 16_666_667L, error)
        }
        expectedMidpointNs = lastSubmissionNs + 33_333_333L - error * 7 / 8
        return minOf(latest, lastSubmissionNs + 16_666_667L - error.coerceAtLeast(0L) / 2)
    }

    private fun needsMidpoint(intervalNs: Long): Boolean {
        if (activeSourceFps == 30 && targetFps == 60) return true
        // Reserve one slot for each original. A 61 fps input leaves 29 slots/s at 90 Hz.
        // Keep at most one spare slot and allow for nanosecond rounding of 1/60 s.
        accrue(intervalNs, 2_000_000_000L)
        if (extraCredit < slotThreshold() || (halfRate && halfRateCredit < 1_000_000_000L)) return false
        halfRateCredit = 0
        extraCredit = (extraCredit - 1_000_000_000L).coerceAtMost(1_000_000_000L)
        return true
    }

    // At a thermal cap of 68 or 75 Hz some originals cannot belong to
    // either adjacent midpoint. Only skip a copy if even a 20 ms next
    // interval would leave us short of a slot. Keep the presentation clock.
    private fun canOmitCopy(interval: Long, start: Long): Boolean {
        if (!thermalSearch || !adaptive || targetFps !in 61..75 ||
            interval !in 14_500_000L..18_500_000L || !cadence.steadyMotion ||
            lastTimelyNs == 0L || start - lastTimelyNs !in 0L..60_000_000L ||
            pending != null || consecutiveLate != 0) return false
        val next = ContentFrameCadence.FAST_INTERVAL_NS.last * targetFps - 1_000_000_000L
        return projectedCredit(interval) + next + 100L < slotThreshold()
    }

    private fun plannedOriginal(frame: VideoFrame, arrival: Long, interval: Long) {
        accrue(interval, 1_000_000_000L)
        plannedPasses++
        holdOriginal(frame, originalDue(arrival, afterMidpoint = false))
    }

    private fun highRateWindowNs() = minOf(1_000_000_000L / targetFps, HIGH_HOLD_LIMIT_NS)

    private fun holdOriginal(frame: VideoFrame, due: Long, roundDown: Boolean = false) {
        val now = scheduler.nowNs()
        val remaining = due - now
        // Without media timestamps, round toward the current callback instead
        // of borrowing time from the next decoder buffer.
        val delayMs = if (roundDown || (adaptive && usingArrivalTime == true)) remaining / 1_000_000L
            else (remaining + 499_999L) / 1_000_000L
        val boundedMs = if (adaptive)
            minOf(delayMs, (originalArrivalNs + HIGH_HOLD_LIMIT_NS - now) / 1_000_000L) else delayMs
        if (pending != null || remaining <= 0 || (adaptive && boundedMs <= 0)) return deliver(frame, false)
        frame.retain()
        held = frame
        heldArrivalNs = originalArrivalNs
        heldQueueNs = queueDelayNs
        heldDue = due
        scheduler.post(present, boundedMs)
    }

    private fun reduceWorkload(cause: String): Boolean {
        if (backend?.reduceWorkload() != true) return false
        workloadReductions++
        if (workloadRecoveries > 0) recoveryWindowMs = minOf(60_000L, recoveryWindowMs * 2)
        resetWorkWindow()
        reason = "$cause; retrying with lighter interpolation"
        return true
    }

    private fun pauseForPerformance(cause: String) {
        flushHeld(true)
        backend?.reset()
        resetWorkWindow()
        nativeThirtyCadence.reset()
        nativeThirtyPath = false
        timingTimestampNs = 0L
        retryAtNs = scheduler.nowNs() + 2_000_000_000L
        phase = FrameGenerationPhase.PROTECTED
        reason = "$cause; retry after 2 s"
    }

    private fun resetWorkWindow() {
        resetPacing()
        movingPair = false
        consecutiveLate = 0
        mildPressureMs = 0
        resetCredit()
        cadence.reset()
        probeGate.reset()
        consecutiveNativeMisses = 0
        samples = 0
        warmup = 0
        at = 0
        slowMs = 0
        phase = waiting
        workMeanMs = 0.0
        workP95Ms = 0.0
    }
    private fun flushHeld(show: Boolean){
        scheduler.remove(present);val old=held;held=null;heldDue=0
        if(old!=null)try { if(show)deliver(old,false,heldArrivalNs,heldQueueNs) else expired++ }finally { old.release() }
    }

    // Same originals, two overlapping intervals. Queue time is part of submission time.
    private fun finishDelayWindow(report: Boolean) {
        if (report && originalSamples > 0) {
            val p95 = ((originalSamples - 1) * .95).toInt()
            java.util.Arrays.sort(originalDelays, 0, originalSamples)
            java.util.Arrays.sort(queueDelays, 0, originalSamples)
            originalP95Ms = originalDelays[p95] / 1e6
            queueP95Ms = queueDelays[p95] / 1e6
        } else {
            originalP95Ms = null
            queueP95Ms = null
        }
        originalSamples = 0
        originalIndex = 0
    }

    private fun deliver(frame: VideoFrame, synthetic: Boolean, arrival: Long = originalArrivalNs, queuedNs: Long = queueDelayNs) {
        if(closed||(synthetic&&frame.timestampNs>0&&lastTimestamp>0&&frame.timestampNs<=lastTimestamp))return
        lastSubmissionNs = scheduler.nowNs()
        target.onFrame(frame);lastTimestamp=frame.timestampNs
        if (synthetic) {
            generated++
            arrivalClock.submitted(lastSubmissionNs - arrival, usingArrivalTime == true)
        } else {
            real++
            if (enabled && targetFps > activeSourceFps) {
                originalDelays[originalIndex] = (lastSubmissionNs - arrival).coerceAtLeast(0L)
                queueDelays[originalIndex] = queuedNs
                originalIndex = (originalIndex + 1) % originalDelays.size
                originalSamples = minOf(originalSamples + 1, originalDelays.size)
            }
        }
    }
    private fun drainLatest(){
        val input: VideoFrame;val arrival: Long
        synchronized(lock){queued=false;input=pending ?: return;pending=null;arrival=pendingAt}
        var frame = input
        try {
            if(closed)return
            if (!enabled) { flushHeld(true); deliver(frame,false); return }
            val started = scheduler.nowNs()
            if (held != null && (activeSourceFps == 60 || started >= heldDue)) flushHeld(true)
            originalArrivalNs = arrival
            queueDelayNs = (started - arrival).coerceAtLeast(0L)
            if (targetFps != activeSourceFps && scheduler.nowNs() - arrival > MAX_INPUT_AGE_NS) {
                resetPacing()
                resetCredit()
                movingPair = false
                flushHeld(true)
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
                    resetPacing()
                    resetCredit()
                    lastTimestamp = Long.MIN_VALUE
                    if (targetFps > activeSourceFps) {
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
            if (displayPause != null) { deliver(frame, false); return }
            // At the workload floor, stop retrying every pair for a short
            // interval if no recent scheduled attempt met its deadline.
            if (arrival < retryAtNs) {
                overloadSkips++
                deliver(frame,false)
                return
            }
            if (!probeGate.shouldProbe(frame.timestampNs)) {
                if (probeGate.primingStill) {
                    idleSkips++
                    preservedOriginals++
                }
                bypassedProbes++
                deliver(frame,false)
                return
            }
            val plannedRate = targetFps
            if ((adaptive && (plannedRate == 90 || plannedRate == 120)) ||
                (activeSourceFps == 30 && plannedRate == 60)) {
                arrivalClock.observe(arrival, activeSourceFps, plannedRate)
            }
            val start=scheduler.nowNs()
            val engine=backend ?: backendFactory().also { backend=it;protectionOverride?.let(it::updateProtection) }
            val thermal = thermalSearch
            if (appliedThermalSearch != thermal) {
                engine.setThermalSearchLimit(thermal)
                appliedThermalSearch = thermal
                synthesisBudget.clear()
            }
            val nativeBackend = if (detectSource || activeSourceFps == 30) engine as? NativeThirtyMotionBackend else null
            val intervalNs = frame.timestampNs - timingTimestampNs
            timingTimestampNs = frame.timestampNs
            val useGpuCadence = nativeBackend != null && nativeThirtyCadence.observe(intervalNs, useArrival)
            if (nativeThirtyPath != useGpuCadence) {
                flushHeld(true)
                nativeThirtyPath = useGpuCadence
                expectedMidpointNs = 0L
                synthesisBudget.clear()
                engine.reset()
                cadence.reset()
                probeGate.reset()
                consecutiveNativeMisses = 0
                samples = 0
                at = 0
            }
            if (!detectSource && nativeBackend != null && !useGpuCadence && intervalNs !in ContentFrameCadence.FAST_INTERVAL_NS) {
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
            if (!useGpuCadence && canOmitCopy(intervalNs, start)) {
                engine.reset()
                cadence.omitUnpaired(frame.timestampNs)
                movingPair = false
                thermalSkips++
                plannedOriginal(frame,arrival,intervalNs)
                return
            }
            var identicalProbe = false
            var decision = if (useGpuCadence && nativeBackend != null) {
                gpuCadenceFrames++
                val ready = nativeBackend.prepareNativeThirty(frame)
                ContentFrameCadence.Decision(
                    if (ready && !nativeCatchUp) ContentFrameCadence.Action.INTERPOLATE else ContentFrameCadence.Action.PASS,
                    intervalNs
                )
            } else {
                signatureProbes++
                // After a missed deadline, check the next signature and budget before
                // drawing speculatively again. A timely pair restores normal overlap.
                val planAhead = adaptive && targetFps > activeSourceFps && movingPair && consecutiveLate == 0 &&
                    intervalNs in 10_000_000L..27_000_000L &&
                    projectedCredit(intervalNs) >= slotThreshold() && start - arrival < highRateWindowNs() - HANDOFF_MARGIN_NS &&
                    pending == null
                val signature = if (planAhead) engine.prepareExpectedPair(frame) else engine.prepare(frame)
                identicalProbe = probeGate.primingStill && cadence.identicalIdleProbe(signature)
                cadence.observe(frame.timestampNs, signature, arrivalTimed = useArrival)
            }
            if (detectSource) {
                val rate = if (useGpuCadence) 30 else cadence.detectedFps
                if (rate != activeSourceFps) {
                    // Commit a new reference. Never interpolate across a cadence transition.
                    flushHeld(true)
                    activeSourceFps = rate
                    finishDelayWindow(false)
                    resetCredit()
                    resetPacing()
                    probeGate.reset()
                    warmup = 0
                    samples = 0
                    at = 0
                    decision = decision.copy(action = ContentFrameCadence.Action.PASS, carryTiming = false)
                }
                if (targetFps <= activeSourceFps && decision.action == ContentFrameCadence.Action.INTERPOLATE)
                    decision = decision.copy(action = ContentFrameCadence.Action.PRESERVE)
            }
            movingPair = decision.action == ContentFrameCadence.Action.INTERPOLATE
            if (!movingPair && decision.action != ContentFrameCadence.Action.PRIME) {
                expectedMidpointNs = 0L
                synthesisBudget.clear()
                consecutiveLate = 0
            }
            when(decision.action){
                ContentFrameCadence.Action.PRIME -> {
                    engine.commit()
                    plannedOriginal(frame,arrival,decision.intervalNs)
                }
                ContentFrameCadence.Action.RESET -> {
                    flushHeld(true)
                    resetCredit()
                    lastTimestamp = Long.MIN_VALUE
                    engine.commit()
                    deliver(frame, false)
                    if (!probeGate.primingStill) {
                        phase = waiting
                        reason = "history reset/cut"
                    }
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
                        accrue(decision.intervalNs, 2_000_000_000L)
                    } else if (adaptive) resetCredit()
                    flushHeld(true)
                    engine.commit()
                    deliver(frame, false)
                    if (nativeCatchUp) reason = "irregular arrival; original frame preserved"
                    else {
                        phase = waiting
                        reason = "waiting for distinct frames in the $activeSourceFps fps mode"
                    }
                }
                ContentFrameCadence.Action.DUPLICATE -> {duplicates++;reason="alternating duplicate pattern; estimated 30 fps content"}
                ContentFrameCadence.Action.INTERPOLATE -> {
                    if(held!=null){
                        timingSkips++
                        flushHeld(true);engine.commit();cadence.reset();deliver(frame,false);reason="arrival too early; reset"
                    } else if (!needsMidpoint(decision.intervalNs)) {
                        // Keep this original on the presentation clock and in motion history.
                        // Bound its residence well below the next input interval.
                        engine.commit()
                        plannedPasses++
                        holdOriginal(frame, originalDue(arrival, afterMidpoint = false))
                    } else {
                        val middle=frame.timestampNs-decision.intervalNs/2
                        val presentationInterval = if (useGpuCadence && useArrival) NativeThirtyCadence.NOMINAL_INTERVAL_NS
                            else decision.intervalNs
                        val deadline = arrival + when {
                            activeSourceFps == 60 -> highRateWindowNs()
                            else -> presentationInterval / 2
                        }
                        // Use the same handoff margin before and after synthesis at every rate.
                        // Commit even on a skip: GLES must finish reading the decoder texture.
                        val latest = deadline - HANDOFF_MARGIN_NS
                        val beforeDraw = scheduler.nowNs()
                        val tooLate = beforeDraw > latest
                        val skipForQueue = !tooLate && pending != null
                        // A slow texture copy can exhaust the slot even with
                        // an empty queue. At native 30 only extend the check
                        // while the original can still land within 1.5 slots
                        // of its predecessor. A slow copy on an otherwise
                        // clear path may consume 4/5 of a midpoint slot.
                        val nativeCopyLimit = if (queueDelayNs < HANDOFF_MARGIN_NS)
                            presentationInterval * 2 / 5 else presentationInterval / 3
                        val earlyNative = useGpuCadence && targetFps == 60 &&
                            beforeDraw - lastSubmissionNs <= NATIVE_GAP_LIMIT_NS &&
                            beforeDraw - arrival <= nativeCopyLimit
                        val doubleRate = adaptive && targetFps == 120
                        val skipForBudget = !tooLate && !skipForQueue &&
                            (earlyNative || queueDelayNs >= HANDOFF_MARGIN_NS || doubleRate) &&
                            synthesisBudget.shouldSkip(latest - beforeDraw, earlyNative, doubleRate)
                        val midpoint = if (tooLate || skipForQueue || skipForBudget || closed) MotionFrameResult.Unavailable
                            else engine.interpolate(middle)
                        if (midpoint is MotionFrameResult.Generated)
                            synthesisBudget.record(scheduler.nowNs() - beforeDraw)
                        try {
                            engine.commit()
                        } catch (error: Exception) {
                            (midpoint as? MotionFrameResult.Generated)?.frame?.release()
                            throw error
                        }
                        if (skipForBudget) {
                            budgetSkips++
                            timingSkips++
                            movingPair = false
                            expectedMidpointNs = 0L
                            // Use the missed extra's slot for the original. Sending
                            // both originals back to back causes a second long gap.
                            // Never extend past the earliest measured synthesis cost.
                            when {
                                doubleRate -> holdOriginal(frame,
                                    minOf(deadline, lastSubmissionNs + DOUBLE_RATE_GAP_NS), roundDown = true)
                                adaptive -> holdOriginal(frame, deadline, roundDown = true)
                                earlyNative -> holdOriginal(frame,
                                    minOf(deadline, lastSubmissionNs + NATIVE_GAP_LIMIT_NS), roundDown = true)
                                else -> deliver(frame, false)
                            }
                            phase = FrameGenerationPhase.ORIGINAL
                            reason = "short synthesis window; prioritizing original"
                        } else if (midpoint == MotionFrameResult.PreserveOriginal) {
                            synthesisBudget.clear()
                            expectedMidpointNs = 0L
                            preservedOriginals++
                            consecutiveNativeMisses = 0
                            deliver(frame, false)
                            phase = FrameGenerationPhase.ORIGINAL
                            reason = "still scene or cut; original frame preserved"
                        } else {
                            val synthesized = (midpoint as? MotionFrameResult.Generated)?.frame
                            if (skipForQueue || (synthesized != null && pending != null)) {
                                if (synthesized != null) {
                                    synthesized.release()
                                    backlogDiscards++
                                }
                                backlogSkips++
                                timingSkips++
                                expectedMidpointNs = 0L
                                movingPair = false
                                deliver(frame, false)
                                phase = FrameGenerationPhase.ORIGINAL
                                reason = "newer input queued; prioritizing original"
                            } else if(synthesized==null||scheduler.nowNs()>latest){
                                synthesized?.release()
                                expired++
                                synthesisMisses++
                                expectedMidpointNs = 0L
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
                                if (adaptive && ++consecutiveLate % (if (retryingOverload) 2 else 4) == 0 &&
                                    !reduceWorkload("repeated high-rate midpoint misses") &&
                                    (consecutiveLate >= 12 || retryingOverload)) {
                                    // A repeated failure at the workload floor merits only
                                    // two probes per retry. Do not lengthen the rest or
                                    // interpolate across the gap. A good pair clears it.
                                    engine.reset()
                                    resetWorkWindow()
                                    retryingOverload = true
                                    overloadRests++
                                    retryAtNs = scheduler.nowNs() + 120_000_000L
                                    phase = FrameGenerationPhase.LATE
                                    reason = "synthesis overloaded; originals only until next probe"
                                }
                            }else{
                                consecutiveNativeMisses = 0
                                consecutiveLate = 0
                                retryingOverload = false
                                try {deliver(synthesized,true)}finally{synthesized.release()}
                                // Space the pair from actual synthesis completion. Limit the extra
                                // wait so a decoder texture is returned before the next normal input.
                                val due = when {
                                    activeSourceFps == 60 -> originalDue(arrival, afterMidpoint = true)
                                    useGpuCadence -> nativeDue(arrival)
                                    else -> deadline
                                }
                                holdOriginal(frame, adjustForAlternatingArrivals(due, arrival))
                                phase=FrameGenerationPhase.ACTIVE;reason="motion-compensated interpolation"
                            }
                        }
                    }
                }
            }
            if (activeSourceFps == 60 && probeGate.observeStill(decision, identicalProbe)) {
                engine.reset()
                cadence.reset()
                resetPacing()
                resetCredit()
                phase = FrameGenerationPhase.ORIGINAL
                reason = "still image; sparse motion probes"
            } else if (probeGate.observe(decision.uniqueFastFrame && (!detectSource || targetFps <= activeSourceFps))) {
                engine.reset()
                cadence.reset()
                reason = "full-rate source; signature probes paused"
            }
            val ms=(scheduler.nowNs()-start)/1e6
            if(targetFps > activeSourceFps && ++warmup>24){
                work[at]=ms;at=(at+1)%work.size;samples=minOf(samples+1,work.size)
                var sum = 0.0
                for (index in 0 until samples) sum += work[index]
                workMeanMs = sum / samples
                workP95Ms = motionP95(work,samples)
                val missedDeadlines = useGpuCadence && consecutiveNativeMisses >= 6
                // A timely pair above the soft CPU budget is not a dropped frame.
                // Keep full search and texture size while meeting the hard deadline.
                val timely = adaptive && lastTimelyNs != 0L && start - lastTimelyNs < 500_000_000L &&
                    workP95Ms <= (highRateWindowNs() - HANDOFF_MARGIN_NS) / 1e6
                val overBudget = workP95Ms > workBudgetMs && !timely
                if (samples >= 12 && (overBudget || missedDeadlines || ms > 100)) {
                    val cause = if (missedDeadlines) "repeated synthesis deadline misses" else "processing budget exceeded"
                    val reduced = (ms <= 100 || !suspendOnPerformance) && reduceWorkload(cause)
                    if (suspendOnPerformance && !reduced && (!useGpuCadence || missedDeadlines || ms > 100)) {
                        pauseForPerformance(cause)
                    }
                    // For native 30 fps, meeting the midpoint deadline and keeping real-frame
                    // cadence are required. A P95 above the 8 ms target alone selects lower quality.
                }
            }
        }catch(error: Exception){
            errors++;enabled=false;phase=FrameGenerationPhase.ERROR;reason="fallback: ${error.javaClass.simpleName}"
            runCatching {flushHeld(true);deliver(frame,false)}.onFailure {close()};retireBackend()
        } finally {
            if (frame !== input) frame.release()
            input.release()
        }
    }
    /** Actual renderer draws, not generated submissions, detect downstream saturation. */
    fun observePresentation(draws: Long, nowMs: Long, foreground: Boolean = true,
                            allowRecovery: Boolean = true) {
        scheduler.post(Runnable {
            if(closed)return@Runnable
            // Reuse the statistics tick. Brief focus changes should not churn full-size textures.
            val pausedAt = pausedSinceNs
            if (pausedAt != null && displayPause != null && scheduler.nowNs() - pausedAt >= IDLE_TRIM_NS) {
                pausedSinceNs = null
                try {
                    backend?.trimIdleTextures()
                } catch (error: Exception) {
                    errors++
                    disable("texture retirement failed: ${error.javaClass.simpleName}", FrameGenerationPhase.ERROR)
                }
            }
            val sent=real+generated;val elapsed=nowMs-lastObservation
            finishDelayWindow(foreground && enabled && targetFps > activeSourceFps)
            if(lastObservation>0&&elapsed in 500..2000){
                val expected=sent-observedSent;val shown=draws-observedDraws
                submittedRate=expected.coerceAtLeast(0)*1000.0/elapsed
                drawRate=shown.takeIf { it>=0 }?.let { it*1000.0/elapsed }
                val generatedSinceLast = generated - observedGenerated
                generatedRate=generatedSinceLast.coerceAtLeast(0)*1000.0/elapsed
                slowMs = if (enabled && targetFps > activeSourceFps && foreground && generatedSinceLast > 0 && expected >= 10 &&
                    shown >= 0 && shown < expected * .85) slowMs + elapsed else 0
                // A smaller interpolation buffer can recover occasional renderer drops.
                // Mild pressure by itself never suspends generation.
                mildPressureMs = if (enabled && targetFps > activeSourceFps && foreground && generatedSinceLast >= 5 && expected >= 20 &&
                    shown >= 0 && shown < expected * .95) mildPressureMs + elapsed else 0
                // A transient stall must not leave the whole session at the lowest
                // quality. Require sustained headroom and real draws, never idle time.
                val canRestore = allowRecovery && !thermalSearch && foreground && enabled && targetFps > activeSourceFps &&
                    workloadReductions > workloadRecoveries && samples == work.size &&
                    workP95Ms < workBudgetMs * .70 && synthesisMisses == observedMisses &&
                    replaced == observedReplacements && backlogSkips == observedBacklogSkips && generatedSinceLast >= 5 &&
                    expected >= targetFps * elapsed * .0009 && shown >= expected * .98
                recoveryMs = if (canRestore) recoveryMs + elapsed else 0
                if (recoveryMs >= recoveryWindowMs && backend?.restoreWorkload() == true) {
                    workloadRecoveries++
                    resetWorkWindow()
                    reason = "sustained presentation headroom; restored interpolation quality"
                } else if (slowMs >= 2000) {
                    slowMs = 0
                    val cause = "renderer cadence budget exceeded"
                    if (!reduceWorkload(cause) && suspendOnPerformance) pauseForPerformance(cause)
                } else if (mildPressureMs >= 3000) {
                    mildPressureMs = 0
                    reduceWorkload("sustained renderer frame loss")
                }
            }else { submittedRate=null;drawRate=null;generatedRate=null;slowMs=0;mildPressureMs=0;recoveryMs=0 }
            observedMisses = synthesisMisses
            observedReplacements = replaced
            observedBacklogSkips = backlogSkips
            lastObservation=nowMs;observedDraws=draws;observedSent=sent;observedGenerated=generated
            reducedSearch = backend?.reducedSearchActive()
            backend?.let { backendInfo = runCatching { it.diagnostics() }.getOrDefault("") }
        },0)
    }
    internal fun sample(displayHz: Float?, thermalStatus: Int? = null) = GenerationSample(displayHz?.toDouble(), targetFps,
        reportedPhase(), generated, preservedOriginals, synthesisMisses,
        timingSkips, replaced, workloadReductions, workP95Ms.takeIf { it > 0.0 }, activeSourceFps, thermalStatus,
        latePairs, unavailablePairs, skippedLatePairs, originalSubmitP95Ms = originalP95Ms,
        workloadRecoveries = workloadRecoveries, originals = real, duplicates = duplicates,
        idleSkips = idleSkips, overloadSkips = overloadSkips, thermalSearch = thermalSearch, fastSearch = reducedSearch,
        inputFrames = incoming, queueP95Ms = queueP95Ms, backlogSkips = backlogSkips, backlogDiscards = backlogDiscards)

    private fun reportedPhase() = when {
        !enabled || targetFps == activeSourceFps -> phase
        phase==FrameGenerationPhase.ORIGINAL || phase==FrameGenerationPhase.PROTECTED -> phase
        (generatedRate ?: 0.0)>0 -> FrameGenerationPhase.ACTIVE
        phase==FrameGenerationPhase.ACTIVE && generatedRate==0.0 -> waiting
        else -> phase
    }
    fun snapshot()=FrameGenerationSnapshot(reportedPhase(),generated,submittedRate,drawRate,generatedRate)
    fun diagnostics()=String.format(Locale.US,"Frame generation: %s | enabled=%s | performance suspension=%s | input=%d real=%d generated=%d duplicate=%d replaced=%d expired=%d errors=%d | signature probes=%d bypassed=%d | idleSkips=%d overloadSkips=%d backlogSkips=%d backlogDiscards=%d overloadRests=%d thermalSkips=%d budgetSkips=%d | GPU cadence frames=%d | preserved originals=%d | synthesis misses=%d | late=%d (preparation=%d) unavailable=%d | arrival-timed frames=%d | workload reductions=%d recoveries=%d | GL work incl. waits mean/P95=%.2f/%.2f ms | target=%d fps planned passes=%d | counts are submissions, not physical FPS/input latency\n%s",
        reason,enabled,suspendOnPerformance,incoming,real,generated,duplicates,replaced,expired,errors,signatureProbes,bypassedProbes,idleSkips,overloadSkips,backlogSkips,backlogDiscards,overloadRests,thermalSkips,budgetSkips,gpuCadenceFrames,preservedOriginals,synthesisMisses,latePairs,skippedLatePairs,unavailablePairs,arrivalTimedFrames,workloadReductions,workloadRecoveries,workMeanMs,workP95Ms,targetFps,plannedPasses,backendInfo)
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
        const val HANDOFF_MARGIN_NS = 1_000_000L
        const val IDLE_TRIM_NS = 5_000_000_000L
        const val DOUBLE_RATE_GAP_NS = 12_500_000L // 1.5 display slots at 120 Hz
        const val NATIVE_GAP_LIMIT_NS = 25_000_000L // 1.5 display slots at 60 Hz
        const val THIRTY_HOLD_LIMIT_NS = 21_000_000L
        const val HIGH_HOLD_LIMIT_NS = 14_000_000L
        const val MAX_INPUT_AGE_NS = 50_000_000L
    }
}
