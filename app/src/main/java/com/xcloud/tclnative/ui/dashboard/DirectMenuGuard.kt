package com.xcloud.tclnative.ui.dashboard

import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import com.xcloud.tclnative.diagnostics.DirectMenuEvent
import com.xcloud.tclnative.diagnostics.DirectPerformance

/** Submission of a dialog frame to Android still does not prove physical TV visibility. */
internal fun ConsoleDialog.guardDirectMenu(
    performance: DirectPerformance?,
    registerCommit: ((Runnable) -> Boolean)? = null,
    export: (() -> Unit)? = null,
    current: () -> Boolean
) {
    val window = window ?: return
    val handler = Handler(Looper.getMainLooper())
    val timeoutMs = 650L
    fun record(event: DirectMenuEvent) = performance?.menu(SystemClock.elapsedRealtime(), event)
    var retried = false
    var manualRetry = false
    var drawn = false
    var committed = false
    var pending: Runnable? = null
    val bounds = Rect()

    fun visible() = panel.isShown && panel.windowVisibility == View.VISIBLE &&
        panel.alpha > 0f && window.attributes.alpha > 0f && window.decorView.alpha > 0f &&
        panel.getGlobalVisibleRect(bounds) && bounds.width() * 2 >= panel.width &&
        bounds.height() * 2 >= panel.height

    fun clearPending() {
        val callback = pending ?: return
        pending = null
        if (registerCommit == null && Build.VERSION.SDK_INT >= 29 && panel.viewTreeObserver.isAlive)
            panel.viewTreeObserver.unregisterFrameCommitCallback(callback)
    }
    lateinit var check: Runnable
    fun stop() {
        onPanelDraw = null
        handler.removeCallbacks(check)
        clearPending()
    }

    fun watch() {
        clearPending()
        onPanelDraw = draw@{
            if (!visible() || !current() || !isShowing || pending != null) return@draw
            if (!drawn) {
                drawn = true
                record(DirectMenuEvent.DRAW)
            }
            // A draw may be recorded even when no buffer reaches the compositor.
            // Watch one fresh frame, once per attempt, never the video surface.
            val ack = object : Runnable {
                override fun run() {
                    if (pending !== this) return
                    pending = null
                    if (!current() || !isShowing || !visible()) return
                    if (!committed) record(DirectMenuEvent.COMMIT)
                    committed = true
                    stop()
                }
            }
            pending = ack
            val supported = registerCommit?.invoke(ack) ?: if (Build.VERSION.SDK_INT >= 29 &&
                panel.isHardwareAccelerated && panel.viewTreeObserver.isAlive) {
                panel.viewTreeObserver.registerFrameCommitCallback(ack)
                true
            } else false
            if (supported) panel.postInvalidateOnAnimation() else stop()
        }
        panel.invalidate()
        handler.removeCallbacks(check)
        handler.postDelayed(check, timeoutMs)
    }

    fun recenter() {
        record(DirectMenuEvent.RETRY)
        window.attributes = window.attributes.apply {
            gravity = Gravity.CENTER
            x = 0
            y = 0
            alpha = 1f
        }
        // Retry on a solid dialog background, independent of translucent video overlays.
        window.setBackgroundDrawable(ColorDrawable(DashboardTheme.surface or 0xff000000.toInt()))
        window.decorView.alpha = 1f
        window.decorView.requestLayout()
        if (!panel.hasFocus()) panel.requestFocus(View.FOCUS_FORWARD)
        watch()
    }

    // Y is handled only by an open direct menu. A cancelled press,
    // device change or stray release cannot write a diagnostic.
    var exportKey: KeyEvent? = null
    var exportGrace = false
    val priorShortcut = shortcut
    shortcut = { event ->
        if (export != null && event.keyCode == KeyEvent.KEYCODE_BUTTON_Y && current() && isShowing) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0)
                exportKey = KeyEvent(event)
            if (event.action == KeyEvent.ACTION_UP) {
                val press = exportKey
                exportKey = null
                if (press != null && press.deviceId == event.deviceId && !event.isCanceled &&
                    !press.isCanceled && event.eventTime - press.eventTime >= 1000L) export()
            }
            true
        } else if ((event.keyCode == KeyEvent.KEYCODE_MENU || event.keyCode == KeyEvent.KEYCODE_BUTTON_START) &&
            current() && isShowing) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 && !event.isCanceled) {
                if (manualRetry) dismiss() else {
                    manualRetry = true
                    retried = true
                    recenter()
                }
            }
            true
        } else priorShortcut?.invoke(event) == true
    }
    check = Runnable {
        if (isShowing && current() && onPanelDraw != null) {
            if (retried && exportKey != null && !exportGrace) {
                // A blind export may start just before the second timeout.
                // Allow one release window, even if the panel never drew.
                exportGrace = true
                handler.postDelayed(check, 1800L)
            } else if (retried) {
                record(DirectMenuEvent.TIMEOUT)
                dismiss()
            } else {
                retried = true
                recenter()
            }
        }
    }
    addCleanup { stop(); shortcut = priorShortcut }
    record(DirectMenuEvent.OPEN)
    watch()
}
