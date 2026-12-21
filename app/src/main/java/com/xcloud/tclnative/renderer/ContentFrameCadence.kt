package com.xcloud.tclnative.renderer

/** Content rate is separate from RTP/decoder FPS. Ambiguity always keeps the real frame. */
class ContentFrameCadence(private val sourceFps: Int = 30, adaptive: Boolean = false,
                           private val detectSource: Boolean = false) {
    var detectedFps = sourceFps
        private set
    enum class Action { PASS, PRESERVE, DUPLICATE, INTERPOLATE, RESET, PRIME }
    private val displayCadence = if (detectSource || adaptive && sourceFps == 60) DisplayLimitCadence() else null
    data class Decision(val action: Action,val intervalNs: Long=0,val difference: Double=0.0,
                        val uniqueFastFrame: Boolean=false, val carryTiming: Boolean=false)
    // A reset invalidates the reference. Keep its small private allocation for the next probe.
    private var previous=ByteArray(0)
    private var hasPrevious=false
    private var previousTimestamp=0L
    private var contentTimestamp=0L
    private var previousDuplicate: Boolean?=null
    private var alternations=0
    private val fastIntervals = LongArray(5)
    private var nativeRun=0
    private val nativeThirty = NativeThirtyCadence()
    var duplicateCadence=false;private set
    private var needsReference = false
    internal val steadyMotion get() = !duplicateCadence && displayCadence?.steadyMotion == true

    // Retain only the evidence of earlier measured intervals. Never infer
    // motion, duplicates or a usable texture from a skipped input.
    internal fun omitUnpaired(timestampNs: Long) {
        hasPrevious = false
        needsReference = true
        previousTimestamp = timestampNs
        previousDuplicate = null
        alternations = 0
        nativeThirty.reset()
    }

    fun reset(){needsReference=false;hasPrevious=false;previousTimestamp=0;contentTimestamp=0;previousDuplicate=null;alternations=0;resetNativeCadence();duplicateCadence=false}
    // Only the idle gate may inspect the bytes of a retired reference. They
    // cannot qualify motion: observe() always primes afresh after a gap.
    internal fun identicalIdleProbe(signature: ByteArray) =
        !hasPrevious && signature.isNotEmpty() && previous.contentEquals(signature)

    fun observe(timestampNs: Long,signature: ByteArray, arrivalTimed: Boolean = false): Decision {
        val old=previous;val delta=timestampNs-previousTimestamp
        previousTimestamp = timestampNs
        val intervalRange = if (displayCadence != null) DisplayLimitCadence.HISTORY_RANGE else 10_000_000L..70_000_000L
        if (!hasPrevious || old.size != signature.size || signature.isEmpty() || delta !in intervalRange) {
            val prime = needsReference && delta in FAST_INTERVAL_NS && old.size == signature.size && signature.isNotEmpty()
            needsReference = false
            if (old.size == signature.size) signature.copyInto(old) else previous = signature.clone()
            hasPrevious = true
            if (prime) {
                contentTimestamp = timestampNs
                return Decision(Action.PRIME, delta)
            }
            contentTimestamp=timestampNs;alternations=0;resetNativeCadence();duplicateCadence=false;previousDuplicate=null
            return Decision(Action.RESET)
        }
        // The backend reuses its signature. Update our private history while comparing it.
        var sum = 0L
        var changed = 0
        for (i in old.indices) {
            val change = kotlin.math.abs((old[i].toInt() and 255) - (signature[i].toInt() and 255))
            sum += change
            if (change >= 3) changed++
            old[i] = signature[i]
        }
        val difference = sum.toDouble() / old.size
        if(difference>45){
            contentTimestamp=timestampNs;alternations=0;resetNativeCadence();duplicateCadence=false;previousDuplicate=null
            return Decision(Action.RESET,difference=difference)
        }
        displayCadence?.let {
            // Several moving edges can have a low mean contrast in a dark scene.
            val moving = difference > 3.0 || (difference >= .55 && changed * 12 >= old.size)
            val qualified = it.observe(delta, moving)
            val safePair = delta in 10_000_000L..27_000_000L
            if (detectSource) {
                // Share the exact same readback and pixel differences between both detectors.
                val slow = observeThirty(timestampNs, delta, difference, arrivalTimed)
                if (slow.action == Action.INTERPOLATE || slow.action == Action.DUPLICATE) {
                    detectedFps = 30
                    return slow
                }
                if (qualified && safePair && moving) detectedFps = 60
                if (detectedFps == 30) return slow
            }
            return Decision(when {
                !moving -> Action.PRESERVE
                qualified && safePair -> Action.INTERPOLATE
                else -> Action.PASS
            }, delta, difference, uniqueFastFrame = detectSource && moving, carryTiming = qualified && moving && !safePair && delta <= 32_000_000L)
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
        return observeThirty(timestampNs, delta, difference, arrivalTimed)
    }

    private fun observeThirty(timestampNs: Long, delta: Long, difference: Double, arrivalTimed: Boolean): Decision {
        val stable = nativeThirty.observe(delta, arrivalTimed)
        if(delta in NativeThirtyCadence.intervalRange(arrivalTimed)){
            duplicateCadence=false;alternations=0;previousDuplicate=null
            val interval=timestampNs-contentTimestamp;contentTimestamp=timestampNs
            val validInterval = if (arrivalTimed) NativeThirtyCadence.intervalRange(true) else 31_000_000L..40_000_000L
            return Decision(if(stable&&difference>1.0&&interval in validInterval) Action.INTERPOLATE else Action.PASS,interval,difference)
        }
        nativeThirty.reset()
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
        displayCadence?.reset()
        nativeThirty.reset()
    }

    companion object {
        internal val FAST_INTERVAL_NS = 13_000_000L..20_000_000L
    }
}

/**
 * The display-limit mode follows a variable source. An isolated repeat or late callback
 * skips that pair without throwing away the timing evidence from the surrounding frames.
 */
private class DisplayLimitCadence {
    private val intervals = LongArray(8)
    private val motion = BooleanArray(intervals.size)
    private var next = 0
    private var count = 0
    private var totalNs = 0L
    private var movingCount = 0
    val steadyMotion get() = count == intervals.size && movingCount == count &&
        totalNs in 15_000_000L * count..18_000_000L * count

    fun reset() {
        next = 0
        count = 0
        totalNs = 0
        movingCount = 0
    }

    fun observe(intervalNs: Long, moving: Boolean): Boolean {
        if (count == intervals.size) {
            totalNs -= intervals[next]
            if (motion[next]) movingCount--
        } else count++
        intervals[next] = intervalNs
        motion[next] = moving
        totalNs += intervalNs
        if (moving) movingCount++
        next = (next + 1) % intervals.size

        // Accept about 40–60 fps with timing jitter. Never synthesize a catch-up pair,
        // bridge a missing frame, or mistake alternating repeats for high-rate motion.
        return count >= 5 && movingCount * 3 >= count * 2 &&
            totalNs in 13_000_000L * count..25_500_000L * count
    }

    companion object {
        val HISTORY_RANGE = 5_000_000L..42_000_000L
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
