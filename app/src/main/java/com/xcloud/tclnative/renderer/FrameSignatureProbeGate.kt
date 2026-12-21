package com.xcloud.tclnative.renderer

/** Skip redundant GPU probes without ever interpolating across unobserved input. */
internal class FrameSignatureProbeGate {
    private var previous = 0L
    private var uniqueRun = 0
    private var remainingSkip = 0
    private var quietPairs = 0
    private var identicalChecks = 0
    var primingStill = false
        private set

    fun shouldProbe(timestampNs: Long): Boolean {
        val interval = timestampNs - previous
        previous = timestampNs
        if (interval !in ContentFrameCadence.FAST_INTERVAL_NS) {
            remainingSkip = 0
            uniqueRun = 0
            quietPairs = 0
            identicalChecks = 0
            primingStill = false
        }
        if (remainingSkip == 0) return true
        remainingSkip--
        return false
    }

    /** The caller must discard GPU and content history before jumping over any input. */
    fun observe(uniqueFastFrame: Boolean): Boolean {
        uniqueRun = if (uniqueFastFrame) uniqueRun + 1 else 0
        if (uniqueRun < CONFIRMING_FRAMES) return false
        uniqueRun = 0
        remainingSkip = SKIP_FRAMES
        return true
    }

    /**
     * After 12 near-identical pairs, require exact equality to extend
     * idle probing. Alternate 3- and 4-frame gaps so alternating content
     * cannot alias indefinitely. Force an adjacent pair every 19 inputs.
     */
    fun observeStill(decision: ContentFrameCadence.Decision, identical: Boolean = false): Boolean {
        if (primingStill) {
            if (identical && identicalChecks < 4) {
                remainingSkip = if (identicalChecks++ % 2 == 0) 2 else 3
                return true
            }
            identicalChecks = 0
            primingStill = false
            if (!identical) quietPairs = 0
            return false
        }
        val quiet = (decision.action == ContentFrameCadence.Action.PRESERVE ||
            decision.action == ContentFrameCadence.Action.PASS) &&
            decision.intervalNs in ContentFrameCadence.FAST_INTERVAL_NS && decision.difference <= .25
        if (!quiet) { quietPairs=0; return false }
        if (++quietPairs < CONFIRMING_FRAMES) return false
        quietPairs=CONFIRMING_FRAMES-1
        remainingSkip=3
        primingStill=true
        return true
    }

    fun reset() {
        previous = 0
        quietPairs = 0
        identicalChecks = 0
        primingStill = false
        uniqueRun = 0
        remainingSkip = 0
    }

    companion object {
        private const val CONFIRMING_FRAMES = 12
        private const val SKIP_FRAMES = 48
    }
}
