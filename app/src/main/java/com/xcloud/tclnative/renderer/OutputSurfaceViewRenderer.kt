package com.xcloud.tclnative.renderer

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.SurfaceHolder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import org.webrtc.SurfaceEglRenderer
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoFrame
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.coroutines.EmptyCoroutineContext

/** Keep stock WebRTC/EGL rendering and gate frames when the native window is being retired. */
open class OutputSurfaceViewRenderer(context: Context): SurfaceViewRenderer(context) {
    // The Java superclass calls getHolder() in its constructor. lateinit avoids replacing that proxy.
    private lateinit var sizedHolder: OutputSurfaceHolder
    var onBufferFailure: (() -> Unit)?=null
    var onSurfaceReleaseDelay: (() -> Unit)? = null
    override fun getHolder(): SurfaceHolder {
        if(!::sizedHolder.isInitialized) sizedHolder=OutputSurfaceHolder(super.getHolder(),
            releaseDelayed = { onSurfaceReleaseDelay?.invoke() }) { onBufferFailure?.invoke() }
        return sizedHolder
    }
    override fun onFrame(frame: VideoFrame) {
        if (sizedHolder.acceptsFrames) super.onFrame(frame)
    }
    fun setOutputBuffer(size: VideoViewport?) { (holder as OutputSurfaceHolder).setOutput(size) }
    internal suspend fun retireEglSurface() { (holder as OutputSurfaceHolder).retireEglSurface() }

    /** Register before attaching the view, while the EGL thread cannot be submitting frames. */
    internal fun addFrameSubmissionListener(submitted: () -> Unit) {
        val egl = checkNotNull((holder as OutputSurfaceHolder).eglRenderer) {
            "The pinned WebRTC renderer did not register its EGL surface callback"
        }
        egl.addRenderListener { submitted() }
    }
}

/** WebRTC re-applies setSizeFromLayout on layout/frame changes; retain the requested buffer size. */
internal class OutputSurfaceHolder(
    private val original: SurfaceHolder,
    private val releaseDelayed: () -> Unit = {},
    private val destroyWaitMs: Long = 150,
    private val releaseOnWorker: (Runnable) -> Unit = { Dispatchers.IO.dispatch(EmptyCoroutineContext, it) },
    private val failed: () -> Unit
) : SurfaceHolder by original {
    private class Release {
        val completion = CompletableDeferred<Unit>()
        val acknowledged = CountDownLatch(1)
        var delayReported = false

        fun fail(error: RuntimeException) {
            completion.completeExceptionally(error)
            acknowledged.countDown()
        }
    }

    private val main = Handler(Looper.getMainLooper())
    internal var eglRenderer: SurfaceEglRenderer? = null
        private set
    private var eglCallback: SurfaceHolder.Callback? = null
    private var available: SurfaceHolder? = null
    private var pendingRelease: Release? = null
    private var retiring = false
    @Volatile var acceptsFrames = false
        private set

    override fun addCallback(callback: SurfaceHolder.Callback) {
        // SurfaceViewRenderer registers its SurfaceEglRenderer through our holder in M137.
        if (callback !is SurfaceEglRenderer) {
            original.addCallback(callback)
            return
        }
        eglRenderer = callback
        val lifecycle = object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                available = holder
                attachAvailable(callback)
            }
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                if (acceptsFrames) callback.surfaceChanged(holder, format, width, height)
            }
            override fun surfaceDestroyed(holder: SurfaceHolder) {
                available = null
                val release = requestRelease(callback)
                // Usually EGL acknowledges before returning to Android. A stuck driver must
                // not hold the UI indefinitely, and the old renderer still owns its EGL window.
                val acknowledged = try {
                    release.acknowledged.await(destroyWaitMs, TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    false
                }
                if ((!acknowledged || release.completion.isCancelled) && !release.delayReported) {
                    release.delayReported = true
                    releaseDelayed()
                }
            }
        }
        eglCallback = lifecycle
        original.addCallback(lifecycle)
    }

    override fun removeCallback(callback: SurfaceHolder.Callback) {
        if (callback === eglRenderer) {
            original.removeCallback(checkNotNull(eglCallback))
            eglRenderer = null
            eglCallback = null
            available = null
            acceptsFrames = false
        } else original.removeCallback(callback)
    }

    /** Stop reopening the Surface while waiting for EGL to finish with its native window. */
    suspend fun retireEglSurface() {
        val callback = eglRenderer ?: return
        retiring = true
        try {
            requestRelease(callback).completion.await()
        } finally {
            // A failed driver callback must not retain the view or be retried on destruction.
            removeCallback(callback)
        }
    }

    private fun attachAvailable(callback: SurfaceEglRenderer) {
        if (retiring || pendingRelease != null || eglRenderer !== callback) return
        val holder = available?.takeIf { it.surface.isValid } ?: return
        callback.surfaceCreated(holder)
        acceptsFrames = true
    }

    private fun requestRelease(callback: SurfaceEglRenderer): Release {
        acceptsFrames = false
        pendingRelease?.let { return it }
        val release = Release()
        pendingRelease = release
        val work = Runnable {
            try {
                callback.releaseEglSurface {
                    if (!release.completion.complete(Unit)) return@releaseEglSurface
                    release.acknowledged.countDown()
                    main.post {
                        if (pendingRelease === release) {
                            pendingRelease = null
                            attachAvailable(callback)
                        }
                    }
                }
            } catch (error: RuntimeException) {
                release.fail(error)
            }
        }
        try {
            releaseOnWorker(work)
        } catch (error: RuntimeException) {
            release.fail(error)
        }
        return release
    }

    private var output: VideoViewport?=null
    private var applied: VideoViewport?=null
    private var layoutApplied=false
    fun setOutput(size: VideoViewport?) {
        if(output==size) return
        output=size
        setSizeFromLayout()
    }
    override fun setFixedSize(width: Int,height: Int) {
        val wanted=output ?: VideoViewport(width,height)
        if(!layoutApplied && applied==wanted) return
        try {
            original.setFixedSize(wanted.width,wanted.height)
            applied=wanted;layoutApplied=false
        } catch(_: RuntimeException) {
            output=null;applied=null;layoutApplied=false
            try { original.setSizeFromLayout();layoutApplied=true } catch(_: RuntimeException) { /* Notify once below. */ }
            failed()
        }
    }
    override fun setSizeFromLayout() {
        val wanted=output
        if(wanted!=null) { setFixedSize(wanted.width,wanted.height);return }
        if(!layoutApplied) { original.setSizeFromLayout();applied=null;layoutApplied=true }
    }
}
