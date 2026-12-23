package com.xcloud.tclnative.webrtc

/**
 * Mute immediately on the calling thread. Only the transport worker may start/stop
 * the recorder. Never hold this monitor across a blocking call to the native peer.
 */
internal class MicrophoneGate(
    private val mute: (Boolean) -> Unit,
    private val useRecorder: (Boolean) -> Unit
) {
    @Volatile var requested = false
        private set
    @Volatile var recording = false
        private set

    @Synchronized fun request(active: Boolean): Boolean {
        if (active == requested) return false
        requested = active
        if (!active) mute(true)
        return true
    }

    // Serialized with offer/answer, rollback and disposal by transportRelease.
    fun reconcile(permitted: () -> Boolean, record: (Boolean) -> Unit) {
        if (requested && permitted()) {
            if (!recording) {
                useRecorder(true)
                recording = true
                record(true)
            }
            synchronized(this) {
                if (requested && permitted()) {
                    mute(false)
                    return
                }
            }
        }
        request(false)
        if (recording) {
            // Stop before removing AudioRecord, which normally provides the 10 ms clock.
            try {
                record(false)
            } finally {
                recording = false
                useRecorder(false)
            }
        }
    }
}

/** M137 can call back with an empty 10 ms block when the Android recorder is absent. */
internal class CaptureClock(private val waitMs: (Long) -> Unit) {
    @Volatile var emptyBlocks = 0L
        private set

    fun onBlock(bytesRead: Int, timestampNs: Long): Long {
        if (bytesRead > 0) return timestampNs
        emptyBlocks++
        waitMs(10L)
        return 0L
    }
}
