package com.xcloud.tclnative.diagnostics

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Debug
import android.os.SystemClock
import org.json.JSONObject

/** Only counters. Never retain PCM, device routes, SDP or identifiers. */
data class MicrophoneSnapshot(
    val negotiated: Boolean, val requested: Boolean, val recording: Boolean,
    val bytes: Long, val packets: Long, val emptyBlocks: Long
) {
    fun json() = JSONObject().put("negotiated", negotiated).put("requested", requested)
        .put("recording", recording).put("audioRtpBytes", bytes).put("audioRtpPackets", packets)
        .put("emptyBlocks", emptyBlocks)

    companion object {
        fun read(data: JSONObject?) = data?.let {
            MicrophoneSnapshot(it.optBoolean("negotiated"), it.optBoolean("requested"), it.optBoolean("recording"),
                it.optLong("audioRtpBytes"), it.optLong("audioRtpPackets"), it.optLong("emptyBlocks"))
        }
    }
}

/** Android attaches at most 128 bytes to the process exit record. Sample off the UI/audio threads. */
internal class MicrophoneExitTrace(private val context: Context) {
    private var due = 0L
    private var previousNative: Long? = null

    fun sample(snapshot: MicrophoneSnapshot) {
        if (Build.VERSION.SDK_INT < 30) return
        val now = SystemClock.elapsedRealtime()
        if (now < due) return
        due = now + 10_000L
        runCatching {
            val native = Debug.getNativeHeapAllocatedSize() / 1048576L
            val summary = encode(snapshot, System.currentTimeMillis()/1000, previousNative ?: native, native)
            context.getSystemService(ActivityManager::class.java)?.setProcessStateSummary(summary)
            previousNative = native
        }
    }

    companion object {
        fun encode(s: MicrophoneSnapshot, seconds: Long, previous: Long, native: Long): ByteArray {
            val state = when {
                s.recording && s.requested -> "ON"
                s.recording -> "STOPPING"
                s.requested -> "STARTING"
                s.negotiated -> "MUTED"
                else -> "IDLE"
            }
            return "MIC/$state t=$seconds nativeMiB=$previous>$native rtpB=${s.bytes} pkt=${s.packets} empty=${s.emptyBlocks}"
                .take(128).toByteArray(Charsets.US_ASCII)
        }
    }
}
