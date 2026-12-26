package com.xcloud.tclnative.ui.dashboard

/**
 * Imported scenes use a 1920 x 1080 stage. Preserve the entire short axis and
 * the middle 60% of the long axis at uniform scale. Only the two outer bands
 * absorb extra width/height. Integer clip boundaries avoid double blending.
 */
internal class WallpaperViewport(width: Int, height: Int) {
    val horizontal = width * 9L >= height * 16L
    val scale = minOf(width / 1920f, height / 1080f)
    private val length = if (horizontal) width else height
    private val stage = if (horizontal) 1920f else 1080f
    private val border = stage * .20f
    private val centerOffset = (length - stage * scale) * .5f
    private val boundary = centerOffset + border * scale
    private val outerScale = boundary / border
    val bands = if (centerOffset < .5f) 1 else 3
    val cut = (boundary + .5f).toInt()
    fun stretch(band: Int) = if (band == 1) scale else outerScale
    fun offset(band: Int) = when (band) {
        0 -> 0f
        1 -> centerOffset
        else -> length - outerScale * stage
    }
}
