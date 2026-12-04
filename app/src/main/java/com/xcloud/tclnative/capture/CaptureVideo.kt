package com.xcloud.tclnative.capture

import android.graphics.Bitmap
import android.graphics.Matrix
import android.opengl.GLES20
import org.webrtc.EglBase
import org.webrtc.GlRectDrawer
import org.webrtc.VideoFrame
import org.webrtc.VideoFrameDrawer
import java.io.Closeable
import java.nio.ByteBuffer
import kotlin.math.roundToInt

internal data class CaptureSize(val width: Int, val height: Int) {
    companion object {
        fun fit(width: Int, height: Int, maxWidth: Int, maxHeight: Int, alignment: Int = 1): CaptureSize {
            require(width > 0 && height > 0)
            val scale = minOf(1.0, maxWidth.toDouble() / width, maxHeight.toDouble() / height)
            fun dimension(value: Int) = ((value * scale).roundToInt() / alignment * alignment).coerceAtLeast(alignment)
            return CaptureSize(dimension(width), dimension(height))
        }
    }
}

/** This drawer and EGL surface belong to the capture worker. The player renders independently. */
internal class CaptureVideoDrawer(val egl: EglBase) : Closeable {
    private val drawer = GlRectDrawer()
    private val frames = VideoFrameDrawer()

    fun draw(frame: VideoFrame, output: CaptureSize, readback: Boolean = false) {
        val viewport = CaptureSize.fit(frame.rotatedWidth, frame.rotatedHeight, output.width, output.height)
        // Allow onscreen recording to fill an upscaled encoder viewport as well.
        val scale = minOf(output.width.toFloat() / viewport.width, output.height.toFloat() / viewport.height)
        val width = (viewport.width * scale).roundToInt().coerceIn(1, output.width)
        val height = (viewport.height * scale).roundToInt().coerceIn(1, output.height)
        val flip = if (readback) Matrix().apply { setScale(1f, -1f, .5f, .5f) } else null
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        frames.drawFrame(frame, drawer, flip, (output.width - width) / 2, (output.height - height) / 2, width, height)
    }

    override fun close() {
        try {
            frames.release()
            drawer.release()
        } finally {
            egl.release()
        }
    }
}

internal fun originalVideoBitmap(sharedContext: EglBase.Context, frame: VideoFrame): Bitmap {
    val size = CaptureSize.fit(frame.rotatedWidth, frame.rotatedHeight, 4096, 4096)
    val egl = EglBase.create(sharedContext, EglBase.CONFIG_PIXEL_RGBA_BUFFER)
    var drawer: CaptureVideoDrawer? = null
    try {
        egl.createPbufferSurface(size.width, size.height)
        egl.makeCurrent()
        drawer = CaptureVideoDrawer(egl)
        drawer.draw(frame, size, readback = true)
        val pixels = ByteBuffer.allocateDirect(size.width * size.height * 4)
        GLES20.glReadPixels(0, 0, size.width, size.height, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixels)
        check(GLES20.glGetError() == GLES20.GL_NO_ERROR) { "CAPTURE_READBACK" }
        pixels.rewind()
        return Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888).apply { copyPixelsFromBuffer(pixels) }
    } finally {
        if (drawer != null) drawer.close() else egl.release()
    }
}
