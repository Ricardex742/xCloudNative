package com.xcloud.tclnative.ui

import android.graphics.Rect
import kotlin.math.roundToInt

internal data class PortraitPlaybackLayout(val video: Rect, val controls: Rect) {
    companion object {
        fun resolve(width: Int, height: Int, insets: Rect, aspect: Float): PortraitPlaybackLayout? {
            if (width < 1 || height <= width) return null
            val left = insets.left.coerceIn(0, width - 1)
            val right = (width - insets.right).coerceIn(left + 1, width)
            val top = insets.top.coerceIn(0, height - 2)
            val bottom = (height - insets.bottom).coerceIn(top + 2, height)
            val safeAspect = aspect.takeIf { it.isFinite() && it > 0f } ?: 16f / 9f
            val videoHeight = ((right - left) / safeAspect).roundToInt().coerceIn(1, ((bottom - top) / 2))
            val videoBottom = top + videoHeight
            return PortraitPlaybackLayout(Rect(left, top, right, videoBottom), Rect(left, videoBottom, right, bottom))
        }
    }
}
