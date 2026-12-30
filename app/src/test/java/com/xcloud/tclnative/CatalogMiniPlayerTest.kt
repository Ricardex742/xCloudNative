package com.xcloud.tclnative

import android.app.Activity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import com.xcloud.tclnative.ui.CatalogMiniPlayer
import com.xcloud.tclnative.ui.PlaybackRoot
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29, 34])
class CatalogMiniPlayerTest {
    @Test fun attachedVideoRemainsVisibleAcrossResizeAndTapRestoresOriginalGeometry() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup()
        val root = PlaybackRoot(activity.get())
        val video = FrameLayout(activity.get())
        val dashboard = View(activity.get())
        root.addView(video)
        root.addView(dashboard)
        activity.get().setContentView(root)
        val original = video.layoutParams
        fun layout(w: Int, h: Int) {
            root.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            root.layout(0,0,w,h)
        }
        layout(1920,1080)
        var detached = false
        video.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) = Unit
            override fun onViewDetachedFromWindow(view: View) { detached = true }
        })
        var resumes = 0
        val pip = CatalogMiniPlayer(root, video, "Resume") { resumes++ }
        layout(1920,1080)
        val hit = root.getChildAt(2)
        assertTrue(video.z > dashboard.z && hit.z > video.z)
        assertEquals(16 * video.height, 9 * video.width)
        assertTrue(video.left > 960 && video.bottom < 540)
        assertEquals(video.left, hit.left)
        val previousVideo = video.layoutParams
        val previousHit = hit.layoutParams
        repeat(40) { pip.position(1920, 1080) }
        assertSame(previousVideo, video.layoutParams)
        assertSame(previousHit, hit.layoutParams)
        layout(1280,720)
        assertTrue(video.right <= 1280 && video.bottom <= 720)
        fun touch(action: Int, x: Float, y: Float) {
            val event = MotionEvent.obtain(0,0,action,x,y,0)
            hit.dispatchTouchEvent(event)
            event.recycle()
        }
        touch(MotionEvent.ACTION_DOWN,1100f,90f)
        touch(MotionEvent.ACTION_UP,80f,610f)
        layout(1280,720)
        assertTrue(video.left < 640 && video.top > 360)
        assertEquals(0, resumes)
        hit.performClick()
        assertEquals(1, resumes)
        pip.close()
        assertSame(original, video.layoutParams)
        assertEquals(2, root.childCount)
        assertSame(root, video.parent)
        assertEquals(View.VISIBLE,video.visibility)
        assertFalse(detached)
        assertEquals(0f, video.translationZ,0f)
        activity.pause().stop().destroy()
    }
}
