package com.xcloud.tclnative.net

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build

/** Main thread only. Never bind the process to a network or keep the radio awake between games. */
internal class StreamingWifi(private val request: () -> (() -> Unit)?) {
    private var release: (() -> Unit)? = null
    private var requested = false
    @Volatile private var state = "IDLE"

    fun update(playing: Boolean, wifi: Boolean) {
        val needed = playing && wifi
        if (needed && !requested) {
            // Some TV firmware rejects Wi-Fi locks. Do not retry on every bandwidth callback.
            requested = true
            release = try { request() } catch (_: RuntimeException) { null }
        } else if (!needed && requested) {
            requested = false
            val unlock = release
            release = null
            try { unlock?.invoke() } catch (_: RuntimeException) {
                state = "RELEASE_ERROR"
                return
            }
        }
        state = when {
            !playing -> "IDLE"
            !wifi -> "OTHER_NETWORK"
            release == null -> "UNAVAILABLE"
            else -> "HELD"
        }
    }

    fun diagnostics() = "STREAM_WIFI/$state"

    companion object {
        @Suppress("DEPRECATION")
        fun android(context: Context): StreamingWifi {
            val app = context.applicationContext
            return StreamingWifi {
                val manager = app.getSystemService(WifiManager::class.java) ?: return@StreamingWifi null
                val mode = if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                    else WifiManager.WIFI_MODE_FULL_HIGH_PERF
                val lock = manager.createWifiLock(mode, "xCloud:Playback")
                lock.setReferenceCounted(false)
                lock.acquire()
                val unlock: () -> Unit = { lock.release() }
                unlock
            }
        }
    }
}
