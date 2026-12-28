package com.xcloud.tclnative.renderer

import android.opengl.GLES20
import android.opengl.GLES30
import org.webrtc.Fsr1Drawer
import org.webrtc.GlTextureFrameBuffer
import org.webrtc.GlUtil
import org.webrtc.RendererCommon
import org.webrtc.TvUhdPresenter

/**
 * Dedicated full-screen video Surface. Apply the profile once on the decoded grid,
 * then let the linear sampler expand it. A 1080p input costs one 7.91 MiB target
 * regardless of panel resolution. No readback, queue or previous frame.
 */
internal class TvScalePass {
    private var source: Target? = null
    private var mutableOnly = false
    private var copy: RendererCommon.GlDrawer? = null
    private var uhd: TvUhdPresenter? = null
    private var triangleRejected = false
    private var doubled = false
    private val identity = floatArrayOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f)
    private val target = IntArray(1)
    private val color = intArrayOf(GLES20.GL_COLOR_ATTACHMENT0)
    private val windowColor = intArrayOf(GLES30.GL_COLOR)
    private var invalidate = false
    private var discardWindow = false
    @Volatile var presentation = "idle"
        private set
    @Volatile var storage = "idle"
        private set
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
            if (source == null)
                invalidate = GLES20.glGetString(GLES20.GL_VERSION)?.startsWith("OpenGL ES 3.") == true
            // EglRenderer cleared the window just before calling the drawer.
            // Discard before switching targets so a tiler need not store that
            // clear, and again on return to avoid reloading the old window.
            discardWindow = invalidate && width == 3840 && !GLES20.glIsEnabled(GLES20.GL_BLEND)
            if (discardWindow) discardWindowColor()
            val buffer = source?.takeIf { it.width == fw && it.height == fh } ?: run {
                source?.release()
                source = null
                allocate(fw, fh).also {
                    source = it
                    storage = if (it.legacy == null) "immutable" else "mutable"
                }
            }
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

    private fun discardWindowColor() {
        // GL_COLOR is for framebuffer zero. The offscreen texture instead
        // uses GL_COLOR_ATTACHMENT0 and stays live through the final sample.
        GLES30.glInvalidateFramebuffer(GLES20.GL_FRAMEBUFFER, 1, windowColor, 0)
    }

    fun restore() {
        renderingUhd = false
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
    }

    fun present(width: Int, height: Int): Boolean {
        val buffer = source ?: return false
        return try {
            if (discardWindow) discardWindowColor()
            val exact = width == 3840 && height == 2160 && buffer.width == 1920 && buffer.height == 1080
            if (exact != doubled) {
                releasePresenters()
                doubled = exact
            }
            if (!exact || !discardWindow || !presentTriangle(buffer.textureId)) {
                val drawer = copy ?: Fsr1Drawer.videoCopyDrawer(exact).also { copy = it }
                drawer.drawRgb(buffer.textureId, identity, buffer.width, buffer.height, 0, 0, width, height)
                presentation = "quad"
            } else {
                presentation = "triangle"
            }
            active = true
            true
        } catch (_: RuntimeException) {
            reject()
            false
        }
    }

    private fun presentTriangle(texture: Int): Boolean {
        if (triangleRejected) return false
        return try {
            val presenter = uhd ?: TvUhdPresenter().also { uhd = it }
            presenter.draw(texture)
            true
        } catch (_: RuntimeException) {
            // The source is still live. Retry this frame with the original
            // quad instead of lowering the resolution or redrawing the filter.
            triangleRejected = true
            uhd?.release()
            uhd = null
            for (i in 0..7) if (GLES20.glGetError() == GLES20.GL_NO_ERROR) break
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
        presentation = "idle"
        storage = "idle"
        source?.release()
        source = null
        releasePresenters()
    }

    private fun releasePresenters() {
        uhd?.release()
        uhd = null
        copy?.release()
        copy = null
    }

    // One immutable mip level lets a GLES3 driver choose a renderable,
    // sampleable layout up front. Keep WebRTC's existing allocator on ES2
    // and retry the same frame with it if storage is unsupported.
    private class Target(val width: Int, val height: Int, val textureId: Int,
                         val frameBufferId: Int, val legacy: GlTextureFrameBuffer? = null) {
        fun release() {
            if (legacy != null) legacy.release() else {
                GLES20.glDeleteFramebuffers(1, intArrayOf(frameBufferId), 0)
                GLES20.glDeleteTextures(1, intArrayOf(textureId), 0)
            }
        }
    }

    private fun allocate(w: Int, h: Int): Target {
        if (invalidate && !mutableOnly) {
            val fbo = IntArray(1)
            var texture = 0
            try {
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
                texture = GlUtil.generateTexture(GLES20.GL_TEXTURE_2D)
                check(texture != 0)
                GLES30.glTexStorage2D(GLES20.GL_TEXTURE_2D, 1, GLES30.GL_RGBA8, w, h)
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
                GLES20.glGenFramebuffers(1, fbo, 0)
                check(fbo[0] != 0)
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo[0])
                GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
                    GLES20.GL_TEXTURE_2D, texture, 0)
                check(GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) == GLES20.GL_FRAMEBUFFER_COMPLETE)
                GlUtil.checkNoGLES2Error("TV source storage")
                return Target(w, h, texture, fbo[0])
            } catch (_: RuntimeException) {
                mutableOnly = true
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
                if (fbo[0] != 0) GLES20.glDeleteFramebuffers(1, fbo, 0)
                if (texture != 0) GLES20.glDeleteTextures(1, intArrayOf(texture), 0)
                for (i in 0..7) if (GLES20.glGetError() == GLES20.GL_NO_ERROR) break
            }
        }
        val legacy = GlTextureFrameBuffer(GLES20.GL_RGBA)
        try {
            legacy.setSize(w, h)
            return Target(w, h, legacy.textureId, legacy.frameBufferId, legacy)
        } catch (error: RuntimeException) {
            legacy.release()
            throw error
        }
    }

    companion object {
        fun fits(fw: Int, fh: Int, x: Int, y: Int, width: Int, height: Int) =
            x == 0 && y == 0 && fw in 1..1920 && fh in 1..1080 && fw * 9 == fh * 16 &&
                (width == 3840 && height == 2160 || width == 2560 && height == 1440)
    }
}
