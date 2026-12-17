package com.xcloud.tclnative.renderer

/** Skip redundant GPU probes without ever interpolating across unobserved input. */
internal class FrameSignatureProbeGate {
    private var previous = 0L
    private var uniqueRun = 0
    private var remainingSkip = 0
    private var quietPairs = 0
    var primingStill = false
        private set

    fun shouldProbe(timestampNs: Long): Boolean {
        val interval = timestampNs - previous
        previous = timestampNs
        if (interval !in ContentFrameCadence.FAST_INTERVAL_NS) {
            remainingSkip = 0
            uniqueRun = 0
            quietPairs = 0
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
     * After 12 near-identical pairs at 60 Hz, examine two adjacent frames
     * every five. The first is a fresh reference. One change ends idle mode.
     * This gate never consumes the 30-in-60 duplicate detector's evidence.
     */
    fun observeStill(decision: ContentFrameCadence.Decision): Boolean {
        if (primingStill) {
            primingStill=false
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
        primingStill = false
        uniqueRun = 0
        remainingSkip = 0
    }

    companion object {
        private const val CONFIRMING_FRAMES = 12
        private const val SKIP_FRAMES = 48
    }
}
