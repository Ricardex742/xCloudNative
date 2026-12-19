package com.xcloud.tclnative.renderer

import com.xcloud.tclnative.settings.FsrOutput
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Buffer pixels are independent from Android UI/touch pixels. No stream or display-mode changes. */
object FsrOutputPolicy {
    fun target(output: FsrOutput,windowWidth: Int,windowHeight: Int,viewport: VideoViewport,
               physicalWidth: Int,physicalHeight: Int,isTv: Boolean,fullScreen: Boolean=true): VideoViewport? {
        if(windowWidth<=0 || windowHeight<=0 || viewport.width<=0 || viewport.height<=0) return null
        var scale=1.0
        if(physicalWidth>0 && physicalHeight>0) {
            val long=max(physicalWidth,physicalHeight).toDouble()
            val short=min(physicalWidth,physicalHeight).toDouble()
            val pw=if(windowWidth>=windowHeight) long else short
            val ph=if(windowWidth>=windowHeight) short else long
            val available=min(pw/windowWidth,ph/windowHeight)
            scale=if(output!=FsrOutput.AUTO && isTv && fullScreen) available else min(1.0,available)
        }
        val width=viewport.width*scale
        val height=viewport.height*scale
        val longCap=when(output) { FsrOutput.AUTO -> 1920.0;FsrOutput.QHD_1440 -> 2560.0;FsrOutput.UHD_4K -> 3840.0 }
        val shortCap=when(output) { FsrOutput.AUTO -> 1080.0;FsrOutput.QHD_1440 -> 1440.0;FsrOutput.UHD_4K -> 2160.0 }
        val cap=min(1.0,min(longCap/max(width,height),shortCap/min(width,height)))
        return VideoViewport((width*cap).roundToInt().coerceAtLeast(1),(height*cap).roundToInt().coerceAtLeast(1))
    }
}

/** Window, panel and memory constraints sampled together on a layout or setting change. */
internal class SurfaceGeometry(
    private val windowWidth: Int,
    private val windowHeight: Int,
    private val viewport: VideoViewport,
    private val physicalWidth: Int,
    private val physicalHeight: Int,
    private val tv: Boolean,
    private val fullScreen: Boolean,
    constrainedMemory: Boolean,
    compactVideo: Boolean
) {
    val largeMobile = SurfaceMemoryBudget.applyLimit(windowWidth, windowHeight, tv)
    val constrainedTv = tv && (SurfaceMemoryBudget.applyLimit(windowWidth, windowHeight, tv, constrainedMemory) ||
        (fullScreen && SurfaceMemoryBudget.applyLimit(physicalWidth, physicalHeight, tv, constrainedMemory)))
    private val capFullHd = largeMobile || constrainedTv || constrainedMemory || compactVideo

    fun target(output: FsrOutput, maxShortEdge: Int, limit: SurfaceOutputLimit): VideoViewport? {
        val selected = FsrOutputPolicy.target(output, windowWidth, windowHeight, viewport,
            physicalWidth, physicalHeight, tv, fullScreen) ?: return null
        val shortEdge = min(selected.width, selected.height)
        val bounded = if (shortEdge <= maxShortEdge) selected else {
            // Preserve the performance budget's round-down before applying memory and driver caps.
            val scale = maxShortEdge.toDouble() / shortEdge
            VideoViewport((selected.width * scale).toInt().coerceAtLeast(1),
                (selected.height * scale).toInt().coerceAtLeast(1))
        }
        return limit.limit(if (capFullHd) SurfaceMemoryBudget.cap(bounded) else bounded)
    }

    fun fitsFullHdSource(sourceWidth: Int, sourceHeight: Int) =
        tv && fullScreen && sourceWidth == 1920 && sourceHeight == 1080 &&
            viewport.width >= 1920 && viewport.height >= 1080 && viewport.width * 9 == viewport.height * 16
}
