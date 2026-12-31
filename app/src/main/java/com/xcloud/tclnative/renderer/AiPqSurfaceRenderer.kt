package com.xcloud.tclnative.renderer

import com.xcloud.tclnative.i18n.UiText

import android.app.ActivityManager
import android.content.Context
import android.graphics.Color
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.SurfaceHolder
import android.view.SurfaceView
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import org.webrtc.DirectSurfaceVideoDecoder
import org.webrtc.DirectVideoTarget
import android.widget.FrameLayout
import com.xcloud.tclnative.settings.VideoAspect
import com.xcloud.tclnative.settings.AutomaticImageFilters
import com.xcloud.tclnative.settings.PlaybackSettings
import com.xcloud.tclnative.settings.DevicePerformancePolicy
import com.xcloud.tclnative.settings.DevicePlatform
import com.xcloud.tclnative.settings.FsrOutput
import com.xcloud.tclnative.settings.FsrMode
import com.xcloud.tclnative.settings.ImageTreatmentSettings
import com.xcloud.tclnative.settings.ImageProfiles
import com.xcloud.tclnative.settings.ImageProfile
import com.xcloud.tclnative.diagnostics.ImageFilterSample
import com.xcloud.tclnative.diagnostics.ImageRequest
import org.webrtc.FsrUpscaler.Stage
import com.xcloud.tclnative.diagnostics.LabStageSample
import com.xcloud.tclnative.settings.PresentationPacing
import com.xcloud.tclnative.settings.ReconstructionSettings
import com.xcloud.tclnative.settings.ImageComparison
import com.xcloud.tclnative.settings.ImageLabSettings
import com.xcloud.tclnative.settings.ExperimentalFrameGeneration
import com.xcloud.tclnative.webrtc.ClientDisplayDimensions
import org.webrtc.EglBase
import org.webrtc.ImageLabPipeline
import org.webrtc.RendererCommon
import org.webrtc.VideoTrack
import org.webrtc.VideoSink
import com.xcloud.tclnative.webrtc.StreamMetrics
import com.xcloud.tclnative.webrtc.MediaCleanup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong

class AiPqSurfaceRenderer internal constructor(context: Context, private val platform: DevicePlatform) : FrameLayout(context) {
    constructor(context: Context) : this(context, DevicePlatform.read(context))

