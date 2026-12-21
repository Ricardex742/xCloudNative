package com.xcloud.tclnative.renderer

import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import org.webrtc.VideoFrame
import org.webrtc.VideoSink
import java.util.Locale

// Some decoders truncate each interval separately to integer milliseconds.
// Accumulating 16 or 33 ms as an exact rate would drift by multiple slots.
private fun mediaInterval(stepNs: Long) = when (stepNs) {
    in 16_000_000L..17_000_000L -> 16_666_667L
    in 33_000_000L..34_000_000L -> 33_333_333L
    else -> stepNs
}

/** Estimates a local deadline from deltas only. A media timestamp has no local clock epoch. */
class FrameCadencePlanner {
    private val transit = LongArray(31)
    private val arrivals = ArrivalCadence()
    private var count = 0
    private var at = 0
    private var previousTime = Long.MIN_VALUE
    private var previousStamp = 0L
    private var estimatedPeriod = 0L
    private var variation = 0L
    private var offset = 0L

    fun schedule(timestampNs: Long, arrivalNs: Long): Long {
        val stamped = timestampNs > 0
        val elapsed = arrivalNs - previousTime
        val step = timestampNs - previousStamp
        val reset = previousTime == Long.MIN_VALUE || elapsed !in 0L..MAX_STEP_NS ||
            stamped != (previousStamp > 0) || (stamped && step !in 1L..MAX_STEP_NS)
        previousTime = arrivalNs
        previousStamp = timestampNs
        if (reset) {
            arrivals.reset()
            estimatedPeriod = 0
            resetTransit()
        }
        val period = if (stamped) {
            if (reset) return arrivalNs
            mediaInterval(step)
        } else {
            // With no WebRTC render timestamp, only infer a regular 30/60 Hz clock
            // from a window of arrivals. A single late frame cannot set the rate.
            val period = arrivals.observe(arrivalNs)
            if (period != estimatedPeriod) {
                estimatedPeriod = period
                resetTransit()
                return arrivalNs
            }
            if (period == 0L) return arrivalNs
            period
        }
        variation += elapsed - period
        transit[at] = variation
        at = (at + 1) % transit.size
        if (count < transit.size) count++
        // floor((count-1)*.95) is the second largest value for 2..21
        // samples and the third for 22..31. Ties are distinct samples.
        var minimum = Long.MAX_VALUE
        var largest = Long.MIN_VALUE
        var second = Long.MIN_VALUE
        var third = Long.MIN_VALUE
        for (i in 0 until count) {
            val value = transit[i]
            minimum = minOf(minimum, value)
            when {
                value >= largest -> { third = second; second = largest; largest = value }
                value >= second -> { third = second; second = value }
                value > third -> third = value
            }
        }
        val target = if (count <= 21) second else third
        offset = maxOf(target, offset - 500_000L)
        val headroom = period + minimum - variation - WAKE_MARGIN_NS
        // With an inferred cadence, keep the previous three millisecond hold
        // as an upper bound. Never add a fixed delay to punctual frames.
        val budget = if (stamped) MAX_DELAY_NS else 3_000_000L
        val delay = minOf(offset - variation, headroom, budget).coerceAtLeast(0)
        return arrivalNs + delay
    }

    private fun resetTransit() {
        count = 1
        at = 1
        transit[0] = 0L
        variation = 0L
        offset = 0L
    }

    companion object {
        const val MAX_DELAY_NS = 10_000_000L
        private const val WAKE_MARGIN_NS = 2_000_000L
        private const val MAX_STEP_NS = 200_000_000L
    }
}

private class ArrivalCadence {
    private val arrivals = LongArray(16)
    private var arrivalCount = 0
    private var arrivalAt = 0

    fun reset() {
        arrivalCount = 0
        arrivalAt = 0
    }

