package com.xcloud.tclnative.renderer

import android.opengl.EGL14
import android.opengl.EGL15
import android.opengl.EGLDisplay
import android.opengl.EGLSync
import android.opengl.GLES20
import android.os.Build
import androidx.annotation.RequiresApi
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** A signal in one EGL command stream. The other stream must wait before using the texture. */
internal interface MotionFence : AutoCloseable {
    fun waitOnGpu(): Boolean
}

@RequiresApi(29)
private class EglMotionFence(private val display: EGLDisplay, private val sync: EGLSync) : MotionFence {
    override fun waitOnGpu(): Boolean {
        if (EGL14.eglGetCurrentDisplay() != display) return false
        if (EGL15.eglWaitSync(display, sync, 0)) return true
        // Some EGL implementations advertise fences but reject the server-side wait.
        EGL14.eglGetError()
        // A client wait must not consume a whole refresh on a busy driver.
        // Timeout follows the existing discard / retire path in both directions.
        return EGL15.eglClientWaitSync(display, sync, 0, 1_000_000L) == EGL15.EGL_CONDITION_SATISFIED
    }

    override fun close() { EGL15.eglDestroySync(display, sync) }

    companion object {
        private val attributes = longArrayOf(EGL14.EGL_NONE.toLong())
        fun insert(): MotionFence? {
            val display = EGL14.eglGetCurrentDisplay()
            if (display == EGL14.EGL_NO_DISPLAY) return null
            val sync = EGL15.eglCreateSync(display, EGL15.EGL_SYNC_FENCE, attributes, 0)
            if (sync == null || sync == EGL15.EGL_NO_SYNC) {
                EGL14.eglGetError()
                return null
            }
            // A wait in a different context cannot flush the sender's commands.
            GLES20.glFlush()
            return EglMotionFence(display, sync)
        }
    }
}

/**
 * One exchange per renderer. A generated texture stays leased until WebRTC releases its last
 * reference. The producer never waits for a readback of the finished interpolation, and the
 * consumer never has to drain the whole rendering context just to return a slot.
 */
internal class MotionTextureExchange(
    private val insert: () -> MotionFence? = {
        if (Build.VERSION.SDK_INT >= 29) EglMotionFence.insert() else null
    },
    private val finish: () -> Unit = { GLES20.glFinish() }
) {
    private class Lease(var ready: MotionFence?, var consumed: MotionFence? = null, var invalid: Boolean = false,
                        var counted: Boolean = false)
    private val leases = ConcurrentHashMap<Int, Lease>(2)
    @Volatile private var supported = true
    val available get() = supported
    val queued = AtomicLong()
    val drawn = AtomicLong()
    val discarded = AtomicLong()
    val failures = AtomicLong()

    private fun signal(): MotionFence? {
        val fence = runCatching { insert() }.getOrNull()
        if (fence == null) {
            supported = false
            failures.incrementAndGet()
        }
        return fence
    }

    private fun await(fence: MotionFence): Boolean {
        val safe = try { runCatching { fence.waitOnGpu() }.getOrDefault(false) }
            finally { fence.close() }
        if (!safe) {
            supported = false
            failures.incrementAndGet()
        }
        return safe
    }

    // Producer GL thread. False requests the original synchronous handoff.
    fun publish(texture: Int): Boolean {
        if (!supported) return false
        val ready = signal() ?: return false
        check(leases.putIfAbsent(texture, Lease(ready)) == null)
        queued.incrementAndGet()
        return true
    }

    // Renderer GL thread. Regular RGB frames have no lease. Fence the last read before
    // releasing the frame, even if the final Java reference is dropped on another thread.
    fun draw(texture: Int, render: (interpolated: Boolean) -> Unit) {
        val lease = leases[texture] ?: return render(false)
        if (lease.invalid) return
        val ready = lease.ready
        if (ready != null) {
            lease.ready = null
            if (!await(ready)) {
                lease.invalid = true
                discarded.incrementAndGet()
                return
            }
        }
        try {
            render(true)
            // WebRTC can draw the same buffer again for a frame listener. Count it only once.
            if (!lease.counted) {
                lease.counted = true
                drawn.incrementAndGet()
            }
        } finally {
            lease.consumed?.close()
            lease.consumed = signal()
            if (lease.consumed == null) finish()
        }
    }

    // Producer GL thread, after the last release. A dropped frame was never read by another
    // context, so queue order alone protects reuse. A failed return wait retires that texture.
    fun recycle(texture: Int): Boolean {
        val lease = leases.remove(texture) ?: return true
        lease.ready?.let {
            it.close()
            discarded.incrementAndGet()
        }
        return lease.consumed?.let(::await) ?: true
    }
}
