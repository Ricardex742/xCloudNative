package com.xcloud.tclnative.webrtc

/**
 * A stationary stick does not generate MOVE events. Check the Android input looper
 * itself before centering a held stick. No post per motion and at most one outstanding
 * probe. The sender never waits for the UI, including during activity teardown.
 */
internal class PadDispatchGuard(
    private val post: (Runnable) -> Boolean,
    private val now: () -> Long
) {
    // written by the main looper
    @Volatile private var live = -1L
    @Volatile private var pending = false
    private val probe = Runnable {
        live = now()
        pending = false
    }

    // Input pump lock serializes the remaining state.
    private var tracking = false
    private var sentAt = -1L
    private var interrupted = false
    private var recoveringAt = -1L
    var interruptions = 0L
        private set

    fun observe(state: GamepadState, android: Boolean, at: Long, eventNs: Long) {
        val wasTracking = tracking
        tracking = android && (state.leftX != 0f || state.leftY != 0f ||
            state.rightX != 0f || state.rightY != 0f)
        if (!tracking || !wasTracking || (eventNs >= 0 && at - eventNs in 0..FRESH_NS)) {
            interrupted = false
            recoveringAt = -1
            live = at
        } else if (live < 0) live = at
    }

    fun blocked(at: Long): Boolean {
        if (!tracking) return false
        val last = live
        if (at - last >= PROBE_NS && !pending) {
            sentAt = at
            pending = true
            if (!post(probe)) pending = false
        }
        // A delayed worker alone is not evidence of a stalled UI.
        if (at - last >= STALL_NS && pending && at - sentAt >= STALL_NS - PROBE_NS) {
            if (!interrupted) interruptions++
            interrupted = true
            recoveringAt = -1
        } else if (interrupted) {
            // Leave one display turn for batched input to drain. Fresh samples and
            // releases bypass this branch immediately in observe().
            if (recoveringAt < 0) recoveringAt = at
            if (at - recoveringAt >= RECOVERY_NS) interrupted = false
        }
        return interrupted
    }

    companion object {
        private const val FRESH_NS = 40_000_000L
        private const val PROBE_NS = 48_000_000L
        private const val STALL_NS = 150_000_000L
        private const val RECOVERY_NS = 18_000_000L
    }
}