    fun observe(nowNs: Long): Long {
        val start = arrivals[arrivalAt]
        arrivals[arrivalAt] = nowNs
        arrivalAt = (arrivalAt + 1) % arrivals.size
        if (arrivalCount < arrivals.size) {
            arrivalCount++
            return 0L
        }
        val mean = (nowNs - start) / arrivals.size
        return when (mean) {
            in 15_500_000L..17_850_000L -> 16_666_667L
            in 31_000_000L..35_700_000L -> 33_333_333L
            else -> 0L
        }
    }
}

/** Choose a single limiter. Interpolated frames already have their own schedule. */
internal class PresentationLimit(fps: Int, interpolating: Boolean, compatibility: Boolean) {
    val webRtcFps = when {
        compatibility -> 30
        interpolating -> 0
        fps == 60 -> 60
        else -> 0
    }
    val beforePacing = if (fps == 30 && !compatibility && !interpolating) ThirtyFpsLimit() else null
}

/** One clock per attached track. Never retains a frame or sleeps on the decoder thread. */
internal class ThirtyFpsLimit {
    private val period = 1_000_000_000L / 30
    private val arrivals = ArrivalCadence()
    private var next = Long.MIN_VALUE
    private var earliest = 0L
    private var previousArrival = 0L
    private var consecutive = 0
    private var previousStamp = 0L

    @Synchronized fun accept(nowNs: Long, timestampNs: Long): Boolean {
        val elapsed = nowNs - previousArrival
        val step = timestampNs - previousStamp
        val stamped = previousStamp > 0 && timestampNs > 0 && step in 1L..200_000_000L
        previousArrival = nowNs
        previousStamp = timestampNs
        if (next == Long.MIN_VALUE || elapsed < 0 || nowNs - next >= 2 * period) {
            // Centre the threshold between two 60 Hz source slots at a 30 Hz cap.
            arrivals.reset()
            next = nowNs + period * 3 / 4
            earliest = nowNs
            consecutive = 1
            return true
        }
        val inferred = arrivals.observe(nowNs)
        val interval = if (stamped) mediaInterval(step) else inferred
        if (interval > 0) {
            // Follow the source phase through jitter, bounded by the wall clock.
            next = (next + elapsed - interval).coerceIn(earliest, earliest + period)
        }
        if (nowNs < next) {
            consecutive = 0
            return false
        }
        // No accumulated credits across pauses. At most one frame of catch-up.
        earliest = maxOf(earliest + period, nowNs)
        // If the input itself fits the cap, allow the next early frame the
        // full catch-up interval even if the media clock drifts.
        if (consecutive < 3) consecutive++
        next = if (consecutive == 3) earliest else maxOf(next + period, earliest)
        return true
    }
}

internal fun interface PacingObserver {
    fun delivered(waitNs: Long, replaced: Long)
}

interface FramePacingScheduler : AutoCloseable {
    fun nowNs(): Long
    fun post(task: Runnable,delayMs: Long)
    fun remove(task: Runnable)
}

private class HandlerFramePacingScheduler : FramePacingScheduler {
    private val thread=HandlerThread("video-presentation",Process.THREAD_PRIORITY_DISPLAY).apply { start() }
    private val handler=Handler(thread.looper)
    override fun nowNs()=System.nanoTime()
    override fun post(task: Runnable,delayMs: Long) { handler.postDelayed(task,delayMs) }
    override fun remove(task: Runnable) { handler.removeCallbacks(task) }
    override fun close() { handler.removeCallbacksAndMessages(null);thread.quitSafely() }
}

