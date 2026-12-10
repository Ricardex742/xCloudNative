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
            nativeRun = if (delta in FAST_INTERVAL_NS && difference > 3.0) nativeRun + 1 else 0
            return Decision(if (nativeRun >= 5) Action.INTERPOLATE else Action.PASS, delta, difference)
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

    fun reset() {
        count = 0
        next = 0
        sumNs = 0
    }

    fun observe(deltaNs: Long, arrivalTimed: Boolean): Boolean {
        if (deltaNs !in intervalRange(arrivalTimed)) {
            reset()
            return false
        }
        if (count == intervals.size) sumNs -= intervals[next] else count++
        intervals[next] = deltaNs
        sumNs += deltaNs
        next = (next + 1) % intervals.size
        // Delivery jitter can average out. Require several consecutive 30 fps gaps.
        return count == intervals.size && (!arrivalTimed || sumNs / intervals.size in 31_000_000L..37_000_000L)
    }

    companion object {
        fun intervalRange(arrivalTimed: Boolean) =
            if (arrivalTimed) 24_000_000L..44_000_000L else 31_000_000L..39_000_000L
    }
}
