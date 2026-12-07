package com.xcloud.tclnative.renderer.trial

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.Surface
import android.view.SurfaceView
import android.widget.FrameLayout
import com.xcloud.tclnative.renderer.AspectVideoDrawer
import com.xcloud.tclnative.renderer.OutputSurfaceViewRenderer
import com.xcloud.tclnative.renderer.VideoViewport
import com.xcloud.tclnative.settings.FsrMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.webrtc.EglBase
import org.webrtc.RendererCommon
import org.webrtc.SpatialProfileDrawer
import org.webrtc.SurfaceTextureHelper

internal enum class TrialPath { ORIGINAL, DIRECT, LINHA_CLARA }

internal class RendererTrial(private val stage: FrameLayout, private val reference: Bitmap) {
    private val main = Handler(Looper.getMainLooper())

    suspend fun run(path: TrialPath): JSONObject {
        val context = stage.context
        val height = if (path == TrialPath.LINHA_CLARA) 1440 else 1080
        val width = height*16/9
        val video = if (path == TrialPath.DIRECT) null else OutputSurfaceViewRenderer(context)
        val view = video ?: SurfaceView(context)
        val decoder = TrialDecoder(context)
        var egl: EglBase? = null
        var helper: SurfaceTextureHelper? = null
        var inputSurface: Surface? = null
        var drawer: AspectVideoDrawer? = null
        var initialized = false
        try {
            if (video != null) {
                val shared = EglBase.create().also { egl = it }
                val gl = AspectVideoDrawer(false, spatialFactory = {
                    SpatialProfileDrawer(context, false, "Linha Clara", true)
                }).apply {
                    fsrMode = FsrMode.LINHA_CLARA
                    fsrEnabled = path == TrialPath.LINHA_CLARA
                    fsrSharpness = 100
                }
                drawer = gl
                video.init(shared.eglBaseContext, null, EglBase.CONFIG_PLAIN, gl)
                initialized = true
                video.setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FIT)
                video.setOutputBuffer(VideoViewport(width,height))
                val textures = checkNotNull(SurfaceTextureHelper.create("TrialTexture", shared.eglBaseContext))
                helper = textures
                textures.setTextureSize(1920,1080)
                inputSurface = Surface(textures.surfaceTexture)
                textures.startListening(video)
            } else view.holder.setFixedSize(width,height)

            check(withTimeoutOrNull(5000) { while (stage.width == 0 || stage.height == 0) delay(16); true } == true) { "No visible viewport" }
            val boxWidth = minOf(stage.width, stage.height * 16/9)
            stage.addView(view, FrameLayout.LayoutParams(boxWidth, boxWidth*9/16, Gravity.CENTER))
            check(withTimeoutOrNull(6000) {
                while (!view.holder.surface.isValid || view.holder.surfaceFrame.width() != width ||
                    view.holder.surfaceFrame.height() != height) delay(16)
                true
            } == true) { "$path expected ${width}x$height, got ${view.holder.surfaceFrame}" }
            val target = inputSurface ?: view.holder.surface
            val probe = Bitmap.createBitmap(160,90,Bitmap.Config.ARGB_8888)
            val ages = mutableListOf<Double>()
            val gaps = mutableListOf<Double>()
            var lastFrame = -1
            var lastSeen = 0L
            coroutineScope {
                val playback = async(Dispatchers.Default) { decoder.play(target) }
                // Keep PixelCopy out of the CPU measurement, including during the warm-up.
                while (!playback.isCompleted && decoder.queuedNs.get(110) == 0L) delay(12)
                while (!playback.isCompleted && decoder.queuedNs.get(220) == 0L) {
                    if (copySurface(view, probe, main)) {
                        val now = System.nanoTime()
                        val id = marker(probe)
                        if (id != null && id in 110..209 && id > lastFrame) {
                            val sent = decoder.queuedNs.get(id)
                            if (sent > 0 && now >= sent) {
                                ages += (now-sent)/1e6
                                if (lastFrame >= 0) gaps += (now-lastSeen)/1e6
                                lastSeen = now
                                lastFrame = id
                            }
                        }
                    }
                    delay(7)
                }
                playback.await()
            }
            // The ending holds the identical quality target, while its ID still advances.
            val shot = Bitmap.createBitmap(reference.width, reference.height, Bitmap.Config.ARGB_8888)
            check(withTimeoutOrNull(4500) {
                while (!copySurface(view, shot, main) || (marker(shot) ?: -1) < 210) delay(50)
                true
            } == true) { "$path did not present the reference frame" }
            val psnr = try { withContext(Dispatchers.Default) { surfacePsnr(shot, reference) } }
                finally { shot.recycle() }
            return JSONObject().apply {
                put("path", path.name)
                put("decoder", decoder.codecName)
                put("cpuMsPerSecond", decoder.cpuMsPerSecond)
                put("observedIds", ages.size)
                put("ageP95ms", percentile95(ages) ?: JSONObject.NULL)
                put("gapP95ms", percentile95(gaps) ?: JSONObject.NULL)
                put("surfacePsnr", psnr)
                put("surfaceWidth", view.holder.surfaceFrame.width())
                put("surfaceHeight", view.holder.surfaceFrame.height())
                if (path == TrialPath.LINHA_CLARA) put("filter", drawer?.fsrDiagnostics())
            }
        } finally {
            withContext(NonCancellable) {
                try {
                    withContext(Dispatchers.Default) { decoder.close() }
                } finally {
                    try {
                        helper?.stopListening()
                        inputSurface?.release()
                        if (initialized && video != null) {
                            video.retireEglSurface()
                            video.release()
                        }
                    } finally {
                        stage.removeView(view)
                        helper?.dispose()
                        egl?.release()
                    }
                }
            }
        }
    }
}
