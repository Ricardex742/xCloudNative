package com.xcloud.tclnative.renderer

/** Content rate is separate from RTP/decoder FPS. Ambiguity always keeps the real frame. */
class ContentFrameCadence(private val sourceFps: Int = 30) {
    enum class Action { PASS, DUPLICATE, INTERPOLATE, RESET }
    data class Decision(val action: Action,val intervalNs: Long=0,val difference: Double=0.0,
                        val uniqueFastFrame: Boolean=false)
    private var previous: ByteArray?=null
    private var previousTimestamp=0L
    private var contentTimestamp=0L
    private var previousDuplicate: Boolean?=null
    private var alternations=0
    private val fastIntervals = LongArray(5)
    private var nativeRun=0
    private val nativeThirty = NativeThirtyCadence()
    var duplicateCadence=false;private set
    fun reset(){previous=null;previousTimestamp=0;contentTimestamp=0;previousDuplicate=null;alternations=0;resetNativeCadence();duplicateCadence=false}
    fun observe(timestampNs: Long,signature: ByteArray, arrivalTimed: Boolean = false): Decision {
        val old=previous;val delta=timestampNs-previousTimestamp
        previous=signature.clone();previousTimestamp=timestampNs
        if(old==null||old.size!=signature.size||delta !in 10_000_000L..70_000_000L){
            contentTimestamp=timestampNs;alternations=0;resetNativeCadence();duplicateCadence=false;previousDuplicate=null
            return Decision(Action.RESET)
        }
        val difference=old.indices.sumOf { kotlin.math.abs((old[it].toInt() and 255)-(signature[it].toInt() and 255)).toLong() }.toDouble()/old.size
        if(difference>45){
            contentTimestamp=timestampNs;alternations=0;resetNativeCadence();duplicateCadence=false;previousDuplicate=null
            return Decision(Action.RESET,difference=difference)
        }
        if (sourceFps == 60) {
            // Without WebRTC timestamps, a late callback is frequently followed by an early
            // one. Qualify their average while still requiring five distinct moving frames.
            val range = if (arrivalTimed) 10_000_000L..24_000_000L else FAST_INTERVAL_NS
            if (delta in range && difference > 3.0) {
                fastIntervals[nativeRun % fastIntervals.size] = delta
                nativeRun++
            } else nativeRun = 0
            // Check the moving window for both clocks. A stream of 20 ms timestamps
            // fits the per-frame jitter bound but is sustained 50 fps, not nominal 60.
            val stable = nativeRun >= fastIntervals.size &&
                fastIntervals.average() in 14_500_000.0..18_500_000.0
            return Decision(if (stable) Action.INTERPOLATE else Action.PASS, delta, difference)
        }
        val stable = nativeThirty.observe(delta, arrivalTimed)
        if(delta in NativeThirtyCadence.intervalRange(arrivalTimed)){
            duplicateCadence=false;alternations=0;previousDuplicate=null
            val interval=timestampNs-contentTimestamp;contentTimestamp=timestampNs
            val validInterval = if (arrivalTimed) NativeThirtyCadence.intervalRange(true) else 31_000_000L..40_000_000L
            return Decision(if(stable&&difference>1.0&&interval in validInterval) Action.INTERPOLATE else Action.PASS,interval,difference)
        }
        resetNativeCadence()
        if(delta !in FAST_INTERVAL_NS || difference in 1.0..3.0){
            alternations=0;duplicateCadence=false;previousDuplicate=null;contentTimestamp=timestampNs
            return Decision(Action.PASS,difference=difference)
        }
        val duplicate=difference<1.0
        alternations=if(previousDuplicate!=null&&previousDuplicate!=duplicate) alternations+1 else 0
        previousDuplicate=duplicate
        if(alternations>=12)duplicateCadence=true
        else if(alternations==0)duplicateCadence=false
        if(!duplicateCadence){contentTimestamp=timestampNs;return Decision(Action.PASS,difference=difference,uniqueFastFrame=!duplicate)}
        if(duplicate)return Decision(Action.DUPLICATE,difference=difference)
        val interval=timestampNs-contentTimestamp;contentTimestamp=timestampNs
        return Decision(if(interval in 30_000_000L..42_000_000L) Action.INTERPOLATE else Action.PASS,interval,difference)
    }
    private fun resetNativeCadence() {
        nativeRun = 0
        nativeThirty.reset()
    }

    companion object {
        internal val FAST_INTERVAL_NS = 13_000_000L..20_000_000L
    }
}

/** Decoder timing qualifies the simpler native 30 fps path before any GPU readback. */
internal class NativeThirtyCadence {
    private val intervals = LongArray(5)
    private var count = 0
    private var next = 0
    private var sumNs = 0L
    private var stable = false
    private var fastRun = 0
    var compensatedArrival = false
        private set

    fun reset() {
        count = 0
        next = 0
        sumNs = 0
        stable = false
        fastRun = 0
        compensatedArrival = false
    }

    fun observe(deltaNs: Long, arrivalTimed: Boolean): Boolean {
        val normalRange = intervalRange(arrivalTimed)
        val accepted = when {
            arrivalTimed && stable -> LOCKED_ARRIVAL_RANGE
            arrivalTimed -> ARRIVAL_JITTER_RANGE
            else -> normalRange
        }
        fastRun = if (arrivalTimed && deltaNs < FAST_ARRIVAL_NS) fastRun + 1 else 0
        if (deltaNs !in accepted || fastRun >= 2) {
            reset()
            return false
        }
        // A delayed callback can steal time from its successor. Only recover an early
        // frame after the 30 fps lock and a matching delay, never on a 60 fps run.
        val previous = intervals[(next + intervals.lastIndex) % intervals.size]
        compensatedArrival = arrivalTimed && stable && deltaNs in 18_000_000L..20_000_000L &&
            previous >= 42_000_000L && previous + deltaNs in 62_000_000L..71_000_000L
        if (count == intervals.size) sumNs -= intervals[next] else count++
        intervals[next] = deltaNs
        sumNs += deltaNs
        next = (next + 1) % intervals.size
        if (count < intervals.size) return false
        if (!arrivalTimed) return true

        val average = sumNs / intervals.size
        // Callback delays often come in long/short pairs. Confirm 30 fps over the window and
        // use a wider band after confirmation to avoid rebuilding GPU history on a single gap.
        stable = if (stable) average in 27_000_000L..41_000_000L
        else average in 31_000_000L..37_000_000L && intervals.count { it in normalRange } >= 3
        return stable
    }

    companion object {
        private val TIMESTAMP_RANGE = 31_000_000L..39_000_000L
        private val ARRIVAL_RANGE = 24_000_000L..44_000_000L
        private val ARRIVAL_JITTER_RANGE = 12_000_000L..58_000_000L
        private val LOCKED_ARRIVAL_RANGE = 9_000_000L..65_000_000L
        private const val FAST_ARRIVAL_NS = 23_000_000L
        const val NOMINAL_INTERVAL_NS = 33_333_333L
        fun intervalRange(arrivalTimed: Boolean) = if (arrivalTimed) ARRIVAL_RANGE else TIMESTAMP_RANGE
    }
}
