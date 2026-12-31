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
import org.robolectric.util.ReflectionHelpers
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

    // A software draw alone does not promote the simulated dialog window to VISIBLE.
    private fun windowVisibility(dialog: ConsoleDialog, value: Int) {
        val info = ReflectionHelpers.getField<Any>(dialog.panel,"mAttachInfo")
        ReflectionHelpers.setField(info,"mWindowVisibility",value)
    }

    private fun withMenu(current: () -> Boolean = { true }, register: ((Runnable) -> Boolean)? = null, export: (() -> Unit)? = null, check: (ConsoleDialog, DirectPerformance) -> Unit) {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val p = DirectPerformance().apply { begin(0) }
        val dialog = GameMenuPanel.show(controller.get(), emptyList(), {}, directTv = true)
        try {
            assertEquals(0, dialog.window!!.attributes.windowAnimations)
            assertEquals(android.graphics.PixelFormat.OPAQUE, dialog.window!!.attributes.format)
            assertEquals(255, android.graphics.Color.alpha(
                (dialog.window!!.decorView.background as android.graphics.drawable.ColorDrawable).color))
            dialog.panel.visibility = View.INVISIBLE
            waitMs(30)
            windowVisibility(dialog, View.VISIBLE)
            dialog.guardDirectMenu(p, register, export, current)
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

    @Test fun drawingWithoutACommittedFrameCannotKeepTheController() {
        val pending = mutableListOf<Runnable>()
        withMenu(register = { pending.add(it) }) { dialog,p ->
            dialog.panel.visibility = View.VISIBLE
            waitMs(60)
            dialog.panel.draw(Canvas())
            assertEquals(1,pending.size)
            waitMs(640)
            dialog.panel.draw(Canvas())
            assertEquals(2,pending.size)
            pending.first().run() // stale acknowledgement from the first position
            waitMs(660)
            assertFalse(dialog.isShowing)
            pending.last().run()
            val row = p.finish().single()
            assertEquals(1,row.menuDrawn)
            assertEquals(0,row.menuCommitted)
            assertEquals(1,row.menuTimeouts)
        }
    }

    @Test fun committedSurfaceCanStillBeRecoveredWithoutBack() {
        val pending = mutableListOf<Runnable>()
        withMenu(register = { pending.add(it) }) { dialog,p ->
            dialog.panel.visibility = View.VISIBLE
            waitMs(60)
            dialog.panel.draw(Canvas())
            pending.single().run()
            waitMs(1450)
            assertTrue(dialog.isShowing)
            val shortcut = checkNotNull(dialog.shortcut)
            shortcut(KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_BUTTON_START))
            shortcut(KeyEvent(0,1,KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_BUTTON_START,1))
            assertTrue(dialog.isShowing)
            shortcut(KeyEvent(KeyEvent.ACTION_UP,KeyEvent.KEYCODE_BUTTON_START))
            shortcut(KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_BUTTON_START))
            waitMs(1450)
            assertFalse(dialog.isShowing)
            val row = p.finish().single()
            assertEquals(1,row.menuCommitted)
            assertEquals(1,row.menuRetried)
            assertEquals(0,row.menuTimeouts)
        }
    }

    @Test fun hiddenWindowDrawingItsChildrenStillTimesOut() = withMenu { dialog, p ->
        dialog.panel.visibility = View.VISIBLE
        waitMs(50)
        windowVisibility(dialog, View.GONE)
        dialog.panel.draw(Canvas())
        waitMs(680)
        windowVisibility(dialog, View.GONE)
        dialog.panel.draw(Canvas())
        waitMs(670)
        assertFalse(dialog.isShowing)
        val row = p.finish().single()
        assertEquals(0,row.menuDrawn)
        assertEquals(1,row.menuTimeouts)
    }

    @Test fun blindExportSurvivesTheSecondTimeoutButCannotTrapFocus() {
        var exports = 0
        withMenu(export = { exports++ }) { dialog, _ ->
            waitMs(1100)
            val key = checkNotNull(dialog.shortcut)
            key(KeyEvent(1100,1100,KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_BUTTON_Y,0))
            waitMs(1200)
            assertTrue(dialog.isShowing)
            key(KeyEvent(1100,2300,KeyEvent.ACTION_UP,KeyEvent.KEYCODE_BUTTON_Y,0))
            assertEquals(1,exports)
            waitMs(900)
            assertFalse(dialog.isShowing)
        }
    }

    @Test fun heldYExportsOnceAndKeepsTheDirectReportRunning() {
        var exports = 0
        withMenu(export = { exports++ }) { dialog, performance ->
            val key = checkNotNull(dialog.shortcut)
            fun press(action: Int, time: Long, repeats: Int = 0) =
                key(KeyEvent(0,time,action,KeyEvent.KEYCODE_BUTTON_Y,repeats))
            press(KeyEvent.ACTION_UP,1200)
            press(KeyEvent.ACTION_DOWN,1400)
            press(KeyEvent.ACTION_UP,2100)
            assertEquals(0,exports)
            press(KeyEvent.ACTION_DOWN,2200)
            press(KeyEvent.ACTION_DOWN,3000,2)
            press(KeyEvent.ACTION_UP,3400)
            press(KeyEvent.ACTION_UP,3500)
            assertEquals(1,exports)
            assertEquals(1,performance.snapshot().single().menuOpened)
            key(KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_BUTTON_START))
            assertEquals(1,performance.finish().single().menuRetried)
        }
    }

    @Test fun asyncMenuRestoresTheSameSurfaceOnDismissal() {
        val owner = Robolectric.buildActivity(Activity::class.java).setup()
        val video = com.xcloud.tclnative.renderer.AiPqSurfaceRenderer(owner.get())
        val layer = android.view.SurfaceView(owner.get())
        ReflectionHelpers.setField(video, "directView", layer)
        video.addView(layer)
        video.layout(0, 0, 1280, 720)
        layer.layout(0, 0, 1280, 720)
        layer.translationX = 4f
        val holder = layer.holder
        val dialog = GameMenuPanel.show(owner.get(), emptyList(), {}, directTv = true, coverVideo = true)
        try {
            val first = video.coverDirectVideo()
            dialog.addCleanup(video.coverDirectVideo())
            first()
            first()
            assertEquals(0f,layer.alpha)
            assertTrue(layer.translationX >= 1280)
            assertEquals(View.VISIBLE, layer.visibility)
            dialog.dismiss()
            waitMs(50)
            assertEquals(4f, layer.translationX)
            assertEquals(1f,layer.alpha)
            assertSame(holder, layer.holder)
            assertSame(video, layer.parent)
        } finally {
            dialog.dismiss()
            owner.pause().stop().destroy()
        }
    }

    @Test @Config(sdk = [29, 34])
    fun reopeningTheMenuBeforeTheNextTraversalKeepsOnlyTheCurrentCover() {
        val owner = Robolectric.buildActivity(Activity::class.java).setup()
        val video = com.xcloud.tclnative.renderer.AiPqSurfaceRenderer(owner.get())
        val layer = android.view.SurfaceView(owner.get())
        ReflectionHelpers.setField(video, "directView", layer)
        video.addView(layer)
        video.layout(0, 0, 1280, 720)
        layer.layout(0, 0, 1280, 720)
        layer.translationX = 7f
        val holder = layer.holder
        try {
            video.coverDirectVideo().invoke()
            val close = video.coverDirectVideo()
            waitMs(64)
            assertEquals(0f, layer.alpha)
            assertTrue(layer.translationX >= 1280)
            close()
            close()
            waitMs(64)
            assertEquals(7f, layer.translationX)
            assertEquals(1f, layer.alpha)
            assertSame(holder, layer.holder)
            assertSame(video, layer.parent)
        } finally { owner.pause().stop().destroy() }
    }

    @Test @Config(sdk = [28, 29, 34])
    fun asyncMenuCoversVideoPlaneAndKeepsPanelCentered() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val dialog = GameMenuPanel.show(controller.get(), emptyList(), {}, directTv = true, coverVideo = true)
        try {
            waitMs(40)
            val frame = dialog.window!!.attributes
            assertEquals(android.graphics.PixelFormat.OPAQUE, frame.format)
            assertEquals(-1, frame.width)
            assertEquals(-1, frame.height)
            val lp = dialog.panel.layoutParams as android.widget.FrameLayout.LayoutParams
            assertEquals(Gravity.CENTER, lp.gravity)
            assertTrue(lp.width in 1 until 1280)
            assertTrue(dialog.isShowing)
        } finally {
            dialog.dismiss()
            controller.pause().stop().destroy()
        }
    }
}
