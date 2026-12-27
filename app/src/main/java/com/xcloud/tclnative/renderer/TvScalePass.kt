package com.xcloud.tclnative.renderer

import android.opengl.GLES20
import android.opengl.GLES30
import org.webrtc.Fsr1Drawer
import org.webrtc.GlTextureFrameBuffer
import org.webrtc.RendererCommon

/**
 * Dedicated full-screen video Surface. Apply the profile once on the decoded grid,
 * then let the linear sampler expand it. A 1080p input costs one 7.91 MiB target
 * regardless of panel resolution. No readback, queue or previous frame.
 */
internal class TvScalePass {
    private var source: GlTextureFrameBuffer? = null
    private var copy: RendererCommon.GlDrawer? = null
    private var doubled = false
    private val identity = floatArrayOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f)
    private val target = IntArray(1)
    private val color = intArrayOf(GLES20.GL_COLOR_ATTACHMENT0)
    private var invalidate = false
    private var rejected = false
    val bytes: Long get() = source?.let { 4L * it.width * it.height } ?: 0L
    var renderingUhd = false
        private set
    @Volatile var enabled = false
    @Volatile var onFailure: (() -> Unit)? = null
    @Volatile var active = false
        private set

    fun begin(fw: Int, fh: Int, x: Int, y: Int, width: Int, height: Int): Boolean {
        if (!enabled || rejected || !fits(fw, fh, x, y, width, height)) {
            if (source != null) release()
            return false
        }
        // Do not intercept WebRTC bitmap callbacks or a clipped sub-viewport.
        GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, target, 0)
        if (target[0] != 0 || GLES20.glIsEnabled(GLES20.GL_SCISSOR_TEST)) return false
        try {
            val buffer = source ?: GlTextureFrameBuffer(GLES20.GL_RGBA).also {
                source = it
                invalidate = GLES20.glGetString(GLES20.GL_VERSION)?.startsWith("OpenGL ES 3.") == true
            }
            buffer.setSize(fw, fh)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, buffer.frameBufferId)
            // The private attachment is fully overwritten. A tile GPU can
            // skip loading up to 7.91 MiB of obsolete color per 1080p frame.
            if (invalidate) GLES30.glInvalidateFramebuffer(GLES20.GL_FRAMEBUFFER, 1, color, 0)
            renderingUhd = width == 3840
            return true
        } catch (_: RuntimeException) {
            reject()
            return false
        }
    }

    fun restore() {
        renderingUhd = false
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
    }

    fun present(width: Int, height: Int): Boolean {
        val buffer = source ?: return false
        return try {
            val exact = width == 3840 && height == 2160 && buffer.width == 1920 && buffer.height == 1080
            if (exact != doubled) {
                copy?.release()
                copy = null
                doubled = exact
            }
            val drawer = copy ?: Fsr1Drawer.videoCopyDrawer(exact).also { copy = it }
            drawer.drawRgb(buffer.textureId, identity, buffer.width, buffer.height, 0, 0, width, height)
            active = true
            true
        } catch (_: RuntimeException) {
            reject()
            false
        }
    }

    private fun reject() {
        rejected = true
        restore()
        release()
        onFailure?.invoke()
    }

    fun release() {
        active = false
        source?.release()
        source = null
        copy?.release()
        copy = null
    }

    companion object {
        fun fits(fw: Int, fh: Int, x: Int, y: Int, width: Int, height: Int) =
            x == 0 && y == 0 && fw in 1..1920 && fh in 1..1080 && fw * 9 == fh * 16 &&
                (width == 3840 && height == 2160 || width == 2560 && height == 1440)
    }
}
