package com.xcloud.tclnative.ui.dashboard

import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import com.xcloud.tclnative.diagnostics.DirectMenuEvent
import com.xcloud.tclnative.diagnostics.DirectPerformance

/** A dialog can take controller focus without drawing. This only observes app draws, not TV composition. */
internal fun ConsoleDialog.guardDirectMenu(performance: DirectPerformance?, current: () -> Boolean) {
    val window = window ?: return
    val handler = Handler(Looper.getMainLooper())
    val timeoutMs = 650L
    fun record(event: DirectMenuEvent) = performance?.menu(SystemClock.elapsedRealtime(), event)
    var retried = false
    fun recenter() {
        record(DirectMenuEvent.RETRY)
        window.attributes = window.attributes.apply {
            gravity = Gravity.CENTER
            x = 0
            y = 0
            alpha = 1f
        }
        window.decorView.requestLayout()
        panel.invalidate()
    }

    // A panel can draw successfully yet be hidden by the TV compositor.
    // Leave a recovery key available even after the first successful draw.
    val priorShortcut = shortcut
    shortcut = { event ->
        if ((event.keyCode == KeyEvent.KEYCODE_MENU || event.keyCode == KeyEvent.KEYCODE_BUTTON_START) &&
            current() && isShowing) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) recenter()
            true
        } else priorShortcut?.invoke(event) == true
    }
    addCleanup { shortcut = priorShortcut }
    val check = object : Runnable {
        override fun run() {
            if (!isShowing || !current() || onPanelDraw == null) return
            if (retried) {
                record(DirectMenuEvent.TIMEOUT)
                dismiss()
                return
            }
            retried = true
            recenter()
            handler.postDelayed(this, timeoutMs)
        }
    }
    fun stop() {
        onPanelDraw = null
        handler.removeCallbacks(check)
    }
    record(DirectMenuEvent.OPEN)
    onPanelDraw = {
        if (panel.isShown && panel.alpha > 0f && window.attributes.alpha > 0f &&
            panel.getGlobalVisibleRect(Rect())) {
            stop()
            record(DirectMenuEvent.DRAW)
        }
    }
    addCleanup(::stop)
    panel.invalidate()
    handler.postDelayed(check, timeoutMs)
}