    internal var onOutputModesChanged: (() -> Unit)? = null
    internal var onVideoAspectChanged: (() -> Unit)? = null
    private val devicePolicy=DevicePerformancePolicy.read(context)
    private val egl = lazy { EglBase.create() }
    val eglBase: EglBase get()=egl.value
    /** Timestamp from the renderer thread in elapsed-realtime nanoseconds. */
    var onFirstFrameSubmitted: ((Long) -> Unit)? = null
    @Volatile internal var imagePerformance: com.xcloud.tclnative.diagnostics.ImagePerformance? = null
        set(value) {
            field = value
            aspectDrawer?.imagePerformance = value
        }
    internal var onShaderPreparation: org.webrtc.ImageShaderPreparation.Observer? = null
        set(value) {
            field = value
            aspectDrawer?.onShaderPreparation = value
        }
    var onRenderError: ((Exception) -> Unit)? = null
    var onDisplayDimensionsChanged: ((ClientDisplayDimensions) -> Unit)? = null
    private var lastDisplayDimensions: ClientDisplayDimensions? = null
    private val displayManager=context.getSystemService(Context.DISPLAY_SERVICE) as android.hardware.display.DisplayManager
    private var watchingDisplay=false
    private val displayListener=object: android.hardware.display.DisplayManager.DisplayListener {
        override fun onDisplayAdded(id: Int) {}
        override fun onDisplayRemoved(id: Int) { onOutputModesChanged?.invoke() }
        override fun onDisplayChanged(id: Int) {
            if (!released && display?.displayId == id) {
                refreshGenerationRate()
                updateDirectRefreshRate()
                updateVideoLayout()
                onOutputModesChanged?.invoke()
            }
        }
    }
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if(!watchingDisplay && !released) {
            displayManager.registerDisplayListener(displayListener,android.os.Handler(android.os.Looper.getMainLooper()))
            watchingDisplay=true
        }
        if(fsrEnabled || platform.television) updateOutputBuffer()
    }
    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (directTarget != null) updateDirectRefreshRate()
        if (frameInterpolation != null) refreshGenerationRate()
    }
    override fun onDetachedFromWindow() {
        stopWatchingDisplay();cancelBufferVerification();super.onDetachedFromWindow()
    }
    private fun stopWatchingDisplay() { if(watchingDisplay) { displayManager.unregisterDisplayListener(displayListener);watchingDisplay=false } }
    private var currentTrack: VideoTrack? = null
    @Volatile internal var recordingSink: VideoSink? = null
    private val originalFrame = java.util.concurrent.atomic.AtomicReference<kotlinx.coroutines.channels.Channel<org.webrtc.VideoFrame>?>()

    internal suspend fun captureOriginal(): android.graphics.Bitmap {
        if (directOutputOnly) return capturePresented()
        val shared = eglBase.eglBaseContext
        val request = kotlinx.coroutines.channels.Channel<org.webrtc.VideoFrame>(1, onUndeliveredElement = { it.release() })
        check(originalFrame.compareAndSet(null, request)) { "CAPTURE_BUSY" }
        var held: org.webrtc.VideoFrame? = null
        var captured: android.graphics.Bitmap? = null
        try {
            kotlinx.coroutines.withTimeout(2000) { held = request.receive() }
            val frame = checkNotNull(held)
            withContext(Dispatchers.Default + NonCancellable) {
                captured = com.xcloud.tclnative.capture.originalVideoBitmap(shared, frame)
            }
            return checkNotNull(captured)
        } catch (error: Exception) {
            captured?.recycle()
            throw error
        } finally {
            originalFrame.compareAndSet(request, null)
            request.cancel()
            held?.release()
        }
    }

    internal suspend fun capturePresented(): android.graphics.Bitmap {
        val view = checkNotNull(if (directOutputOnly) directView else renderer) { "CAPTURE_NO_SURFACE" }
        check(view.holder.surface?.isValid == true && view.width > 0 && view.height > 0)
        val size = com.xcloud.tclnative.capture.CaptureSize.fit(view.width, view.height, 4096, 4096)
        val bitmap = android.graphics.Bitmap.createBitmap(size.width, size.height, android.graphics.Bitmap.Config.ARGB_8888)
        return awaitSurfaceCopy(bitmap) { listener ->
            android.view.PixelCopy.request(view, bitmap, listener, android.os.Handler(android.os.Looper.getMainLooper()))
        }
    }

    private var renderer: OutputSurfaceViewRenderer? = null
    private var directView: SurfaceView? = null
    @Volatile private var directTarget: DirectVideoTarget? = null
    private var directCadence = EglSubmissionCadence()
    @Volatile private var directSetupStatus: String? = null
    private var directOutputOnly = false
    private val eglSubmissions = AtomicLong()

    internal fun directOutputState() =
        directTarget?.state() ?: directSetupStatus ?: if (directOutputOnly) "DIRECT/WAITING" else "EGL"

    // A SurfaceView can reapply its own layer visibility in the first layout
    // after the menu opens. Keep the cover across that traversal and any later
    // surface resize, without destroying the codec or polling during playback.
    private var menuCovers = 0
    private var coveredLayer: SurfaceView? = null
    private var originalX = 0f
    private var originalAlpha = 1f

    internal fun coverDirectVideo(): () -> Unit {
        menuCovers++
        if (menuCovers == 1) directView?.let(::coverLayer)
        var open = true
        return {
            if (open) {
                open = false
                if (--menuCovers == 0) {
                    val layer = coveredLayer
                    coveredLayer = null
                    if (layer != null && directView === layer) {
                        layer.translationX = originalX
                        layer.alpha = originalAlpha
                        if (Build.VERSION.SDK_INT >= 29 && !setDirectPlane(layer, true)) {
                            layer.postOnAnimation {
                                if (directView === layer && menuCovers == 0) setDirectPlane(layer, true)
                            }
                        }
                        layer.invalidate()
                    }
                }
            }
        }
    }

    private fun coverLayer(layer: SurfaceView) {
        if (menuCovers == 0 || directView !== layer) return
        if (coveredLayer !== layer) {
            originalX = layer.translationX
            originalAlpha = layer.alpha
            coveredLayer = layer
        }
        layer.translationX = (maxOf(width, resources.displayMetrics.widthPixels) + layer.width).toFloat()
        layer.alpha = 0f
        if (Build.VERSION.SDK_INT >= 29) {
            setDirectPlane(layer, false)
            layer.postOnAnimation {
                if (menuCovers > 0 && directView === layer) setDirectPlane(layer, false)
            }
        }
    }

    @androidx.annotation.RequiresApi(29)
    private fun setDirectPlane(view: SurfaceView, visible: Boolean): Boolean {
        return try {
            val plane = view.surfaceControl
            if (!plane.isValid) return false
            android.view.SurfaceControl.Transaction().use {
                it.setAlpha(plane, if (visible) 1f else 0f).setVisibility(plane, visible).apply()
            }
            true
        } catch (_: RuntimeException) { false }
    }

    private fun updateDirectRefreshRate() {
        directTarget?.setTvRefreshRate(if (platform.television && nominalPresentationFps == 60 &&
            windowVisibility == VISIBLE) display?.refreshRate ?: 0f else 0f)
    }

    // The direct codec bypasses the EGL draw observer. Confirm the original
    // only after a submission for this request on the current live Surface.
    private var directRequestToken = 0L
    private fun confirmDirectImage() {
        val request = requestedImage ?: return
        val view = directView ?: return
        if (directTarget?.active() != true || submittedToken.get() <= directRequestToken) return
        val frame = view.holder.surfaceFrame ?: return
        if (frame.width() <= 0 || frame.height() <= 0) return
        val old = imageFilterSample
        if (old != null && old.requested == request && old.width == frame.width() && old.height == frame.height() &&
            old.sourceWidth == videoWidth && old.sourceHeight == videoHeight) return
        val sample = ImageFilterSample(platform.television, ImageProfile.ORIGINAL, 0, FsrMode.OFF, 0, 0,
            frame.width(), frame.height(), false, autoStrength = 0, nativeSharpness = 0,
            requested = request, sourceWidth = videoWidth, sourceHeight = videoHeight)
        imageFilterSample = sample
        onImageApplied?.invoke(sample)
    }

    internal suspend fun prepareDirectOutput(
        asynchronous: Boolean = false,
        measurements: DirectVideoTarget.Measurements? = null,
        onFailure: (String) -> Unit
    ): DirectVideoTarget? {
        retireDirectOutput()
        // The decoder owns the only video surface. Use the normal media layer below the app window,
        // so the compositor can draw the HUD and other windows over the video.
        val view = SurfaceView(context)
        val ready = CompletableDeferred<DirectVideoTarget>()
        directView = view
        directSetupStatus = null
        val cadence = EglSubmissionCadence("DIRECT").also { directCadence = it }
        view.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                if (directView !== view || ready.isCompleted) return
                val surface = holder.surface ?: return
                val target = DirectVideoTarget(surface, asynchronous, measurements, object : DirectVideoTarget.Listener {
                    override fun onSubmission(target: DirectVideoTarget, elapsedNs: Long) {
                        if (directTarget === target) {
                            submittedToken.incrementAndGet()
                            cadence.observe(elapsedNs)
                        }
                    }

                    override fun onFirstSubmissionOrSize(target: DirectVideoTarget, elapsedNs: Long, width: Int, height: Int) {
                        post {
                            if (directTarget !== target || !target.active()) return@post
                            if (videoWidth.toLong() * height != videoHeight.toLong() * width) onVideoAspectChanged?.invoke()
                            videoWidth = width
                            videoHeight = height
                            updateVideoLayout()
                            confirmDirectImage()
                            onFirstFrameSubmitted?.invoke(elapsedNs)
                        }
                    }

                    override fun onFailure(target: DirectVideoTarget, reason: String) {
                        post {
                            if (directTarget !== target) return@post
                            if (directView === view) {
                                directView = null
                                resetFrameRateHint()
                                removeView(view)
                            }
                            onFailure(reason)
                        }
                    }
                })
                directRequestToken = submittedToken.get()
                imageFilterSample = null
                directTarget = target
                coverLayer(view)
                updateDirectRefreshRate()
                resetFrameRateHint()
                applyFrameRateHint(holder)
                ready.complete(target)
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                if (directView === view) {
                    applyFrameRateHint(holder)
                    coverLayer(view)
                }
            }
            override fun surfaceDestroyed(holder: SurfaceHolder) {
                if (directView === view) {
                    resetFrameRateHint()
                    directTarget?.fail("SURFACE_LOST")
                }
            }
        })
        addView(view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.CENTER))
        val target = try {
            withTimeoutOrNull(900L) { ready.await() }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            if (directView === view) retireDirectOutput()
            throw cancelled
        }
        if (target == null && directView === view) {
            directSetupStatus = "DIRECT/SURFACE_TIMEOUT"
            retireDirectOutput()
        }
        return target
    }

    private fun retireDirectOutput() {
        val view = directView
        coveredLayer = null
        directView = null
        if (directTarget != null) imageFilterSample = null
        directTarget?.retire()
        directTarget = null
        if (view != null) {
            resetFrameRateHint()
            removeView(view)
        }
    }
    private val rendererChanges = Mutex()
    private var aspectDrawer: AspectVideoDrawer? = null
    private var trackSink: VideoSink? = null
    private var pacedSink: FramePacedVideoSink?=null
    @Volatile private var frameInterpolation: MotionFrameSink?=null
    @Volatile private var activeDisplayHz: Float? = null
    private val generationRamp = GenerationThermalRamp()
    @Volatile private var generationThermalStatus: Int? = null
    @Volatile internal var imageFilterSample: ImageFilterSample? = null
        private set
    internal fun generationSample() = frameInterpolation?.sample(activeDisplayHz, generationThermalStatus)?.let { sample ->
        val gpu = aspectDrawer?.motionTextures
        if (gpu == null || (gpu.queued.get() == 0L && gpu.failures.get() == 0L)) sample
        else sample.copy(gpuQueued = gpu.queued.get(), gpuDrawn = gpu.drawn.get(),
            gpuDiscarded = gpu.discarded.get(), syncFailures = gpu.failures.get())
    }
    private var interpolationSession=false
    private var interpolationMode = ExperimentalFrameGeneration.OFF
    private var pacingMode=PresentationPacing.OFF
    fun setPresentationPacing(mode: PresentationPacing) { pacingMode=mode }
    @Volatile private var generation = 0
    @Volatile private var lastDeliveryMs = AtomicLong(Long.MIN_VALUE)
    private val submittedToken = AtomicLong()
    private var submissionCadence = EglSubmissionCadence()
    private val fsrDraws=AtomicLong()
    private val allDraws=AtomicLong()
    private val fsrPerformance=FsrPerformanceGuard()
    private val automaticImageQuality = AutomaticImageQuality()
    private var tvAuto = TvAutoOutput()
    private var performanceVideoStreamId: String? = null
    data class VideoHealth(val submittedToken: Long, val deliveredRecently: Boolean)

    /** Counts submissions to the active path (EGL or direct Surface), not physical presentation. */
    fun probeVideoHealth(): VideoHealth {
        val delivered = lastDeliveryMs.get()
        return VideoHealth(submittedToken.get(), delivered != Long.MIN_VALUE &&
            android.os.SystemClock.elapsedRealtime() - delivered < 2000)
    }

    /** Keep the same remote track, peer connection, audio and Xbox allocation. Called from Main. */
    suspend fun rebuildSurface() = rendererChanges.withLock {
        if (released || directOutputOnly) return@withLock
        val track = currentTrack
        val firstDelivery = trackFirstDelivery
        retireRenderer()
        currentCoroutineContext().ensureActive()
        createRenderer()
        if (track != null && firstDelivery != null) attachTrackNow(track, firstDelivery)
    }
    @Volatile private var released = false
    var minimalPostProcessingRequested = false
    private var matchFrameRate = true
    internal var presentationFps = 0
    private val nominalPresentationFps get() = if (compatibility) 30 else presentationFps.takeIf { it > 0 } ?: 60
    private var highRateHint = 0
    private var requestedHz = 0f
    private fun highRateWindow() = (presentationFps == 0 || presentationFps == 60 && imageLab.frameGeneration.detectsSource) &&
        (context as? android.app.Activity)?.let { !it.isInMultiWindowMode && !it.isInPictureInPictureMode } == true

    private var thermalReadAt: Long? = null
    private var diagnosticThermal: Int? = null

    /** Stats callback only. Independent of generation policy, including in direct output. */
    internal fun diagnosticThermalStatus(nowMs: Long): Int? {
        if (Build.VERSION.SDK_INT < 29) return null
        if (thermalReadAt?.let { nowMs - it in 0L until 5_000L } != true) {
            thermalReadAt = nowMs
            diagnosticThermal = thermalStatus(context.getSystemService(PowerManager::class.java))
        }
        return diagnosticThermal
    }

    private fun thermalStatus(power: PowerManager?): Int? {
        if (Build.VERSION.SDK_INT < 29 || power == null) return null
        return runCatching { power.currentThermalStatus }.getOrNull()
            ?.takeIf { it in PowerManager.THERMAL_STATUS_NONE..PowerManager.THERMAL_STATUS_SHUTDOWN }
    }

    private fun thermalLimitReached(status: Int?) =
        Build.VERSION.SDK_INT >= 29 && status != null && status >= PowerManager.THERMAL_STATUS_MODERATE

    private data class VideoPower(val saving: Boolean, val thermal: Int?)

    private fun readVideoPower(): VideoPower {
        val power = context.getSystemService(PowerManager::class.java)
        val saving = try { power?.isPowerSaveMode == true } catch (_: RuntimeException) { false }
        return VideoPower(saving, thermalStatus(power))
    }

    private fun generationTarget(mode: ExperimentalFrameGeneration, power: VideoPower = readVideoPower()): GenerationTarget {
        generationThermalStatus = power.thermal
        activeDisplayHz = display?.takeIf { it.isValid }?.let {
            GenerationTarget.effectiveHz(it.refreshRate, it.mode.refreshRate)
        }
        val ready = windowVisibility == VISIBLE && (mode.sourceFps != 60 || highRateWindow())
        val limit = if (presentationFps == 60) 60 else imageLab.fpsLimit
        val target = GenerationTarget.select(mode, activeDisplayHz, ready, power.saving,
            generationThermalStatus, imageLab.thermalProtection, limit)
        return generationRamp.apply(target, minOf(mode.targetFps(activeDisplayHz ?: 0f), limit),
            power.thermal, mode.displayAdaptive && imageLab.thermalProtection, SystemClock.elapsedRealtime())
    }

    // Reuse only within this observation. A new callback always sees the latest Android state.
    private fun refreshGenerationRate(): VideoPower? {
        val motion = frameInterpolation ?: return null
        if (systemMemoryPressure || !motion.acceptingGeneration) {
            updateHighRateHint(false)
            return null
        }
        val power = readVideoPower()
        val target = generationTarget(interpolationMode, power)
        motion.updatePerformanceProtection(imageLab.performanceProtection)
        motion.updateThermalBudget(generationThermalStatus, imageLab.thermalProtection,
            android.os.SystemClock.elapsedRealtime())
        motion.updateDisplayTarget(target.fps, target.pause)
        updateHighRateHint(interpolationMode.sourceFps == 60 && highRateWindow() && windowVisibility == VISIBLE &&
            (target.pause == null || target.pause == FrameGenerationPhase.WAITING_DISPLAY))
        return power
    }

    internal fun suspendHighRateGeneration() {
        if (interpolationMode.sourceFps != 60) return
        frameInterpolation?.updateDisplayTarget(60, FrameGenerationPhase.WAITING_DISPLAY)
        updateHighRateHint(false)
    }

    private fun updateHighRateHint(enabled: Boolean) {
        val rate = if (enabled && presentationFps == 0 && imageLab.fpsLimit > 60) minOf(imageLab.fpsLimit, interpolationMode.targetFps(maxOf(activeDisplayHz ?: 0f, requestedHz))) else 0
        if (highRateHint == rate) return
        highRateHint = rate
        renderer?.holder?.let(::applyFrameRateHint)
    }

    internal fun setFrameRateMatching(enabled: Boolean, refreshHz: Float = 0f) {
        if (matchFrameRate == enabled && requestedHz == refreshHz) return
        matchFrameRate = enabled
        requestedHz = if (enabled) refreshHz else 0f
        refreshGenerationRate()
        (directView ?: renderer)?.holder?.let(::applyFrameRateHint)
    }

    private var hintedSurface: android.view.Surface? = null
    private var hintedRate = 0f

    private fun resetFrameRateHint() {
        hintedSurface = null
        frameRateHintRequested = false
    }

    private fun applyFrameRateHint(holder: SurfaceHolder) {
        if (Build.VERSION.SDK_INT < 30) return
        val surface = holder.surface ?: return resetFrameRateHint()
        if (!surface.isValid) return resetFrameRateHint()
        val rate = if (!matchFrameRate) 0f else surfaceHintFps.toFloat()
        // Creation and resize callbacks can describe the same Surface. Cache only a
        // successful hint for this lifecycle, including a request to clear the rate.
        if (surface === hintedSurface && rate == hintedRate) return
        val type = if (matchFrameRate) android.view.Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE
            else android.view.Surface.FRAME_RATE_COMPATIBILITY_DEFAULT
        if (runCatching { surface.setFrameRate(rate, type) }.isFailure) return resetFrameRateHint()
        hintedSurface = surface
        hintedRate = rate
        frameRateHintRequested = matchFrameRate
    }

    private val surfaceHintFps get() = highRateHint.takeIf { it > 0 } ?: nominalPresentationFps
    private var frameRateHintRequested = false
    private var videoWidth = 1920
    private var videoHeight = 1080
    private var sharpness=0
    private var saturation=100
    private var brightness=0
    private var contrast=100
    private var fsrRequested=false
    private var fsrMode=FsrMode.OFF
    private var reconstructionSettings=ReconstructionSettings()
    private var imageLab=ImageLabSettings()
    private var imageLabLevel=0
    private val toneLab = ToneLabController()
    private val temporalUpscale = TemporalUpscaleController()
    private val tvFilterBudget = TvFilterBudget()
    private var autoFilters = AutomaticImageFilters.OFF
    // A neutral or temporarily reduced cleanup strength does not imply a manual temporal opt-out.
    private var allowTemporalResolve = true
    private val adaptiveImage = AdaptiveImageController()
    private var adaptiveOptions: AdaptiveImageController.Options? = null
    private var imagePlan = AdaptiveImageController.OFF
    private val detailStrength get() = if (reconstructionSettings.automaticStrength)
        imagePlan.detail else reconstructionSettings.strength
    private val filterCadence = ImageCadenceWindow()
    private var economyFinish = false
    private var finishRetryUsed = false
    private var powerLimitedFilters = false
    private var fixedTv1080 = false
    private var fixedTvRejected = false
    private var surfaceLimit = SurfaceOutputLimit()
    private val layoutOnly get() = surfaceLimit.tier == SurfaceOutputLimit.Tier.LAYOUT
    private val useHardwareScaler get() = !directOutputOnly && !layoutOnly &&
        (nativeUpscaling || largeMobileSurface || constrainedTvSurface) && !fsrEnabled
    private val tvFiltersActive get() = platform.television && !directOutputOnly && !compatibility &&
        imageComparison == ImageComparison.PROCESSED && requestedTreatment.autoProtect &&
        (fsrEnabled || sharpness > 0 || autoFilters.nativeSharpness > 0 || saturation != 100 || brightness != 0 || contrast != 100 ||
            (treatmentFailure == null && (treatmentBudget.image.spatial || treatmentBudget.image.toneActive ||
                treatmentBudget.image.simpleSharpness > 0 || treatmentBudget.image.temporal > 0 ||
                treatmentBudget.image.neural > 0 || imageLab.hasImageEffects && imageLabLevel > 0)))

    private var toneCapacity = ToneLabController.Capacity(-1, false)
    private var lastVideoMemoryCheck: Long? = null
    private var tonePowerLimited = false
    private val automaticLabSelected get() = autoToneLab ||
        (!requestedTreatment.toneActive && imageLab.autoLab && adaptiveOptions?.lab == true)
    private val autoToneLab get() = !directOutputOnly && !compatibility && treatmentFailure == null &&
        requestedTreatment.toneActive && imageLab.autoToneLab

    private fun declaredGles(manager: ActivityManager? = DevicePerformancePolicy.activityManager(context)): Int =
        try { manager?.deviceConfigurationInfo?.reqGlEsVersion ?: 0 } catch (_: RuntimeException) { 0 }

    // Newer Android versions may omit running-low callbacks. Share the existing
    // stats interval, including while recent programs are idle on original video.
    private fun refreshVideoCapacity(now: Long) {
        lastVideoMemoryCheck = now
        val manager = DevicePerformancePolicy.activityManager(context)
        val info = DevicePerformancePolicy.memoryInfo(manager)
        val headroom = when {
            info == null -> -1L
            info.lowMemory -> 0L
            info.threshold <= 0 || info.availMem !in 0..info.totalMem -> -1L
            else -> (info.availMem - info.threshold).coerceAtLeast(0) / (1024 * 1024)
        }
        toneCapacity = ToneLabController.Capacity(headroom, declaredGles(manager) >= 0x30000)
        if (info == null) tvAuto.forgetReserve()
        if (info?.lowMemory == true) onVideoMemoryPressure()
        else if (info != null && tvAuto.memory(info.totalMem, info.availMem, info.threshold, false)) updateOutputBuffer()
        else if (systemMemoryPressure && fixedTv1080 && inlineRecovery.sample(now, headroom))
            applyTreatmentBudget()
    }

    private fun constrainToneLab(): Boolean {
        val output = requestedBuffer
        val outputPixels = if (output != null) output.width.toLong() * output.height else width.toLong() * height
        return toneLab.constrain(toneCapacity.ceiling(treatmentBudget.image, videoWidth.toLong() * videoHeight,
            outputPixels, fsrEnabled, economyFinish || devicePolicy.compactVideo || !treatmentBudget.toneDetail || tvFilterBudget.shortEdge != null,
            interpolationSession, tonePowerLimited || constrainOptionalEffects))
    }

    internal var requestedImage: ImageRequest? = null
        private set
    internal var onImageApplied: ((ImageFilterSample) -> Unit)? = null

    private fun watchImage(drawer: AspectVideoDrawer) {
        val request = requestedImage ?: return
        drawer.onNextImageDraw {
            post {
                if (!released && aspectDrawer === drawer && requestedImage === request) {
                    currentFilterSample()?.let {
                        imageFilterSample = it
                        onImageApplied?.invoke(it)
                    }
                }
            }
        }
    }

    // UI thread. Flush synchronously at the end of one edit, without queuing intermediate
    // surface sizes or postponing the last slider value to another frame.
    private var applyingImage = false
    private var pendingBudget = false
    private var pendingBuffer = false
    internal fun applyImageSettings(settings: PlaybackSettings, direct: Boolean) {
        val image = ImageProfiles.forRendering(settings, directOutput = direct)
        applyingImage = true
        try {
            setImageAdjustments(image.sharpness, image.saturation, image.brightness, image.contrast)
            setAutomaticFilters(settings.copy(tryDirectOutput = direct))
            setImageTreatment(image.imageTreatment)
            setReconstruction(image.reconstruction)
            // Resolve legacy comparisons once, before publishing both fields together.
            val lab = image.imageLab
            setImageLab(if (lab.comparison == ImageComparison.PROCESSED) lab else lab.copy(comparison = ImageComparison.PROCESSED))
            setImageComparison(image.effectiveImageComparison())
            setFsr(image.fsr, image.fsrSharpness, image.fsrOutput)
        } finally {
            applyingImage = false
            val budget = pendingBudget
            val buffer = pendingBuffer
            pendingBudget = false
            pendingBuffer = false
            if (budget) applyTreatmentBudget()
            if (buffer) updateOutputBuffer()
        }
        val request = ImageRequest.from(settings)
        if (request != requestedImage) {
            if (direct) directRequestToken = submittedToken.get()
            requestedImage = request
            imageFilterSample = null
            aspectDrawer?.let(::watchImage)
        }
    }

    private var imageComparison=ImageComparison.PROCESSED
    fun setImageComparison(value: ImageComparison) {
        if(imageComparison==value)return
        imageComparison=value;imageFilterSample=null;fsrPerformance.reset()
        filterCadence.reset()
        adaptiveImage.pause()
        applyTreatmentBudget()
        temporalUpscale.pause()
        aspectDrawer?.temporalUpscale=false
        toneLab.resetCadence()
        automaticImageQuality.resetCadence()
        tvFilterBudget.resetCadence()
        updateOutputBuffer()
        if (value != ImageComparison.PROCESSED) {
            frameInterpolation?.setEnabled(false, FrameGenerationPhase.COMPARISON)
            updateHighRateHint(false)
        }
    }
    private fun requestedLabLevel(lab: ImageLabSettings)=when {
        !lab.hasImageEffects || compatibility -> 0
        constrainOptionalEffects -> 1
        lab.supersampling!=com.xcloud.tclnative.settings.ImageSupersampling.OFF -> 3
        lab.neural -> 2
        else -> 1
    }
    fun setImageLab(value: ImageLabSettings) {
        val next=value.bounded()
        if(imageLab==next)return
        imageFilterSample = null
        val protectionChanged=imageLab.generationThermalProtection != next.generationThermalProtection ||
            imageLab.generationPerformanceProtection != next.generationPerformanceProtection
        if (protectionChanged && imageLab.copy(generationThermalProtection=next.generationThermalProtection,
                generationPerformanceProtection=next.generationPerformanceProtection)==next) {
            // Live opt-in/out only changes the target. Preserve treatment budgets,
            // interpolation history, surface size and the latest Android reading.
            imageLab=next
            refreshGenerationRate()
            return
        }
        // A temporary Original/Split comparison must not unlock a previously rejected tier.
        if (imageLab.autoToneLab != value.autoToneLab) toneLab.reset()
        if (imageLab.copy(comparison=next.comparison, generationThermalProtection=next.generationThermalProtection) != next) tvFilterBudget.reset()
        imageLab=next
        adaptiveImage.pause()
        imageLabLevel=requestedLabLevel(imageLab)
        fsrPerformance.reset();applyTreatmentBudget()
        updateOutputBuffer()
        if (value.enabled && value.comparison != ImageComparison.PROCESSED || value.frameGeneration != interpolationMode) {
            frameInterpolation?.setEnabled(false, if (value.comparison != ImageComparison.PROCESSED)
                FrameGenerationPhase.COMPARISON else FrameGenerationPhase.OFF)
            updateHighRateHint(false)
        } else if (protectionChanged) refreshGenerationRate()
    }
    private val reconstructionController=ReconstructionController()
    private var requestedTreatment=ImageTreatmentSettings()
    private var treatmentBudget=TreatmentBudget(ImageTreatmentSettings(),FsrOutput.AUTO,false)
    private var treatmentCuts=mutableListOf<String>()
    private var treatmentFailure: String?=null
    private var fsrSharpness=50
    private var fsrOutput=FsrOutput.AUTO
    private var fsrFailure: String?=null
    private var requestedBuffer: VideoViewport?=null
    private var largeMobileSurface=false
    private var constrainedTvSurface = false
    private var qhdMemoryAvailable = false
    private var systemMemoryPressure = false
    // A trim retires textures and cache entries for the session. The inline
    // finish only changes an existing uniform and can recover independently.
    private val inlineRecovery = InlineLabRecovery()
    private val constrainOptionalEffects get() = devicePolicy.constrainedMemory || systemMemoryPressure
    private var totalRamMiB: Long? = null
    private var bufferVerification: Runnable?=null
    private val fsrEnabled get()=fsrRequested && treatmentBudget.scaling && !compatibility && fsrFailure==null && !layoutOnly
    private val automaticScaling get() = tvAuto.active == null && !fixedTv1080 && fsrEnabled && fsrOutput == FsrOutput.AUTO && requestedTreatment.autoProtect
    private val fsrDetailLevel get()=if(fsrMode==FsrMode.FSR1 && fsrEnabled && treatmentFailure==null && !constrainOptionalEffects && !devicePolicy.compactVideo &&
        detailStrength>0 && videoWidth.toLong()*videoHeight<=1920L*1080) reconstructionController.level else 0
    var compatibility = false
    var tryMotionFence = false
    fun setFsr(requested: Boolean,sharpness: Int,output: FsrOutput=FsrOutput.AUTO) {
        setFsr(if(requested) FsrMode.FSR1 else FsrMode.OFF,sharpness,output)
    }
    fun setFsr(mode: FsrMode,sharpness: Int,output: FsrOutput=FsrOutput.AUTO) {
        if(fsrMode==mode && fsrOutput==output && fsrRequested==(mode!=FsrMode.OFF)) { setFsrSharpness(sharpness);return }
        fsrPerformance.reset()
        fsrMode=mode;fsrFailure=null;fsrOutput=output;fsrRequested=mode!=FsrMode.OFF;setFsrSharpness(sharpness)
        resetTreatmentBudget()
        updateOutputBuffer()
    }
    fun setImageTreatment(value: ImageTreatmentSettings) {
        if(requestedTreatment==value.bounded()) return
        requestedTreatment=value.bounded();treatmentFailure=null;resetTreatmentBudget();updateOutputBuffer()
    }
    fun setReconstruction(value: ReconstructionSettings) {
        val bounded=value.bounded()
        if(reconstructionSettings==bounded) return
        val qualityChanged=bounded.quality!=reconstructionSettings.quality
        reconstructionSettings=bounded
        if(qualityChanged) resetReconstructionController()
        fsrPerformance.reset();applyTreatmentBudget();updateOutputBuffer()
    }
    private fun resetReconstructionController() {
        reconstructionController.reset(reconstructionSettings.quality, constrainOptionalEffects || devicePolicy.compactVideo)
    }
    private fun resetTreatmentBudget() {
        economyFinish = false
        finishRetryUsed = false
        filterCadence.reset()
        temporalUpscale.reset()
        adaptiveImage.reset()
        tvFilterBudget.reset()
        toneLab.reset()
        imageLabLevel=requestedLabLevel(imageLab)
        treatmentCuts.clear()
        val requested = TreatmentBudget(if (compatibility) ImageTreatmentSettings() else requestedTreatment, fsrOutput, fsrRequested)
        treatmentBudget = when {
            devicePolicy.compactVideo -> requested.forCompactVideo()
            systemMemoryPressure -> requested.underMemoryPressure()
            else -> requested
        }
        if (treatmentBudget != requested) treatmentCuts.add(if (devicePolicy.compactVideo) "compact video" else "memory pressure")
        automaticImageQuality.reset()
        resetReconstructionController()
        fsrPerformance.reset();applyTreatmentBudget()
    }
    internal fun setAutomaticFilters(settings: PlaybackSettings) {
        val plan = AutomaticImageFilters.plan(settings, devicePolicy, platform.television)
        val profile = ImageProfiles.selected(settings)
        val lab = settings.imageLab
        val automaticLab = ImageProfiles.automaticLab(settings)
        val options = AdaptiveImageController.Options(settings.autoFilters,
            settings.fsr == FsrMode.FSR1 && settings.reconstruction.automaticStrength, automaticLab)
            .takeUnless { settings.tryDirectOutput || settings.videoMode == com.xcloud.tclnative.settings.VideoMode.COMPATIBILITY ||
                profile == ImageProfile.ORIGINAL || profile == ImageProfile.LIGHT ||
                profile.adjustable && ImageProfiles.intensity(settings) == 0 ||
                !automaticLab && lab.hasImageEffects || !settings.autoFilters && settings.imageTreatment.hasAdditionalFilters ||
                !it.filters && !it.detail && !it.lab }
        if (plan == autoFilters && options == adaptiveOptions && allowTemporalResolve == settings.autoFilters) return
        allowTemporalResolve = settings.autoFilters
        if (!allowTemporalResolve) temporalUpscale.pause()
        if (adaptiveOptions != options) adaptiveImage.reset() else adaptiveImage.pause()
        adaptiveOptions = options
        autoFilters = plan
        filterCadence.reset()
        applyTreatmentBudget()
    }

    private fun applyAutomaticFilters() {
        val drawer = aspectDrawer ?: return
        val bypass = compatibility || directOutputOnly || treatmentFailure != null ||
            imageComparison == ImageComparison.ORIGINAL
        val limited = economyFinish || powerLimitedFilters || systemMemoryPressure
        val plan = if (bypass || limited) AutomaticImageFilters.OFF else autoFilters
        drawer.automaticFilter = plan.strength
        // Dropping the extra cleanup must not remove the edge pass as the camera moves.
        val keepNative = fixedTv1080 && !bypass && !powerLimitedFilters && !systemMemoryPressure
        drawer.sharpness = when {
            sharpness > 0 -> sharpness
            keepNative -> autoFilters.nativeSharpness
            else -> plan.nativeSharpness
        }
        drawer.economyFinish = !bypass && fixedTv1080 && requestedTreatment.autoProtect && limited
    }

    private fun adaptiveCeiling(input: Long, output: Long) = AdaptiveImageController.ceiling(
        toneCapacity, input, output, adaptiveOptions == null || economyFinish || powerLimitedFilters ||
            devicePolicy.compactVideo || fixedTv1080 || constrainOptionalEffects || interpolationSession ||
            imageComparison != ImageComparison.PROCESSED || directOutputOnly || compatibility || treatmentFailure != null)

    private fun adaptivePlan(): AdaptiveImageController.Plan {
        val options = adaptiveOptions ?: return AdaptiveImageController.OFF
        val input = videoWidth.toLong() * videoHeight
        val frame = renderer?.holder?.surfaceFrame
        val output = (frame?.width() ?: 0).toLong() * (frame?.height() ?: 0)
        val tier = minOf(adaptiveImage.level, adaptiveCeiling(input,output))
        return AdaptiveImageController.plan(options, tier, input, output, requestedTreatment.toneActive,
            temporalUpscale.active, fsrEnabled)
    }

    private fun applyTreatmentBudget() {
        if (applyingImage) { pendingBudget = true; return }
        imagePlan = adaptivePlan()
        applyAutomaticFilters()
        aspectDrawer?.let { drawer ->
            val effective=if(compatibility || treatmentFailure!=null) ImageTreatmentSettings() else treatmentBudget.image
            // Never accumulate generated pictures as new temporal source evidence.
            drawer.treatment=when {
                interpolationSession -> effective.copy(temporal=0)
                imagePlan.temporal > 0 || imagePlan.neural > 0 ->
                    effective.copy(temporal=imagePlan.temporal, neural=imagePlan.neural)
                else -> effective
            }
            val automatic = autoToneLab
            if (automatic) constrainToneLab()
            drawer.toneDetail=treatmentBudget.toneDetail && (!automatic || toneLab.tier != ToneLabController.Tier.COMPACT)
            drawer.motionTemporalAllowed=!constrainOptionalEffects
            drawer.temporalUpscale=temporalUpscale.active && !interpolationSession && !constrainOptionalEffects &&
                !devicePolicy.compactVideo && !compatibility && treatmentFailure==null &&
                (automatic && toneLab.tier >= ToneLabController.Tier.RESTORE || fsrEnabled && !effective.toneActive)
            drawer.fsrMode=fsrMode
            drawer.fsrEnabled=fsrEnabled
            drawer.fsrDetailLevel=fsrDetailLevel
            drawer.fsrDetailStrength=detailStrength
            val saved = imageLab.forDevice(constrainOptionalEffects)
            val lab = when {
                compatibility || treatmentFailure != null -> ImageLabSettings()
                automatic -> toneLab.plan(effective, saved)
                !effective.toneActive && saved.autoLab && adaptiveOptions?.lab == true ->
                    saved.copy(enabled=imagePlan.restoration>0 || imagePlan.scale.scale>1f,
                        restoration=imagePlan.restoration, supersampling=imagePlan.scale, neural=false)
                else -> saved
            }
            if (drawer.imageLab.protection != lab.protection) frameInterpolation?.updateProtection(lab.protection.ordinal)
            val level = when {
                !lab.hasImageEffects -> 0
                automatic || saved.autoLab && adaptiveOptions?.lab == true -> requestedLabLevel(lab)
                else -> imageLabLevel
            }
            val residual = InlineImageLab.strength(effective, automaticLabSelected,
                devicePolicy.compactVideo || fixedTv1080, fsrEnabled,
                if (fsrEnabled) fsrSharpness else drawer.sharpness,
                blocked = compatibility || directOutputOnly || treatmentFailure != null ||
                    imageComparison != ImageComparison.PROCESSED || powerLimitedFilters ||
                    devicePolicy.constrainedMemory || interpolationSession ||
                    (if (fixedTv1080) inlineRecovery.blocked else economyFinish || systemMemoryPressure) ||
                    level > 0 || drawer.temporalUpscale || fsrDetailLevel > 0 ||
                    imagePlan.neural > 0 || imagePlan.temporal > 0)
            drawer.configureLab(lab, level, if (compatibility) 0 else imageComparison.ordinal, residual)
        }
    }
    fun setFsrSharpness(sharpness: Int) {
        val next = sharpness.coerceIn(0,100)
        val changed = fsrSharpness != next
        fsrSharpness = next
        aspectDrawer?.fsrSharpness = next
        if (changed && fsrEnabled && automaticLabSelected) applyTreatmentBudget()
    }
    fun setImageAdjustments(sharpness: Int,saturation: Int,brightness: Int=0,contrast: Int=100) {
        val wasFiltered = tvFiltersActive
        this.brightness=brightness.coerceIn(-50,50);this.contrast=contrast.coerceIn(50,150)
        if (applyingImage && this.sharpness != sharpness) pendingBudget = true
        this.sharpness=sharpness.coerceIn(0,100); this.saturation=saturation.coerceIn(0,200)
        applyAutomaticFilters()
        aspectDrawer?.saturation=this.saturation
        aspectDrawer?.brightness=this.brightness;aspectDrawer?.contrast=this.contrast
        if (wasFiltered != tvFiltersActive) {
            tvFilterBudget.reset()
            fsrPerformance.reset()
            updateOutputBuffer()
        }
    }
    fun touchCoordinates(x: Float,y: Float): Pair<Float,Float>? = VideoScalingPolicy.touchCoordinates(
        width,height,videoWidth,videoHeight,outputAspect,x,y)
    fun displayDimensions(): ClientDisplayDimensions? {
        if (width <= 0 || height <= 0) return null
        val viewport = VideoScalingPolicy.viewport(width,height,videoWidth,videoHeight,outputAspect)
        val metrics = resources.displayMetrics
        return ClientDisplayDimensions.fromPixels(width,height,viewport.width,viewport.height,
            metrics.xdpi,metrics.ydpi,metrics.densityDpi.toFloat())
    }
    internal val decodedCaptureSize get() = com.xcloud.tclnative.capture.CaptureSize(videoWidth, videoHeight)
    internal val sourceAspect get() = videoWidth.toFloat() / videoHeight.coerceAtLeast(1)
    private val outputAspect get() = if (portraitOutput) VideoAspect.ORIGINAL else aspect
    internal var portraitOutput = false
        set(value) {
            if (field == value) return
            field = value
            aspectDrawer?.stretch = outputAspect.stretch
            updateVideoLayout()
        }
    var aspect = VideoAspect.RATIO_16_9
        set(value) {
            field=value
            aspectDrawer?.stretch=outputAspect.stretch
            updateVideoLayout()
        }
    var nativeUpscaling = true
        set(value) {
            field = value
            updateOutputBuffer()
            updateVideoLayout()
        }

    init { setBackgroundColor(Color.BLACK) }

    /** A new renderer has a new first-frame event for every session, including retries. */
    fun prepareForSession(expectedWidth: Int = 1920, expectedHeight: Int = 1080, directOutput: Boolean = false) {
        check(!released && renderer == null && !directOutputOnly && !rendererChanges.isLocked)
        imageFilterSample = null
        directOutputOnly = directOutput
        directSetupStatus = null
        videoWidth = expectedWidth; videoHeight = expectedHeight
        submittedToken.set(0)
        eglSubmissions.set(0)
        directCadence = EglSubmissionCadence("DIRECT")
        surfaceLimit = SurfaceOutputLimit()
        tvAuto = TvAutoOutput()
        fixedTvRejected = false
        fixedTv1080 = false
        constrainedTvSurface = false
        largeMobileSurface = false
        val memory = DevicePerformancePolicy.memoryInfo(DevicePerformancePolicy.activityManager(context))
        systemMemoryPressure = memory?.lowMemory == true
        inlineRecovery.reset(systemMemoryPressure)
        totalRamMiB = memory?.totalMem?.takeIf { it > 0 }?.div(1024 * 1024)
        if (directOutputOnly) return
        toneCapacity = ToneLabController.Capacity(-1, false)
        if (memory != null) tvAuto.memory(memory.totalMem, memory.availMem, memory.threshold, memory.lowMemory)
        qhdMemoryAvailable = memory != null && !devicePolicy.constrainedMemory &&
            SurfaceMemoryBudget.hasQhdHeadroom(memory.totalMem, memory.availMem, memory.threshold, memory.lowMemory)
        tonePowerLimited = false
        lastVideoMemoryCheck = null
        fsrFailure=null;treatmentFailure=null;resetTreatmentBudget()
        createRenderer()
    }
    private fun createRenderer() {
        cancelBufferVerification();requestedBuffer=null
        fixedTv1080=false
        generation++
        fsrDraws.set(0);allDraws.set(0);resetPerformanceCadence()
        resetFrameRateHint()
        val id = generation
        val drawer=AspectVideoDrawer(outputAspect.stretch,{ org.webrtc.Fsr1Drawer.forVideoSurface(context,platform.television) },
            onScaleFailure={ mode,reason -> post { if(!released && generation==id && fsrMode==mode) fallbackFsr(reason) } },
            treatmentFactory={ org.webrtc.ImageTreatmentPipeline.forVideoSurface(context,platform.television,devicePolicy.constrainedMemory) },onTreatmentFailure={ reason ->
            post { if(!released && generation==id) {
                treatmentFailure=reason;applyTreatmentBudget()
            } }
        }).also {
            it.tvScale.onFailure = {
                post {
                    if (!released && generation == id && tvAuto.lower("presentation target unavailable", true))
                        updateOutputBuffer()
                }
            }
            it.imagePerformance = imagePerformance
            it.onShaderPreparation = onShaderPreparation
            if (systemMemoryPressure) it.onMemoryPressure()
            it.onFsrDraw={ if(!released && generation==id) fsrDraws.incrementAndGet();Unit }
            it.onDraw={ if(!released && generation==id) allDraws.incrementAndGet();Unit }
            it.sharpness=sharpness;it.saturation=saturation;it.brightness=brightness;it.contrast=contrast;it.fsrSharpness=fsrSharpness;aspectDrawer=it
            applyTreatmentBudget()
            watchImage(it)
        }
        val newView = object : OutputSurfaceViewRenderer(context) {
            override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
                drawer.layoutAspect=(right-left).toFloat()/(bottom-top).coerceAtLeast(1)
                super.onLayout(changed,left,top,right,bottom)
                updateOutputBuffer()
            }
        }
        renderer=newView
        try {
            val view=newView
            val firstSubmission = FirstSurfaceSubmission()
            val cadence = EglSubmissionCadence().also { submissionCadence = it }
            view.onBufferFailure = {
                val failedTarget = requestedBuffer
                post {
                    if (!released && generation == id && requestedBuffer == failedTarget)
                        handleOutputBufferFailure("Surface recusou o tamanho solicitado")
                }
            }
            view.onSurfaceReleaseDelay = {
                if (!released && generation == id) Log.w("xCloudMedia", "RENDERER_SURFACE_RELEASE_PENDING")
            }
            view.init(eglBase.eglBaseContext, object : RendererCommon.RendererEvents {
                override fun onFirstFrameRendered() = Unit // WebRTC emits this on delivery, before EGL draws.
                override fun onFrameResolutionChanged(width: Int, height: Int, rotation: Int) {
                    post { if (!released && generation == id) {
                        val nextWidth = if (rotation % 180 == 0) width else height
                        val nextHeight = if (rotation % 180 == 0) height else width
                        if (videoWidth.toLong() * nextHeight != videoHeight.toLong() * nextWidth) {
                            onVideoAspectChanged?.invoke()
                        }
                        if (videoWidth != nextWidth || videoHeight != nextHeight) {
                            toneLab.resetCadence()
                            tvFilterBudget.reset()
                        }
                        videoWidth = nextWidth
                        videoHeight = nextHeight
                        applyTreatmentBudget()
                        updateVideoLayout()
                    } }
                }
            },EglBase.CONFIG_PLAIN,drawer)
            view.addFrameSubmissionListener {
                if (!released && generation == id) {
                    val submittedAtNs = SystemClock.elapsedRealtimeNanos()
                    cadence.observe(submittedAtNs)
                    drawer.submitted(submittedAtNs)
                    submittedToken.incrementAndGet()
                    eglSubmissions.incrementAndGet()
                    firstSubmission.begin()?.let { epoch ->
                        post {
                            if (!released && generation == id && firstSubmission.confirm(epoch, view.holder.surface?.isValid == true)) {
                                onFirstFrameSubmitted?.invoke(submittedAtNs)
                            }
                        }
                    }
                }
            }
            view.setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FILL)
            view.setEnableHardwareScaler(useHardwareScaler)
            view.holder.addCallback(object : android.view.SurfaceHolder.Callback {
                override fun surfaceCreated(holder: android.view.SurfaceHolder) {
                    firstSubmission.surfaceChanged()
                    cadence.surfaceChanged()
                    if (!released && generation == id) {
                        imagePerformance?.reset()
                        resetFrameRateHint()
                        applyFrameRateHint(holder)
                        updateOutputBuffer()
                    }
                }
                override fun surfaceChanged(holder: android.view.SurfaceHolder, format: Int, width: Int, height: Int) {
                    if (!released && generation == id) applyFrameRateHint(holder)
                    if(!released && generation==id) updateOutputBuffer()
                }
                override fun surfaceDestroyed(holder: android.view.SurfaceHolder) {
                    firstSubmission.surfaceChanged()
                    cadence.surfaceChanged()
                    if (generation == id) { imagePerformance?.reset();resetFrameRateHint();cancelBufferVerification() }
                }
            })
            addView(view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.CENTER))
        } catch(error: Exception) {
            renderer=null;aspectDrawer=null;requestedBuffer=null
            runCatching { removeView(newView);newView.release() }
            throw error
        }
        updateVideoLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val viewport = VideoScalingPolicy.viewport(measuredWidth, measuredHeight, videoWidth, videoHeight, outputAspect)
        // Use the new window size in this measurement pass, including after PiP.
        listOfNotNull(renderer, directView).forEach { view ->
            val params = view.layoutParams as LayoutParams
            if (params.width != viewport.width || params.height != viewport.height) {
                params.width = viewport.width
                params.height = viewport.height
                view.measure(MeasureSpec.makeMeasureSpec(viewport.width, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(viewport.height, MeasureSpec.EXACTLY))
            }
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w,h,oldw,oldh)
        updateVideoGeometry()
    }

    private fun updateVideoLayout() {
        (directView ?: renderer)?.let { view ->
            val viewport = VideoScalingPolicy.viewport(width, height, videoWidth, videoHeight, outputAspect)
            if (view.width != viewport.width || view.height != viewport.height) requestLayout()
        }
        updateVideoGeometry()
    }

    private fun updateVideoGeometry() {
        displayDimensions()?.let { dimensions ->
            if (dimensions != lastDisplayDimensions) {
                lastDisplayDimensions = dimensions
                onDisplayDimensionsChanged?.invoke(dimensions)
            }
        }
        updateOutputBuffer()
    }
    fun onVideoMemoryPressure() {
        if (renderer == null) return
        inlineRecovery.reset(true)
        if (systemMemoryPressure) {
            if (fixedTv1080) applyTreatmentBudget()
            return
        }
        systemMemoryPressure = true
        aspectDrawer?.onMemoryPressure()
        imagePerformance?.pressure(SystemClock.elapsedRealtime())
        qhdMemoryAvailable = false
        tvAuto.lower("memory pressure", true)
        // Keep the track attached. The GL worker submits a held original before
        // retiring interpolation textures and forwarding subsequent originals.
        frameInterpolation?.setEnabled(false, FrameGenerationPhase.MEMORY, "memory pressure")
        updateHighRateHint(false)
        treatmentBudget = treatmentBudget.underMemoryPressure()
        treatmentCuts.add("memory pressure")
        applyTreatmentBudget()
        updateOutputBuffer()
    }

    private fun updateOutputBuffer() {
        if (applyingImage) { pendingBuffer = true; return }
        val view=renderer ?: return
        val mode=display?.mode
        val tv = platform.television
        val activity=context as? android.app.Activity
        val fullScreen=activity?.let { !it.isInMultiWindowMode && !it.isInPictureInPictureMode } ?: true
        val viewport=VideoScalingPolicy.viewport(width,height,videoWidth,videoHeight,outputAspect)
        val geometry = SurfaceGeometry(width, height, viewport, mode?.physicalWidth ?: 0,
            mode?.physicalHeight ?: 0, tv, fullScreen, constrainOptionalEffects, devicePolicy.compactVideo)
        largeMobileSurface = geometry.largeMobile
        constrainedTvSurface = geometry.constrainedTv
        fun targetFor(output: FsrOutput) = if (output == FsrOutput.AUTO && fsrOutput == FsrOutput.AUTO)
            geometry.automaticTarget(videoWidth, videoHeight, outputAspect.stretch,
                treatmentBudget.maxOutputHeight, surfaceLimit, qhdMemoryAvailable && !interpolationSession)
        else geometry.target(output, treatmentBudget.maxOutputHeight, surfaceLimit)

        // Automatic TV output alone may cross the compact policy's 1080p filter cap.
        // The private pass stays at the decoded size. Respect the actual panel mode
        // even if the Android UI reports a 1080p window on a 4K TV.
        val eligible = tv && fullScreen && !layoutOnly && !compatibility && !directOutputOnly &&
            (nativeUpscaling || fsrEnabled) && fsrOutput == FsrOutput.AUTO && requestedTreatment.autoProtect &&
            !systemMemoryPressure && !powerLimitedFilters && !interpolationSession && !fixedTvRejected &&
            imageComparison == ImageComparison.PROCESSED && !imageLab.hasImageEffects &&
            requestedTreatment.temporal == 0 && requestedTreatment.neural == 0 &&
            nominalPresentationFps == 60 && tvFilterBudget.shortEdge == null
        val tvTarget = tvAuto.choose(eligible,mode?.physicalWidth ?: 0,mode?.physicalHeight ?: 0,
            mode?.refreshRate ?: 0f,viewport,videoWidth,videoHeight,surfaceLimit)
        aspectDrawer?.tvScale?.enabled = tvTarget != null
        // Keep real Full HD source pixels on a fullscreen TV, including a 4K panel with
        // a 1080p UI. The 60-to-display sink is a pass-through at 60 Hz and
        // never needs to change the dimensions of an original frame at higher Hz.
        val keepSource = !interpolationSession || interpolationMode.sourceFps == 60
        val fixed = tvTarget == null && geometry.fitsFullHdSource(videoWidth, videoHeight) &&
            nativeUpscaling && !directOutputOnly && !compatibility && keepSource && !layoutOnly &&
            !fixedTvRejected && nominalPresentationFps == 60 && fsrOutput == FsrOutput.AUTO
        if (fixed != fixedTv1080) {
            fixedTv1080 = fixed
            filterCadence.reset()
            adaptiveImage.pause()
            applyTreatmentBudget()
            tvFilterBudget.reset()
            automaticImageQuality.reset()
            fsrPerformance.reset()
        }
        val upscaleTarget = when {
            tvTarget != null -> tvTarget
            fixed -> VideoViewport(1920,1080)
            !fsrEnabled -> null
            !automaticScaling -> targetFor(treatmentBudget.output)
            else -> {
                val hd = targetFor(FsrOutput.AUTO)
                val base = hd?.let {
                    if (devicePolicy.compactVideo || systemMemoryPressure)
                        SurfaceMemoryBudget.cap(it, maxOf(videoWidth, videoHeight), minOf(videoWidth, videoHeight))
                    else it
                }
                val canProbe = (!tv || tvAuto.mayProbe) && fullScreen && imageComparison == ImageComparison.PROCESSED &&
                    tvFilterBudget.shortEdge == null &&
                    !interpolationSession && !imageLab.hasImageEffects && reconstructionSettings.strength == 0 &&
                    !treatmentBudget.image.spatial && !treatmentBudget.image.toneActive && treatmentBudget.image.temporal == 0 &&
                    treatmentBudget.image.neural == 0 && !systemMemoryPressure
                val qhd = if (hd != null && canProbe && qhdMemoryAvailable && !devicePolicy.compactVideo) {
                    targetFor(FsrOutput.QHD_1440)
                } else null
                automaticImageQuality.selectBuffer(base, hd, qhd, canProbe)
            }
        }
        val baseTarget = upscaleTarget ?: viewport.takeIf { constrainedTvSurface }?.let(SurfaceMemoryBudget::cap)
        val target = when {
            layoutOnly -> null
            !fixed && tvFiltersActive && tvFilterBudget.shortEdge != null -> tvFilterBudget.cap(baseTarget ?: viewport)
            fixedTvRejected && baseTarget?.width == 1920 && baseTarget.height == 1080 -> null
            else -> baseTarget
        }
        if(target!=requestedBuffer) {
            tvAuto.resetCadence()
            temporalUpscale.pause()
            aspectDrawer?.temporalUpscale=false
            tvFilterBudget.resetCadence()
            toneLab.resetCadence()
            cancelBufferVerification()
            fsrPerformance.reset()
            automaticImageQuality.resetCadence()
        }
        requestedBuffer=target
        view.setOutputBuffer(target)
        view.setEnableHardwareScaler(useHardwareScaler)
        verifyOutputBuffer()
    }
    private fun cancelBufferVerification() { bufferVerification?.let(::removeCallbacks);bufferVerification=null }
    private fun outputMatches(target: VideoViewport, frame: android.graphics.Rect): Boolean {
        if (frame.width() == target.width && frame.height() == target.height) return true
        // A chroma-aligned native RCAS frame is also valid at the delayed driver check.
        return fsrEnabled && fsrOutput == FsrOutput.AUTO && !fixedTv1080 &&
            target.width == videoWidth && target.height == videoHeight &&
            org.webrtc.Fsr1Plan.matchesNativeGrid(videoWidth,videoHeight,frame.width(),frame.height())
    }

    private fun verifyOutputBuffer() {
        val target=requestedBuffer ?: return
        val view=renderer ?: return
        val actual=view.holder.surfaceFrame
        if(outputMatches(target,actual)) { cancelBufferVerification();return }
        if(bufferVerification!=null) return
        val id=generation
        bufferVerification=Runnable {
            bufferVerification=null
            if(released || generation!=id || requestedBuffer!=target || !view.isAttachedToWindow || view.holder.surface?.isValid != true) return@Runnable
            val frame=view.holder.surfaceFrame
            if(!outputMatches(target,frame)) {
                handleOutputBufferFailure(UiText.text("Surface não confirmou {0}x{1}; mantendo escala padrão",UiText.nested(target.width),UiText.nested(target.height)))
            }
        }.also { postDelayed(it,2000) }
    }
    private fun handleOutputBufferFailure(reason: String) {
        val rejected = requestedBuffer ?: return
        if (tvAuto.active == rejected) {
            surfaceLimit.reject(rejected)
            tvAuto.lower("Surface rejected output")
            updateOutputBuffer()
        } else if (fixedTv1080) {
            // A rejected fixed size must not cause a resize loop or turn off the filter.
            fixedTvRejected = true
            treatmentCuts.add("TV Surface rejected 1920x1080")
            updateOutputBuffer()
        } else if (tvFiltersActive && tvFilterBudget.shortEdge != null) {
            tvFilterBudget.rejectSize()
            treatmentCuts.add("TV Surface rejected reduced size")
            updateOutputBuffer()
        } else if (automaticScaling && automaticImageQuality.reduce("Surface rejected output")) {
            // A later profile edit resets the cadence controller, not this driver's refusal.
            if (SurfaceMemoryBudget.cap(rejected) != rejected) surfaceLimit.reject(rejected)
            updateOutputBuffer()
        } else {
            val wasScaling = fsrEnabled
            surfaceLimit.reject(rejected)
            if (layoutOnly && wasScaling) {
                fsrFailure = reason
                applyTreatmentBudget()
            }
            updateOutputBuffer()
        }
    }
    private fun fallbackFsr(reason: String) {
        if(!fsrEnabled) return
        fsrFailure=reason
        applyTreatmentBudget()
        updateOutputBuffer()
    }
    // Sample on the UI thread at stats cadence, never query SurfaceHolder on the RTC callback.
    private fun currentFilterSample(): ImageFilterSample? {
        val frame = renderer?.holder?.surfaceFrame ?: return null
        if (frame.isEmpty || compatibility || imageComparison != ImageComparison.PROCESSED) return null
        val drawer = aspectDrawer ?: return null
        if (drawer.awaitingImageDraw) return null
        val stage = if (fsrFailure != null) Stage.FAILED else drawer.fsrStage()
        val scale = when (stage) {
            Stage.RCAS, Stage.EASU, Stage.EASU_RCAS -> fsrMode
            Stage.PENDING -> return null
            else -> FsrMode.OFF
        }
        val image = drawer.treatment
        val lab = drawer.effectiveLab() ?: return null
        val profile = when {
            image.toneActive -> ImageProfiles.toneProfile(image.tone)
            scale == FsrMode.FSR1 -> ImageProfile.FSR
            image.spatial || image.temporal > 0 || image.neural > 0 || lab.level > 0 -> ImageProfile.CUSTOM
            sharpness > 0 && image.sharpening == com.xcloud.tclnative.settings.ImageSharpening.RCAS_LUMA -> ImageProfile.LIGHT
            sharpness > 0 || image.simpleSharpness > 0 || brightness != 0 || contrast != 100 || saturation != 100 -> ImageProfile.CUSTOM
            else -> ImageProfile.ORIGINAL
        }
        val intensity = when {
            image.toneActive -> image.toneIntensity
            scale != FsrMode.OFF -> fsrSharpness
            else -> sharpness
        }
        return ImageFilterSample(platform.television, profile, intensity, scale, image.simpleSharpness,
            lab.level, frame.width(), frame.height(), tvFiltersActive && tvFilterBudget.shortEdge != null,
            fixedTv1080 && frame.width() == 1920 && frame.height() == 1080,
            drawer.economyFinish, drawer.automaticFilter, drawer.sharpness,
            if (lab.level == 0) null else LabStageSample(
                lab.width, lab.height, lab.scale, lab.restoration, lab.neural),
            requestedImage, stage, videoWidth, videoHeight, drawer.effectiveResidual())
    }

    /** UI thread; fed independently of HUD visibility by the existing once-per-second stats. */
    fun observeFsrPerformance(sampledAtMs: Long,metrics: StreamMetrics,foreground: Boolean) {
        if (directOutputOnly) {
            confirmDirectImage()
            return
        }
        val now=android.os.SystemClock.elapsedRealtime()
        imageFilterSample = currentFilterSample()
        val fresh=now>=sampledAtMs && now-sampledAtMs<=500
        val draws = allDraws.get()
        val targetFps = nominalPresentationFps
        if (metrics.videoStreamId != performanceVideoStreamId) resetPerformanceCadence(metrics.videoStreamId)
        if(fsrDetailLevel>0) {
            val eligible=foreground && fresh && requestedTreatment.autoProtect && imageComparison==ImageComparison.PROCESSED
            if(reconstructionController.observe(now,draws,metrics,eligible,targetFps)) {
                applyTreatmentBudget();fsrPerformance.reset()
            }
        }
        val generationPower = refreshGenerationRate()
        frameInterpolation?.observePresentation(draws, now, foreground && fresh,
            allowRecovery = !thermalLimitReached(generationThermalStatus) && !systemMemoryPressure && !powerLimitedFilters)
        val automatic = autoToneLab
        val manualLab = !automatic && imageLabLevel > 0
        val checkTone = treatmentBudget.toneDetail && requestedTreatment.autoProtect
        val canResolve = allowTemporalResolve && (automatic || fsrEnabled && !requestedTreatment.toneActive && requestedTreatment.autoProtect) &&
            !devicePolicy.compactVideo && !constrainOptionalEffects && !compatibility && treatmentFailure==null &&
            !interpolationSession && !requestedTreatment.spatial && requestedTreatment.temporal==0 &&
            requestedTreatment.neural==0 && imageComparison==ImageComparison.PROCESSED &&
            !manualLab && !economyFinish && tvFilterBudget.shortEdge==null
        // A manual TV grade may also be in economy mode with no automatic extras.
        val retryPending = economyFinish && fixedTv1080 && !finishRetryUsed && !interpolationSession
        val checkPower = tvAuto.active != null || tvAuto.canRecover || adaptiveOptions != null || automatic || checkTone || automaticScaling || canResolve ||
            autoFilters != AutomaticImageFilters.OFF || retryPending
        val limited = when {
            !checkPower -> false
            generationPower != null -> generationPower.saving || thermalLimitReached(generationPower.thermal)
            else -> {
                val power = readVideoPower()
                power.saving || thermalLimitReached(power.thermal)
            }
        }
        if (powerLimitedFilters != limited) {
            powerLimitedFilters = limited
            applyTreatmentBudget()
        }
        val monitorMemory = !systemMemoryPressure && (aspectDrawer?.hasImagePrograms == true ||
            frameInterpolation?.acceptingGeneration == true ||
            requestedBuffer?.let { it.width.toLong() * it.height > 1920L * 1080 } == true)
        if ((automatic || canResolve || adaptiveOptions != null || monitorMemory || tvAuto.canRecover) &&
            lastVideoMemoryCheck?.let { now - it in 0L until 5_000L } != true) refreshVideoCapacity(now)
        // Prefer lowering presentation resolution to disabling the requested finish.
        // Compare EGL submissions against the actual stream, not a constant 60 fps.
        if (tvAuto.active != null || tvAuto.canRecover) {
            val target = tvAuto.active
            val frame = renderer?.holder?.surfaceFrame
            val ready = foreground && fresh && !systemMemoryPressure &&
                frame?.width() == (target?.width ?: 1920) && frame.height() == (target?.height ?: 1080)
            val changed = if (limited) tvAuto.lower("power or thermal limit", true)
                else tvAuto.observe(sampledAtMs,eglSubmissions.get(),metrics,ready,targetFps)
            if (changed) {
                updateOutputBuffer()
                return
            }
        }
        if (adaptiveOptions != null) {
            val frame = renderer?.holder?.surfaceFrame
            val output = (frame?.width() ?: 0).toLong() * (frame?.height() ?: 0)
            val ceiling = if (foreground && fresh) adaptiveCeiling(videoWidth.toLong()*videoHeight,output) else 0
            if (adaptiveImage.observe(sampledAtMs,eglSubmissions.get(),metrics,ceiling,targetFps)) {
                applyTreatmentBudget()
                fsrPerformance.reset()
            }
        }
        val wasResolving = temporalUpscale.active
        if (canResolve) {
            val surface = renderer?.holder?.surfaceFrame
            val output = (surface?.width() ?: 0).toLong() * (surface?.height() ?: 0)
            val allowed = TemporalUpscaleController.supported(toneCapacity,devicePolicy.compactVideo,
                limited || constrainOptionalEffects,interpolationSession,videoWidth.toLong()*videoHeight,output,
                automatic && toneLab.tier>=ToneLabController.Tier.RESTORE,fsrEnabled)
            val panel = display?.refreshRate?.takeIf { it.isFinite() && it>=24f }?.let { kotlin.math.round(it).toInt() }
            temporalUpscale.observe(sampledAtMs,eglSubmissions.get(),metrics,
                allowed && foreground && fresh && eglSubmissions.get()>0,minOf(targetFps,panel ?: targetFps))
        } else temporalUpscale.pause()
        if (temporalUpscale.active != wasResolving) {
            applyTreatmentBudget()
            fsrPerformance.reset()
            if (wasResolving) {
                toneLab.resetCadence()
                automaticImageQuality.resetCadence()
            }
        }
        if (automatic) {
            tonePowerLimited = limited
            val eligible = foreground && fresh && imageComparison == ImageComparison.PROCESSED &&
                !interpolationSession && !limited && eglSubmissions.get() > 0
            val panelFps = display?.refreshRate?.takeIf { it.isFinite() && it >= 24f }?.let { kotlin.math.round(it).toInt() }
            if (constrainToneLab() || toneLab.observe(sampledAtMs, eglSubmissions.get(), metrics, eligible,
                    minOf(targetFps, panelFps ?: targetFps))) {
                applyTreatmentBudget()
                fsrPerformance.reset()
            }
        } else if (checkTone && limited) {
            treatmentBudget = treatmentBudget.copy(toneDetail=false)
            treatmentCuts.add("SDR tone compact (power/thermal)")
            applyTreatmentBudget()
            fsrPerformance.reset()
        }
        if (tvAuto.active != null) {
            fsrPerformance.observe(now, draws, metrics, foreground && fresh, targetFps, measureOnly = true)
            return
        }
        if (automaticScaling) {
            val panelFps = display?.refreshRate?.takeIf { it.isFinite() && it >= 24f }?.let { kotlin.math.round(it).toInt() }
            val automaticFps = minOf(targetFps, panelFps ?: targetFps)
            val validSurface = renderer?.holder?.surfaceFrame?.let { frame ->
                requestedBuffer?.let { frame.width() == it.width && frame.height() == it.height }
            } == true
            val changed = if (limited) {
                automaticImageQuality.resetCadence()
                automaticImageQuality.reduce("power or thermal limit", toBase = true)
            } else {
                automaticImageQuality.observe(sampledAtMs, eglSubmissions.get(), metrics,
                    foreground && fresh && validSurface, automaticFps)
            }
            if (changed) updateOutputBuffer()
        }
        // Compare actual submissions with input. A slow game, a 30 Hz cap, missing
        // samples or packet loss alone must not downgrade a healthy local pass.
        val submitted = eglSubmissions.get()
        val standby = fixedTv1080 && frameInterpolation?.targetFps == 60 && frameInterpolation?.activeSourceFps == 60
        // Only one recovery attempt per treatment. A failed retry cannot loop
        // between full and economy programs on a marginal device.
        val recovering = retryPending && tvFiltersActive && !systemMemoryPressure && !powerLimitedFilters
        val eligible = (!economyFinish || recovering) && !limited && (!interpolationSession || standby) && !compatibility &&
            !directOutputOnly && treatmentFailure == null && requestedTreatment.autoProtect &&
            imageComparison == ImageComparison.PROCESSED && foreground && fresh && submitted > 0 &&
            (autoFilters != AutomaticImageFilters.OFF || fixedTv1080 && tvFiltersActive)
        val panel = display?.refreshRate?.takeIf { it.isFinite() && it >= 24f }?.let { kotlin.math.round(it).toInt() }
        filterCadence.sample(sampledAtMs, submitted, metrics, eligible, minOf(targetFps, panel ?: targetFps))
        if (recovering && filterCadence.fullRateMs >= 20_000 && imagePerformance?.hasGpuHeadroom(now) == true) {
            finishRetryUsed = true
            economyFinish = false
            filterCadence.reset()
            treatmentCuts.add("TV 1080p full finish restored")
            applyTreatmentBudget()
            fsrPerformance.reset()
            return
        }
        if (!economyFinish && filterCadence.slowMs >= 3_000) {
            economyFinish = true
            filterCadence.reset()
            temporalUpscale.pause()
            treatmentCuts.add(if (fixedTv1080) "TV 1080p lightweight finish" else "automatic filters paused")
            applyTreatmentBudget()
            fsrPerformance.reset()
            tvFilterBudget.resetCadence()
            return
        }
        // Preserve the Full HD surface, manual sharpness and profile strength.
        if (fixedTv1080) {
            fsrPerformance.observe(now, draws, metrics, foreground && fresh, targetFps, measureOnly = true)
            return
        }
        // Give optional passes and output above the base tier their existing rollback first.
        // For the remaining native filters, lower local fill cost before dropping the effect.
        if (platform.television) {
            val frame = renderer?.holder?.surfaceFrame
            val width = frame?.width() ?: 0
            val height = frame?.height() ?: 0
            val ready = foreground && fresh && tvFiltersActive &&
                (requestedBuffer?.let { it.width == width && it.height == height } != false) &&
                (!automaticScaling || automaticImageQuality.output == AutomaticImageQuality.Tier.LIGHT) &&
                (!automatic || toneLab.tier == ToneLabController.Tier.COMPACT) &&
                (!fsrEnabled || minOf(width,height) <= 1080) && fsrDetailLevel == 0
            val panelFps = display?.refreshRate?.takeIf { it.isFinite() && it >= 24f }?.let { kotlin.math.round(it).toInt() }
            if (tvFilterBudget.observe(sampledAtMs, eglSubmissions.get(), metrics, minOf(targetFps, panelFps ?: targetFps),
                    ready, width, height)) {
                treatmentCuts.add("TV • ${tvFilterBudget.shortEdge}p")
                applyTreatmentBudget()
                fsrPerformance.reset()
                updateOutputBuffer()
                return
            }
        }
        val hasImageTreatment = treatmentBudget.image.active || treatmentBudget.image.simpleSharpness > 0
        if(imageComparison!=ImageComparison.PROCESSED || compatibility || (!requestedTreatment.autoProtect && !manualLab) ||
            (!hasImageTreatment && !manualLab && (!fsrEnabled || fsrDetailLevel==0 && aspectDrawer?.isFsrBypassed()==true))) { fsrPerformance.reset();return }
        val slow=fsrPerformance.observe(now,draws,metrics,foreground && fresh,targetFps) ?: return
        val rate=String.format(java.util.Locale.US,"%.1f",slow.drawsPerSecond)
        if (automaticScaling && automaticImageQuality.reduce("protection rollback ($rate draws/s)")) {
            updateOutputBuffer()
            return
        }
        if (automatic && toneLab.reduce()) {
            applyTreatmentBudget();fsrPerformance.reset();return
        }
        if(manualLab) {
            imageLabLevel--;treatmentCuts.add("image lab level $imageLabLevel ($rate draws/s)")
            applyTreatmentBudget();fsrPerformance.reset();return
        }
        val outputHeight = requestedBuffer?.let { minOf(it.width,it.height) } ?: minOf(width,height)
        val temporalCut = if (!interpolationSession && treatmentBudget.image.temporal > 0) treatmentBudget.reduce(outputHeight) else null
        if(temporalCut==null && fsrDetailLevel>0 && reconstructionController.reduce()) {
            treatmentCuts.add("FSR detail level ${reconstructionController.level} ($rate draws/s)")
            applyTreatmentBudget();fsrPerformance.reset();return
        }
        // The automatic controller has already removed the detail pass at its lowest tier.
        val remaining = if (automatic) treatmentBudget.copy(toneDetail=false) else treatmentBudget
        val cut=temporalCut ?: remaining.reduce(outputHeight)
        if(cut!=null) {
            treatmentBudget=cut.effective;treatmentCuts.add("${cut.stage} ($rate draws/s)")
            applyTreatmentBudget();updateOutputBuffer();fsrPerformance.reset()
        } else if (treatmentBudget.image.simpleSharpness > 0) {
            treatmentBudget = treatmentBudget.copy(image = treatmentBudget.image.copy(simpleSharpness = 0))
            treatmentCuts.add("simple sharpening off ($rate draws/s)")
            applyTreatmentBudget();fsrPerformance.reset()
        } else fallbackFsr(UiText.text("proteção de fluidez: {0} desenhos FSR/s por {1}s; escala padrão nesta partida",UiText.nested(rate),UiText.nested(slow.durationMs/1000)))
    }

    private fun resetPerformanceCadence(videoStreamId: String? = null) {
        performanceVideoStreamId = videoStreamId
        tvAuto.resetCadence()
        adaptiveImage.pause()
        applyTreatmentBudget()
        filterCadence.reset()
        temporalUpscale.pause()
        aspectDrawer?.temporalUpscale=false
        tvFilterBudget.resetCadence()
        toneLab.resetCadence()
        fsrPerformance.reset()
        automaticImageQuality.resetCadence()
        reconstructionController.resetCadence()
    }

    private var trackFirstDelivery: ((Long) -> Unit)? = null

    suspend fun attachVideoTrack(track: VideoTrack, current: () -> Boolean, firstDelivery: (Long) -> Unit) =
        rendererChanges.withLock {
            if (!released && current()) attachTrackNow(track, firstDelivery, current)
        }

    private suspend fun attachTrackNow(track: VideoTrack, firstDelivery: (Long) -> Unit,
                                       current: () -> Boolean = { true }) {
        if (currentTrack === track) return
        detachTrack()
        currentCoroutineContext().ensureActive()
        if (!current()) return
        if (directOutputOnly) {
            attachDirectTrack(track, firstDelivery)
            return
        }
        val view = renderer ?: return
        val drawer = aspectDrawer
        val id = generation
        val deliveryClock = AtomicLong(Long.MIN_VALUE)
        lastDeliveryMs = deliveryClock
        fun acceptsDelivery() = generation == id && !released && lastDeliveryMs === deliveryClock
        val delivery=VideoSink { frame ->
            if (acceptsDelivery()) {
                drawer?.sourceAspect=frame.rotatedWidth.toFloat()/frame.rotatedHeight.coerceAtLeast(1)
                drawer?.sourceWidth=frame.rotatedWidth; drawer?.sourceHeight=frame.rotatedHeight
                view.onFrame(frame)
            }
        }
        val lab = imageLab
        val motion = if (attachmentBlocker() == null) {
            val highRate = lab.frameGeneration.sourceFps == 60
            val initial = generationTarget(lab.frameGeneration)
            val scheduler=ImageLabGlScheduler()
            val useFence = tryMotionFence
            val adaptive = lab.frameGeneration.displayAdaptive
            val exchange = if ((adaptive || !highRate) && !useFence && Build.VERSION.SDK_INT >= 29)
                drawer?.motionTextures else null
            MotionFrameSink(delivery, {
                GlesMotionInterpolator(context, eglBase.eglBaseContext, scheduler.handler,
                    (drawer?.imageLab ?: lab).protection.ordinal, useFence = useFence, highRate = highRate,
                    adaptive = adaptive, exchange = exchange)
            }, scheduler,
                sourceFps = lab.frameGeneration.sourceFps, initialTargetFps = initial.fps,
                initialPause = initial.pause,
                suspendOnPerformance = lab.performanceProtection,
                adaptiveCadence = adaptive, detectSource = lab.frameGeneration.detectsSource,
                multiplier = lab.effectiveMultiplier)
        }else null
        val limit = PresentationLimit(presentationFps, motion != null, compatibility)
        if (limit.webRtcFps > 0) view.setFpsReduction(limit.webRtcFps.toFloat()) else view.disableFpsReduction()
        val beforePacing = limit.beforePacing
        frameInterpolation=motion
        interpolationSession = motion != null
        interpolationMode = if (motion != null) lab.frameGeneration else ExperimentalFrameGeneration.OFF
        updateOutputBuffer()
        refreshGenerationRate()
        applyTreatmentBudget()
        val paced = if (motion == null && pacingMode == PresentationPacing.SMOOTH && !compatibility) {
            FramePacedVideoSink(delivery, failed = { error ->
                post { if (acceptsDelivery()) onRenderError?.invoke(error) }
            }).apply {
                observer = PacingObserver { waited, replaced ->
                    if (acceptsDelivery()) imagePerformance?.paced(SystemClock.elapsedRealtime(), waited, replaced)
                }
            }
        } else null
        pacedSink = paced
        val output = motion ?: paced ?: delivery
        val trace = imagePerformance?.latency
        val immediate = motion == null && paced == null && beforePacing == null && !compatibility
        val sink = VideoSink { frame ->
            if (acceptsDelivery()) {
                val now = SystemClock.elapsedRealtime()
                trace?.track(SystemClock.elapsedRealtimeNanos(), immediate)
                if (deliveryClock.getAndSet(now) == Long.MIN_VALUE) firstDelivery(now)
                originalFrame.getAndSet(null)?.let { request ->
                    frame.retain()
                    if (!request.trySend(frame).isSuccess) frame.release()
                }
                recordingSink?.onFrame(frame)
                if (beforePacing == null || beforePacing.accept(System.nanoTime(), frame.timestampNs)) {
                    output.onFrame(frame)
                } else {
                    imagePerformance?.limited(now)
                }
            }
        }
        try {
            track.addSink(sink)
            trackSink = sink
            currentTrack = track
            trackFirstDelivery = firstDelivery
        } catch (e: Exception) {
            motion?.close()
            frameInterpolation = null
            interpolationMode = ExperimentalFrameGeneration.OFF
            interpolationSession = false
            updateHighRateHint(false)
            paced?.close()
            pacedSink = null
            onRenderError?.invoke(e)
        }
    }

    private fun attachDirectTrack(track: VideoTrack, firstDelivery: (Long) -> Unit) {
        val deliveryClock = AtomicLong(Long.MIN_VALUE)
        lastDeliveryMs = deliveryClock
        val sink = VideoSink { frame ->
            if (!released && lastDeliveryMs === deliveryClock && DirectSurfaceVideoDecoder.isSurfaceFrame(frame)) {
                val now = SystemClock.elapsedRealtime()
                if (deliveryClock.getAndSet(now) == Long.MIN_VALUE) firstDelivery(now)
            }
        }
        try {
            track.addSink(sink)
            trackSink = sink
            currentTrack = track
            trackFirstDelivery = firstDelivery
        } catch (error: Exception) {
            onRenderError?.invoke(error)
        }
    }

    suspend fun detachTransportTrack() = rendererChanges.withLock {
        resetPerformanceCadence()
        detachTrack()
    }

    private suspend fun detachTrack() {
        val track = currentTrack
        val sink = trackSink
        val motion = frameInterpolation
        val paced = pacedSink
        frameInterpolation = null
        generationThermalStatus = null
        generationRamp.reset()
        activeDisplayHz = null
        interpolationMode = ExperimentalFrameGeneration.OFF
        updateHighRateHint(false)
        pacedSink = null
        interpolationSession=false
        trackSink = null
        currentTrack = null
        trackFirstDelivery = null
        lastDeliveryMs = AtomicLong(Long.MIN_VALUE)
        if (sink == null && motion == null && paced == null) return
        withContext(NonCancellable + Dispatchers.IO) {
            try {
                if (sink != null) track?.removeSink(sink)
            } finally {
                try { motion?.close() } finally { paced?.close() }
            }
        }
    }

    suspend fun clearSession() = rendererChanges.withLock {
        if (!released) clearSessionLocked()
    }

    private suspend fun clearSessionLocked() {
        cancelBufferVerification();fsrPerformance.reset()
        fsrRequested=false
        originalFrame.getAndSet(null)?.cancel()
        recordingSink = null
        onFirstFrameSubmitted = null
        onShaderPreparation = null
        onRenderError = null
        directOutputOnly = false
        retireRenderer()
    }

    private suspend fun retireRenderer() = withContext(NonCancellable) {
        generation++
        cancelBufferVerification()
        val previous = renderer
        resetFrameRateHint()
        retireDirectOutput()
        renderer = null; aspectDrawer = null; requestedBuffer = null
        val cleanup = MediaCleanup()
        cleanup.step("detach") { detachTrack() }
        if (previous != null) {
            cleanup.step("egl-surface") { previous.retireEglSurface() }
            cleanup.step("view") { removeView(previous) }
            cleanup.step("egl") { withContext(Dispatchers.IO) { previous.release() } }
            Log.i("xCloudMedia", "RENDERER_RELEASE/ ${cleanup.diagnostics()}")
        }
        cleanup.throwIfFailed()
    }
    private fun attachmentBlocker() = generationBlocker(
        imageLab, imageComparison, presentationFps, directOutputOnly, compatibility,
        devicePolicy.constrainedMemory, systemMemoryPressure,
        if (imageLab.frameGeneration == ExperimentalFrameGeneration.OFF) 0 else declaredGles()
    )

    fun frameGenerationSummary(): String? {
        frameInterpolation?.let {
            val state=it.snapshot()
            val requested=imageLab.frameGeneration!=com.xcloud.tclnative.settings.ExperimentalFrameGeneration.OFF
            val resumedComparison=state.phase==FrameGenerationPhase.COMPARISON && imageComparison==ImageComparison.PROCESSED && imageLab.comparison==ImageComparison.PROCESSED
            if (requested && (state.phase == FrameGenerationPhase.OFF || resumedComparison))
                return state.copy(phase = FrameGenerationPhase.NEXT_SESSION).text()
            val target = it.targetFps.takeIf { fps -> it.acceptingGeneration && fps > it.activeSourceFps }
            val thermalLimit = imageLab.thermalProtection && Build.VERSION.SDK_INT >= 29 &&
                interpolationMode.displayAdaptive && generationRamp.limited
            return state.text(target, thermalLimit)
        }
        val blocker = attachmentBlocker()
        if (blocker == FrameGenerationPhase.OFF) return null
        return FrameGenerationSnapshot(blocker ?: FrameGenerationPhase.NEXT_SESSION).text()
    }
    private fun appliedLab() = if (compatibility || directOutputOnly || imageComparison == ImageComparison.ORIGINAL ||
        treatmentFailure != null) ImageLabPipeline.Applied.OFF else aspectDrawer?.effectiveLab()

    private fun imageDiagnostics(): String {
        val applied = appliedLab()
        val active=if(directOutputOnly || compatibility || treatmentFailure!=null || imageComparison==ImageComparison.ORIGINAL) ImageTreatmentSettings() else treatmentBudget.image.copy(
            neural=aspectDrawer?.effectiveNeural() ?: 0,temporal=aspectDrawer?.effectiveTemporal() ?: 0)
        fun describe(value: ImageTreatmentSettings)="${value.sharpening.name}; deband=${value.deband}%; cleanup=${value.cleanup}%; chroma=${value.chroma}%; AA=${value.antialias}%; temporal=${value.temporal}%; neural=${value.neural}%; simple_sharpness=${value.simpleSharpness}%" +
            if (value.toneActive) "; sdr_tone=${value.tone}/${value.toneIntensity}%" else ""
        return (requestedImage?.let { "IMAGE_PROFILE/requested=${it.profile}; scaling=${it.scaling}; intensity=${it.intensity}; sharpness=${it.simpleSharpness}\n" } ?: "") +
            (currentFilterSample()?.let { "IMAGE_PROFILE/applied=${it.profile}; fsrStage=${it.fsrStage}; intensity=${it.intensity}; sharpness=${it.simpleSharpness}\n" } ?: "") +
            (frameGenerationSummary()?.let { "$it\n" } ?: "")+UiText.join(UiText.text("Tratamento solicitado: {0}",UiText.nested(describe(requestedTreatment))),"\n",
            UiText.text("Tratamento aplicado: {0}",UiText.nested(describe(active))),"\n",
            if (active.toneActive) "SDR_TONE/detail=${if(aspectDrawer?.toneDetail == true) "full" else "compact"}\n" else "",
            if (active.toneActive && autoToneLab) {
                val lab = aspectDrawer?.imageLab
                "SDR_LAB/AUTO tier=${toneLab.tier} ceiling=${toneLab.ceiling} plannedRestoration=${lab?.restoration}% " +
                    "hud=${lab?.protection} plannedScale=${lab?.supersampling} powerLimit=$tonePowerLimited " +
                    "headroomMiB=${toneCapacity.freeAboveThresholdMiB} GLES3=${toneCapacity.gles3} ${toneLab.reason}\n"
            } else "",
            "AUTO_IMAGE/tier=${adaptiveImage.level} plan=$imagePlan detail=${if (fsrDetailLevel>0) detailStrength else 0}% inlineLab=${aspectDrawer?.effectiveResidual() ?: 0}%\n",
            "INLINE_LAB/trimmed=$systemMemoryPressure waitingForMemory=${inlineRecovery.blocked} cadenceLimited=$economyFinish\n",
            "AUTO_FILTERS/requested=${autoFilters.strength}% applied=${aspectDrawer?.automaticFilter ?: 0}% " +
                "native=${autoFilters.nativeSharpness}% sharpness=${aspectDrawer?.sharpness ?: 0}% " +
                "economy=${aspectDrawer?.economyFinish == true} powerLimit=$powerLimitedFilters\n",
            "Cuts: ${treatmentCuts.joinToString()}${treatmentFailure?.let { "; $it" } ?: ""}\n",
            if (platform.television) "TV_AUTO_OUTPUT/request=${tvAuto.active ?: "base"}; sourcePass=${aspectDrawer?.tvScale?.active}; storage=${aspectDrawer?.tvScale?.storage}; present=${aspectDrawer?.tvScale?.presentation}; ${tvAuto.reason}\n" else "",
            if(automaticScaling) "VIDEO_AUTO_QUALITY/tier=${automaticImageQuality.output}; ceiling=${automaticImageQuality.ceiling}; ${automaticImageQuality.decision}\n" else "",
            aspectDrawer?.treatmentDiagnostics() ?: "Treatment: off","\n",
            if(fsrMode==FsrMode.FSR1) "FSR detail requested=${reconstructionSettings.quality}; applied level=$fsrDetailLevel; ${reconstructionController.decision}\n" else "",
            pacedSink?.diagnostics() ?: "Pacing: immediate","\n",
            submissionCadence.diagnostics(),"\n",
            "Image lab requested=$imageLab | planned level=${aspectDrawer?.imageLabLevel ?: imageLabLevel} " +
                "| effective level=${applied?.level ?: "pending"} | constrainedMemory=${devicePolicy.constrainedMemory}\n",
            if (applied != null && applied.level > 0)
                "LAB_STAGE/size=${applied.width}x${applied.height} scale=${applied.scale} restoration=${applied.restoration}% neural=${applied.neural}\n" else "",
            "Comparison=$imageComparison | temporal history suspended for interpolation=$interpolationSession\n",
            frameInterpolation?.diagnostics() ?: "Frame generation: off (applies on next session)")
    }
    fun memoryDiagnostics(): String =
        "VIDEO_DEVICE/SDK=${Build.VERSION.SDK_INT}; RAM_MIB=${totalRamMiB ?: "n/d"}; FIRMWARE=${Build.DISPLAY.take(96)}\n" +
            "VIDEO_MEMORY/LARGE_MOBILE_SURFACE=$largeMobileSurface; CONSTRAINED_TV_SURFACE=$constrainedTvSurface; " +
            "SYSTEM_PRESSURE=$systemMemoryPressure; " +
            "HARDWARE_SCALER=$useHardwareScaler; " +
            "SURFACE_LIMIT=${surfaceLimit.tier}; REJECTED=${surfaceLimit.lastRejected?.let { "${it.width}x${it.height}" } ?: "NONE"}; " +
            "FIXED_TV_1080P=$fixedTv1080 | BUFFER_REQUEST=${requestedBuffer?.let { "${it.width}x${it.height}" } ?: "AUTO"}"

    /** Android exposes surface/display geometry, but no public API reports TCL AiPQ activation. */
    fun diagnostics(): String {
        val surface = (directView ?: renderer)?.holder?.surfaceFrame
        val size = if (surface != null && surface.width() > 0 && surface.height() > 0)
            "${surface.width()}x${surface.height()}" else "n/d"
        val mode = display?.mode
        val output = mode?.let { "${it.physicalWidth}x${it.physicalHeight}@${kotlin.math.round(it.refreshRate).toInt()} Hz" } ?: "n/d"
        val layout=renderer?.let { "${it.width}x${it.height}" } ?: "n/d"
        val expected=VideoScalingPolicy.viewport(width,height,videoWidth,videoHeight,outputAspect)
        val minimalSupport=if(android.os.Build.VERSION.SDK_INT>=30) runCatching { display?.isMinimalPostProcessingSupported }.getOrNull() else null
        val minimalLabel=when(minimalSupport) { true -> UiText.text("sim");false -> UiText.text("não");null -> "n/d" }
        return UiText.join(UiText.text("Surface {0} → janela {1}x{2} | Saída Android: {3}\n",UiText.nested(size),UiText.nested(width),UiText.nested(height),UiText.nested(output)),UiText.text("Layout do vídeo: {0} | Área calculada: {1}x{2} | Quadro do renderer: {3}x{4}\n",UiText.nested(layout),UiText.nested(expected.width),UiText.nested(expected.height),UiText.nested(videoWidth),UiText.nested(videoHeight)),UiText.text("Escala da Surface: {0}; imagem ajustada à janela | Conteúdo {1} FPS sinalizado à Surface: {2} | Pós-processamento mínimo: {3}; suporte Android declarado: {4}\n",UiText.nested(if(fsrEnabled) UiText.text("renderer na resolução de saída do escalador") else if (nativeUpscaling) "HW solicitada" else "HW desativada"),UiText.nested(surfaceHintFps),UiText.nested(if (frameRateHintRequested) UiText.text("sim") else UiText.text("não confirmado")),UiText.nested(if (minimalPostProcessingRequested) "solicitado" else UiText.text("padrão")),UiText.nested(minimalLabel)),UiText.text("Proporção: {0} | Nitidez padrão: {1}% | Saturação: {2}% | Brilho: {3}% | Contraste: {4}% | Apresentação: até {5} FPS | AiPQ: não verificável pelo app\n",UiText.nested(aspect.label),UiText.nested(aspectDrawer?.sharpness ?: sharpness),UiText.nested(saturation),UiText.nested(brightness),UiText.nested(contrast),UiText.nested(frameInterpolation?.targetFps ?: nominalPresentationFps)),(if(fsrRequested) UiText.text("Saída do escalador solicitada: {0} | buffer solicitado: {1}\n",UiText.nested(fsrOutput.label),UiText.nested(requestedBuffer?.let { "${it.width}x${it.height}" } ?: UiText.text("escala padrão"))) else ""),(if(fsrEnabled) UiText.text("Cadência local do renderer: {0} (não mede GPU nem FPS do jogo/tela)\n",UiText.nested(fsrPerformance.lastRate?.let { String.format(java.util.Locale.US,"%.1f desenhos/s",it) } ?: UiText.text("aguardando amostras"))) else ""),(if(fsrFailure!=null) UiText.text("Escalador: retorno à escala padrão — {0}",UiText.nested(fsrFailure)) else if(fsrRequested && compatibility) UiText.text("AMD FSR 1.0.2: inativo no modo Compatibilidade") else aspectDrawer?.fsrDiagnostics() ?: UiText.text("AMD FSR 1.0.2: desligado"))) + "\n" + imageDiagnostics() + "\nVIDEO_RENDERER/${directOutputState()}\n" + directCadence.diagnostics()
    }

    fun liveImageStatus(): String {
        val applied = appliedLab()
        val residual = aspectDrawer?.effectiveResidual() ?: 0
        val original = directOutputOnly || compatibility || imageComparison == ImageComparison.ORIGINAL
        val stage = if (fsrFailure != null) Stage.FAILED else aspectDrawer?.fsrStage()
        val scaled = when (stage) {
            Stage.RCAS -> "${fsrMode.label} · RCAS"
            Stage.EASU -> "${fsrMode.label} · EASU"
            Stage.EASU_RCAS -> "${fsrMode.label} · EASU + RCAS"
            else -> null
        }
        val method = when {
            original -> UiText.text("Imagem original")
            aspectDrawer?.awaitingImageDraw == true || stage == Stage.PENDING -> UiText.text("aguardando amostras")
            treatmentFailure == null && treatmentBudget.image.toneActive -> {
                val image = treatmentBudget.image
                val tone = ImageProfiles.toneProfile(image.tone).label + " " + image.toneIntensity + "%"
                if (scaled != null) "$tone • $scaled" else tone
            }
            scaled != null -> "$scaled $fsrSharpness%"
            stage == Stage.BYPASSED || stage == Stage.FAILED ->
                currentFilterSample()?.profile?.label ?: UiText.text("não confirmado")
            treatmentFailure == null && treatmentBudget.image.simpleSharpness == 0 && !treatmentBudget.image.active &&
                sharpness == 0 && saturation == 100 && brightness == 0 && contrast == 100 &&
                (applied?.level ?: 0) == 0 -> UiText.text("Imagem original")
            treatmentBudget.image.sharpening == com.xcloud.tclnative.settings.ImageSharpening.RCAS_LUMA &&
                sharpness > 0 && treatmentFailure == null -> UiText.text("Perfil leve")
            else -> UiText.text("Padrão do aparelho")
        }
        val amount = if (original || treatmentFailure != null) 0 else treatmentBudget.image.simpleSharpness
        return listOfNotNull(compactDiagnostics(),
            if (directTarget?.active() == true) UiText.text("Saída direta — experimental") else null,
            requestedImage?.let { UiText.text("Perfil solicitado: {0}", UiText.nested(it.label())) },
            UiText.text("Tratamento aplicado: {0}", UiText.nested(method)),
            if (!original && requestedImage?.scaling == FsrMode.FSR1 && scaled == null && stage != Stage.PENDING)
                UiText.text("AMD FSR 1.0.2: desligado") else null,
            if (!original && surfaceLimit.lastRejected != null) UiText.text("Saída reduzida por incompatibilidade. Alvo atual de {0}",
                UiText.nested(requestedBuffer?.let { "${it.width}×${it.height}" } ?: UiText.text("escala padrão"))) else null,
            if (!original && treatmentFailure == null && (imageLab.hasImageEffects || automaticLabSelected ||
                    imagePlan.restoration > 0 || imagePlan.scale.scale > 1f)) {
                val status = when {
                    applied == null || aspectDrawer?.awaitingImageDraw == true -> UiText.text("aguardando amostras")
                    residual > 0 -> UiText.join(UiText.text("Automático"), " · ",
                        UiText.text("Restauração residual: {0}%", UiText.nested(residual)))
                    applied.level == 0 && automaticLabSelected -> UiText.join(UiText.text("Automático"), " · ",
                        UiText.text("Restauração residual: {0}%", UiText.nested(0)))
                    applied.level == 0 -> UiText.text("Desativado")
                    else -> {
                        val detail = if (applied.neural) UiText.text("Reconstrução neural: {0}%", UiText.nested(applied.restoration))
                            else UiText.text("Restauração residual: {0}%", UiText.nested(applied.restoration))
                        val scale = String.format(UiText.locale, "%.2f×", applied.scale)
                        "$detail · $scale (${applied.width}×${applied.height})"
                    }
                }
                UiText.text("Laboratório de imagem: {0}", UiText.nested(status))
            } else null,
            if (!original && treatmentFailure == null && adaptiveOptions != null) {
                val temporal = aspectDrawer?.effectiveTemporal() ?: 0
                val neural = aspectDrawer?.effectiveNeural() ?: 0
                listOfNotNull(
                    if (imagePlan.detail > 0 && fsrDetailLevel > 0)
                        UiText.text("Intensidade dos detalhes: {0}%", UiText.nested(detailStrength)) else null,
                    if (imagePlan.temporal > 0 && temporal > 0)
                        UiText.text("Estabilidade temporal: {0}%", UiText.nested(temporal)) else null,
                    if (imagePlan.neural > 0 && neural > 0)
                        UiText.text("Reconstrução neural: {0}%", UiText.nested(neural)) else null
                ).takeIf { it.isNotEmpty() }?.joinToString(" · ")
            } else null,
            UiText.text("Nitidez simples: {0}%", UiText.nested(amount)),
            (treatmentCuts + listOfNotNull(fsrFailure, treatmentFailure)).takeIf { it.isNotEmpty() }?.let {
                UiText.text("Proteção de fluidez") + " · " + it.joinToString(" · ")
            }
        ).joinToString("\n")
    }

    fun compactDiagnostics(): String {
        val surface = (directView ?: renderer)?.holder?.surfaceFrame
        val mode = display?.mode
        return UiText.join(UiText.text("Surface {0}x{1} → saída Android ",UiText.nested(surface?.width() ?: 0),UiText.nested(surface?.height() ?: 0)),(mode?.let { "${it.physicalWidth}x${it.physicalHeight}@${kotlin.math.round(it.refreshRate).toInt()}Hz" } ?: "n/d"))
    }

    suspend fun release() = rendererChanges.withLock {
        if (released) return@withLock
        val cleanup = MediaCleanup()
        cleanup.step("renderer") { clearSessionLocked() }
        released = true
        stopWatchingDisplay()
        cleanup.step("shared-egl") {
            if (egl.isInitialized()) withContext(NonCancellable + Dispatchers.IO) { eglBase.release() }
        }
        cleanup.throwIfFailed()
    }
}
