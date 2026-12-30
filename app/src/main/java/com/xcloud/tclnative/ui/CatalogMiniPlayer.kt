package com.xcloud.tclnative.ui

import android.content.Context
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import kotlin.math.abs

/** Resize before children are measured, including the first traversal after a rotation. */
internal class PlaybackRoot(context: Context) : FrameLayout(context) {
    var miniPlayer: CatalogMiniPlayer? = null

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        miniPlayer?.position(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.getSize(heightMeasureSpec))
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}

/** Keep the attached SurfaceView and decoder. Moving it between parents destroys the direct target. */
internal class CatalogMiniPlayer(
    private val root: PlaybackRoot,
    private val video: View,
    description: String,
    private val resume: () -> Unit
) {
    private val original = video.layoutParams
    private val originalZ = video.translationZ
    private val density = root.resources.displayMetrics.density
    private var dockRight = true
    private var dockBottom = false
    // Focus, drag and repeated measurement all run on the UI thread.
    private val lastBounds = Rect()
    private val area = Rect()
    private val origin = IntArray(2)
    private val focus = ViewTreeObserver.OnGlobalFocusChangeListener { _, target ->
        if (target != null && !root.isInTouchMode && target.width in 1..root.width / 2 &&
            target.height in 1..root.height / 2) {
            if (target.getGlobalVisibleRect(area)) {
                root.getLocationInWindow(origin)
                area.offset(-origin[0], -origin[1])
                if (Rect.intersects(area, lastBounds)) {
                    dockRight = area.centerX() < root.width / 2
                    dockBottom = area.centerY() < root.height / 2
                    position()
                }
            }
        }
    }
    private val frame = object : View(root.context) {
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private var startX = 0f
        private var startY = 0f
        private var moving = false

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = event.rawX
                    startY = event.rawY
                    moving = false
                }
                MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                    if (abs(event.rawX - startX) > slop || abs(event.rawY - startY) > slop) moving = true
                    if (moving) {
                        root.getLocationOnScreen(origin)
                        dockRight = event.rawX - origin[0] >= root.width / 2
                        dockBottom = event.rawY - origin[1] >= root.height / 2
                        position()
                    } else if (event.actionMasked == MotionEvent.ACTION_UP) performClick()
                }
            }
            return true
        }

        override fun performClick(): Boolean = super.performClick()
    }.apply {
        background = GradientDrawable().apply { setStroke((2 * density).toInt().coerceAtLeast(1), 0xb0ffffff.toInt()) }
        contentDescription = description
        setOnClickListener { resume() }
        isFocusable = false // The dashboard already exposes a focusable Resume action.
    }

    init {
        video.translationZ = 2 * density
        frame.translationZ = 3 * density
        root.addView(frame, FrameLayout.LayoutParams(1, 1))
        root.miniPlayer = this
        root.viewTreeObserver.addOnGlobalFocusChangeListener(focus)
        position()
    }

    internal fun position(w: Int = root.width, h: Int = root.height) {
        if (w < 16 || h < 9) return
        val unit = minOf(w / 60, h / 27).coerceAtLeast(1)
        val pad = minOf((12 * density).toInt(), w / 24, h / 24)
        val x = if (dockRight) w - pad - 16 * unit else pad
        val y = if (dockBottom) h - pad - 9 * unit else pad
        if (lastBounds.left == x && lastBounds.top == y &&
            lastBounds.width() == 16 * unit && lastBounds.height() == 9 * unit) return
        lastBounds.set(x, y, x + 16 * unit, y + 9 * unit)
        fun params() = FrameLayout.LayoutParams(lastBounds.width(), lastBounds.height(), Gravity.TOP or
            if (root.layoutDirection == View.LAYOUT_DIRECTION_RTL) Gravity.END else Gravity.START).apply {
            leftMargin = x
            topMargin = y
        }
        video.layoutParams = params()
        frame.layoutParams = params()
    }

    fun close() {
        root.miniPlayer = null
        root.viewTreeObserver.removeOnGlobalFocusChangeListener(focus)
        root.removeView(frame)
        video.translationZ = originalZ
        video.layoutParams = original
    }
}
