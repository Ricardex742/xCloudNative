package com.xcloud.tclnative.ui.dashboard

import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.ViewConfiguration

/** Some controllers deliver only the initial down and final up for X. */
internal class SearchKeyHold(private val clear: () -> Unit, private val open: () -> Unit = {}) {
    private val handler = Handler(Looper.getMainLooper())
    private val timeout = ViewConfiguration.getLongPressTimeout().toLong()
    private var pressed: KeyEvent? = null
    private var cleared = false
    private val clearHeldSearch = Runnable {
        if (pressed != null && !cleared) {
            cleared = true
            clear()
        }
    }

    fun handle(event: KeyEvent): Boolean {
        if (event.keyCode != KeyEvent.KEYCODE_BUTTON_X) return false
        when (event.action) {
            KeyEvent.ACTION_DOWN -> if (event.repeatCount == 0) {
                cancel()
                pressed = event
                handler.postDelayed(clearHeldSearch, timeout)
            }
            KeyEvent.ACTION_UP -> {
                val start = pressed
                if (start != null && start.deviceId == event.deviceId) {
                    if (!event.isCanceled && !cleared) {
                        if (event.eventTime - start.eventTime >= timeout) clearHeldSearch.run() else open()
                    }
                    cancel()
                }
            }
        }
        return true
    }

    fun cancel() {
        handler.removeCallbacks(clearHeldSearch)
        pressed = null
        cleared = false
    }
}