/** One retained frame maximum; replacements, shutdown and exceptions always release ownership. */
class FramePacedVideoSink(private val target: VideoSink,
                         private val scheduler: FramePacingScheduler=HandlerFramePacingScheduler(),
                         private val failed: (Exception)->Unit={}) : VideoSink,AutoCloseable {
    private val lock=Any()
    private val planner=FrameCadencePlanner()
    @Volatile internal var observer: PacingObserver? = null
    private var reportedDrops = 0L
    private var pending: VideoFrame?=null
    private var pendingArrival=0L
    private var due = 0L // Valid only while pending holds a frame.
    @Volatile private var closed=false
    @Volatile private var delivered=0L
    @Volatile private var dropped=0L
    @Volatile private var waitNs=0L
    @Volatile private var maxWaitNs=0L
    @Volatile private var plannedWaitNs=0L
    @Volatile private var maxDeadlineOverrunNs=0L
    private val task=Runnable { present() }
    override fun onFrame(frame: VideoFrame) {
        val old: VideoFrame?
        synchronized(lock) {
            if(closed) return
            val now=scheduler.nowNs();val deadline=planner.schedule(frame.timestampNs,now)
            frame.retain();old=pending;pending=frame;pendingArrival=now
            if(old!=null) dropped++
            if (old == null || deadline < due) {
                if (old != null) scheduler.remove(task)
                due = deadline
                scheduler.post(task,((deadline-now+500_000L)/1_000_000L).coerceAtLeast(0))
            }
        }
        old?.release()
    }
    private fun present() {
        val frame: VideoFrame
        val arrival: Long
        val deadline: Long
        val replaced: Long
        synchronized(lock) {
            frame = pending ?: return
            deadline = due
            pending = null
            arrival = pendingArrival
            replaced = dropped - reportedDrops
            reportedDrops = dropped
        }
        try {
            if(!closed) {
                val now=scheduler.nowNs()
                val waited=(now-arrival).coerceAtLeast(0)
                plannedWaitNs+=(deadline-arrival).coerceAtLeast(0)
                maxDeadlineOverrunNs=maxOf(maxDeadlineOverrunNs,now-deadline)
                waitNs+=waited;maxWaitNs=maxOf(maxWaitNs,waited);delivered++
                target.onFrame(frame)
                observer?.delivered(waited, replaced)
            }
        } catch(error: Exception) { close();failed(error) }
        finally { frame.release() }
    }
    fun diagnostics(): String {
        val count=delivered
        return String.format(Locale.US,
            "Pacing: smooth | delivered=%d | replaced=%d | planned_mean_ms=%.2f | wait_mean_max_ms=%.2f/%.2f | deadline_overrun_max_ms=%.2f",
            count,dropped,if(count==0L) 0.0 else plannedWaitNs/1e6/count,
            if(count==0L) 0.0 else waitNs/1e6/count,maxWaitNs/1e6,maxDeadlineOverrunNs/1e6)
    }
    override fun close() {
        val old: VideoFrame?
        synchronized(lock) {
            if(closed) return
            closed = true
            old = pending
            pending = null
            if (old != null) scheduler.remove(task)
        }
        old?.release();scheduler.close()
    }
}


/** Cadence at EGL submission. Surface recreation starts a new interval series. */
internal class EglSubmissionCadence(private val route: String = "EGL") {
    private var previousNs = Long.MIN_VALUE
    private var count = 0L
    private var gapCount = 0L
    private var totalGapNs = 0L
    private var maxGapNs = 0L

    @Synchronized fun observe(nowNs: Long) {
        val previous = previousNs
        if (previous != Long.MIN_VALUE && nowNs > previous) {
            val gap = nowNs - previous
            gapCount++
            totalGapNs += gap
            maxGapNs = maxOf(gap, maxGapNs)
        }
        previousNs = nowNs
        count++
    }

    @Synchronized fun surfaceChanged() { previousNs = Long.MIN_VALUE }

    private data class Snapshot(val submissions: Long, val intervals: Long, val totalNs: Long, val maxNs: Long)

    fun diagnostics(): String {
        val snapshot = synchronized(this) { Snapshot(count, gapCount, totalGapNs, maxGapNs) }
        val gaps = if (snapshot.intervals == 0L) "n/d" else
            String.format(Locale.US, "%.2f/%.2f", snapshot.totalNs / 1e6 / snapshot.intervals, snapshot.maxNs / 1e6)
        return "VIDEO_${route}_CADENCE/submissions=${snapshot.submissions} gap_samples=${snapshot.intervals} gap_mean_max_ms=$gaps"
    }
}
