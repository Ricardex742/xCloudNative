package com.xcloud.tclnative.ui

import android.app.Activity
import android.app.Presentation
import android.hardware.display.DisplayManager
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast

/** Reuse the EGL renderer. The controls and the activity window stay on the handheld. */
internal class ExternalPlayback(
    private val activity: Activity,
    private val local: FrameLayout,
    private val video: View,
    private val changed: () -> Unit
) : DisplayManager.DisplayListener {
    private val displays = activity.getSystemService(DisplayManager::class.java)
    private var presentation: Presentation? = null
    private var watching = false
    val external get() = presentation != null

    fun enable(enabled: Boolean) {
        if (watching == enabled) return
        watching = enabled
        if (enabled) {
            displays.registerDisplayListener(this, null)
            update()
        } else {
            displays.unregisterDisplayListener(this)
            restore()
        }
    }

    private fun restore() {
        val old = presentation ?: return
        presentation = null
        old.setOnDismissListener(null)
        (video.parent as? ViewGroup)?.removeView(video)
        local.addView(video, 0, FrameLayout.LayoutParams(-1,-1))
        old.dismiss()
        changed()
    }

    private fun update() {
        if (!watching) return
        val output = displays.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)
            .firstOrNull { it.isValid && it.displayId != local.display?.displayId }
        if (output?.displayId == presentation?.display?.displayId) return
        restore()
        if (output == null) return
        try {
            val page = Presentation(activity, output)
            val holder = FrameLayout(page.context)
            page.window?.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            page.setContentView(holder)
            page.show()
            presentation = page
            page.setOnDismissListener { if (presentation === page) restore() }
            local.removeView(video)
            holder.addView(video, FrameLayout.LayoutParams(-1,-1))
            changed()
        } catch (_: RuntimeException) {
            restore()
            Toast.makeText(activity, "A tela externa ficou indisponível.", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onDisplayAdded(displayId: Int) = update()
    override fun onDisplayRemoved(displayId: Int) = update()
    override fun onDisplayChanged(displayId: Int) = update()
}
