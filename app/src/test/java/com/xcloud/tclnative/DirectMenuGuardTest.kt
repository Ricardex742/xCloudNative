package com.xcloud.tclnative

import android.app.Activity
import android.graphics.Canvas
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import com.xcloud.tclnative.diagnostics.DirectPerformance
import com.xcloud.tclnative.ui.dashboard.ConsoleDialog
import com.xcloud.tclnative.ui.dashboard.GameMenuPanel
import com.xcloud.tclnative.ui.dashboard.guardDirectMenu
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w1280dp-h720dp-land-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class DirectMenuGuardTest {
    private fun waitMs(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun withMenu(current: () -> Boolean = { true }, check: (ConsoleDialog, DirectPerformance) -> Unit) {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val p = DirectPerformance().apply { begin(0) }
        val dialog = GameMenuPanel.show(controller.get(), emptyList(), {}, directTv = true)
        try {
            assertEquals(0, dialog.window!!.attributes.windowAnimations)
            dialog.panel.visibility = View.INVISIBLE
            dialog.guardDirectMenu(p, current)
            check(dialog, p)
        } finally {
            dialog.dismiss()
            controller.pause().stop().destroy()
        }
    }

    @Test fun undrawnPanelGetsOneRetryThenReleasesFocus() = withMenu { dialog, p ->
        waitMs(675)
        assertTrue(dialog.isShowing)
        assertEquals(Gravity.CENTER, dialog.window!!.attributes.gravity)
        waitMs(675)
        assertFalse(dialog.isShowing)
        assertNull(dialog.onPanelDraw)
        val row = p.finish().single()
        assertEquals(1, row.menuOpened)
        assertEquals(1, row.menuRetried)
        assertEquals(1, row.menuTimeouts)
        assertEquals(0, row.menuDrawn)
    }

    @Test fun drawnAfterRetryStaysOpenAndStopsWatching() = withMenu { dialog, p ->
        waitMs(680)
        dialog.panel.visibility = View.VISIBLE
        waitMs(30)
        dialog.panel.draw(Canvas())
        waitMs(1500)
        assertTrue(dialog.isShowing)
        assertNull(dialog.onPanelDraw)
        val row = p.finish().single()
        assertEquals(1, row.menuDrawn)
        assertEquals(0, row.menuTimeouts)
    }

    @Test fun controllerCanRecenterEvenWhenAndroidAlreadyReportedADraw() = withMenu { dialog, p ->
        dialog.panel.visibility = View.VISIBLE
        waitMs(50)
        dialog.panel.draw(Canvas())
        assertNull(dialog.onPanelDraw)
        dialog.window!!.setGravity(Gravity.LEFT)
        val shortcut = checkNotNull(dialog.shortcut)
        assertFalse(shortcut(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_B)))
        assertTrue(shortcut(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_START)))
        assertTrue(shortcut(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_START)))
        assertEquals(Gravity.CENTER, dialog.window!!.attributes.gravity)
        assertTrue(dialog.isShowing)
        assertEquals(1, p.finish().single().menuRetried)
    }

    @Test fun cancelledPanelCannotRetryAfterBack() = withMenu { dialog, p ->
        dialog.dismiss()
        waitMs(1500)
        assertNull(dialog.onPanelDraw)
        assertEquals(0, p.finish().single().menuRetried)
    }

    @Test fun inactivePlaybackCannotRetargetDialog() = withMenu({ false }) { dialog, p ->
        waitMs(1500)
        assertTrue(dialog.isShowing)
        assertEquals(0, p.finish().single().menuRetried)
    }
}
