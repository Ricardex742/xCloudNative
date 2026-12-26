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
import com.xcloud.tclnative.settings.ImageSharpening
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.webrtc.EglBase
import org.webrtc.Fsr1Drawer
import org.webrtc.RendererCommon
import org.webrtc.SurfaceTextureHelper
import java.util.concurrent.atomic.AtomicInteger

internal enum class TrialPath(val upscale: FsrMode = FsrMode.OFF) {
    ORIGINAL, DIRECT, SHARP_100, FSR1(FsrMode.FSR1);

    val height get() = if (upscale == FsrMode.OFF) 1080 else 1440
    val width get() = height * 16 / 9

    /** Keep the raw measurements for troubleshooting. Only matching paths enter a mean. */
    fun rejection(row: JSONObject): String? = when {
        row.optInt("surfaceWidth") != width || row.optInt("surfaceHeight") != height ->
            "Surface ${row.optInt("surfaceWidth")}×${row.optInt("surfaceHeight")} ≠ ${width}×$height"
        upscale != FsrMode.OFF && !row.optBoolean("filterApplied") ->
            "FSR ${row.optInt("filteredDraws")}/${row.optInt("draws")}"
        else -> null
    }
}

internal class RendererTrial(private val stage: FrameLayout, private val reference: Bitmap) {
    private val main = Handler(Looper.getMainLooper())

    suspend fun run(path: TrialPath, confirmReversal: Boolean? = null): JSONObject {
        val context = stage.context
        val height = path.height
        val width = path.width
        val video = if (path == TrialPath.DIRECT) null else OutputSurfaceViewRenderer(context)
        val view = video ?: SurfaceView(context)
        val decoder = TrialDecoder(context)
        var egl: EglBase? = null
        var helper: SurfaceTextureHelper? = null
        var inputSurface: Surface? = null
        var drawer: AspectVideoDrawer? = null
        var scale: Fsr1Drawer? = null
        val filtered = AtomicInteger()
        val draws = AtomicInteger()
        var initialized = false
        try {
            if (video != null) {
                val shared = EglBase.create().also { egl = it }
                val gl = AspectVideoDrawer(false, fsrFactory = {
                    val driver = if (confirmReversal == null) Fsr1Drawer(context)
                    else Fsr1Drawer.forOrientationCheck(context, confirmReversal)
                    scale = driver
                    driver
                }).apply {
                    sharpness = if (path == TrialPath.SHARP_100) 100 else 0
                    fsrMode = path.upscale
                    fsrEnabled = path.upscale != FsrMode.OFF
                    fsrSharpness = if (path == TrialPath.FSR1) 50 else 100
                    if (path == TrialPath.FSR1) treatment = treatment.copy(sharpening = ImageSharpening.RCAS_LUMA)
                    if (fsrEnabled) {
                        onFsrDraw = { filtered.incrementAndGet() }
                        onDraw = { draws.incrementAndGet() }
                    }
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
                        val id = marker(probe) ?: marker(probe, fromBottom = true)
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
            // The probe and a subsequent full-size copy may be different buffers.
            // Validate the marker on the same capture used for both measurements.
            val shot = Bitmap.createBitmap(reference.width, reference.height, Bitmap.Config.ARGB_8888)
            val (psnr, inverted) = try {
                val deadline = android.os.SystemClock.elapsedRealtime() + 8000
                var bottom: Boolean
                while (true) {
                    // PixelCopy must relinquish this bitmap before cancellation recycles it.
                    if (withContext(NonCancellable) { copySurface(view, shot, main) }) {
                        val top = (marker(shot) ?: -1) >= 210
                        bottom = !top && (marker(shot, fromBottom = true) ?: -1) >= 210
                        if (top || bottom) break
                    }
                    check(android.os.SystemClock.elapsedRealtime() < deadline) {
                        "$path did not present the reference frame (last observed ID $lastFrame)"
                    }
                    delay(50)
                }
                withContext(Dispatchers.Default) { surfacePsnr(shot, reference) } to bottom
            } finally {
                shot.recycle()
            }
            return JSONObject().apply {
                put("path", path.name)
                put("decoder", decoder.codecName)
                put("cpuMsPerSecond", decoder.cpuMsPerSecond)
                put("observedIds", ages.size)
                put("ageP95ms", percentile95(ages) ?: JSONObject.NULL)
                put("gapP95ms", percentile95(gaps) ?: JSONObject.NULL)
                put("surfacePsnr", psnr)
                put("verticallyInverted", inverted)
                if (path == TrialPath.FSR1) put("reversedRows", scale?.reversedWindowRows() == true)
                put("surfaceWidth", view.holder.surfaceFrame.width())
                put("surfaceHeight", view.holder.surfaceFrame.height())
                if (path.upscale != FsrMode.OFF) {
                    put("filter", drawer?.fsrDiagnostics())
                    val total = draws.get()
                    val scaled = filtered.get()
                    put("draws", total)
                    put("filteredDraws", scaled)
                    put("filterApplied", total > 0 && scaled == total)
                }
                if (path == TrialPath.SHARP_100) put("sharpening", "LEGACY_100")
                path.rejection(this)?.let { put("error", it) }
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
