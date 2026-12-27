package com.xcloud.tclnative.renderer

import android.os.SystemClock
import com.xcloud.tclnative.diagnostics.ImagePerformance
import com.xcloud.tclnative.i18n.UiText
import org.webrtc.Fsr1Drawer
import org.webrtc.ImageGpuTimer

import org.webrtc.GlRectDrawer
import org.webrtc.TextureDrawers
import org.webrtc.RendererCommon
import org.webrtc.ImageAdjustmentDrawer
import org.webrtc.FsrUpscaler
import org.webrtc.ImageTreatmentPipeline
import org.webrtc.ImageLabPipeline
import org.webrtc.ImageShaderPreparation
import com.xcloud.tclnative.settings.ImageSharpening
import com.xcloud.tclnative.settings.ImageTreatmentSettings
import com.xcloud.tclnative.settings.ImageLabSettings
import com.xcloud.tclnative.settings.FsrMode

/** Removes only EglRenderer's centered aspect crop; decoder transforms/rotation remain intact. */
object AspectTransform {
    fun undoCrop(input: FloatArray, sourceAspect: Float, layoutAspect: Float, output: FloatArray) {
        val sx=if(sourceAspect>layoutAspect) layoutAspect/sourceAspect else 1f
        val sy=if(sourceAspect>layoutAspect) 1f else sourceAspect/layoutAspect
        if(!sx.isFinite() || !sy.isFinite() || sx<=0 || sy<=0) { input.copyInto(output); return }
        val tx=(1f-1f/sx)/2f
        val ty=(1f-1f/sy)/2f
        for(row in 0..3) {
            output[row]=input[row]/sx
            output[4+row]=input[4+row]/sy
            output[8+row]=input[8+row]
            output[12+row]=input[12+row]+input[row]*tx+input[4+row]*ty
        }
    }
}

/** The default path remains stock WebRTC; FSR allocates its passes only after an explicit opt-in. */
class AspectVideoDrawer(@Volatile var stretch: Boolean,
    private val fsrFactory: (() -> FsrUpscaler)? = null,
    private val delegate: RendererCommon.GlDrawer? = null,
    private val treatmentFactory: (() -> ImageTreatmentPipeline)? = null,
    private val onTreatmentFailure: (String) -> Unit = {},
    private val onScaleFailure: ((FsrMode, String) -> Unit)? = null,
    private val onFsrFailure: (String) -> Unit = {}) : RendererCommon.GlDrawer {
    internal val motionTextures = MotionTextureExchange()
    @Volatile var sourceAspect = 16f/9
    @Volatile var layoutAspect = 16f/9
    @Volatile var sourceWidth=1920
    @Volatile var sourceHeight=1080
    @Volatile var economyFinish=false
    @Volatile var automaticFilter=0
    @Volatile var sharpness=0
    @Volatile var saturation=100
    @Volatile var brightness=0
    @Volatile var contrast=100
    @Volatile var fsrEnabled=false
    @Volatile var fsrMode=FsrMode.FSR1
    @Volatile var fsrSharpness=50
    @Volatile var fsrDetailLevel=0
    @Volatile var fsrDetailStrength=50
    @Volatile var motionTemporalAllowed=true
    @Volatile var temporalUpscale=false
    @Volatile var treatment=ImageTreatmentSettings()
    @Volatile var toneDetail=false
    // Publish a complete Lab selection to EGL. A late draw only updates its own selection.
    private class LabSelection(val options: ImageLabSettings, val level: Int, val comparison: Int, val residual: Int = 0) {
        @Volatile var applied: ImageLabPipeline.Applied? = null
        @Volatile var appliedResidual = 0
    }
    @Volatile private var labSelection = LabSelection(ImageLabSettings(), 0, 0)
    val imageLab get() = labSelection.options
    val imageLabLevel get() = labSelection.level
    val globalImageComparison get() = labSelection.comparison
    internal fun effectiveResidual(): Int {
        if (awaitingImageDraw) return 0
        val selection = labSelection
        if (!fsrEnabled) return selection.appliedResidual
        return when (fsrStage()) {
            FsrUpscaler.Stage.RCAS, FsrUpscaler.Stage.EASU_RCAS ->
                if (scaleConfig?.residual == selection.residual) selection.residual else 0
            else -> 0
        }
    }
    internal fun configureLab(options: ImageLabSettings, level: Int, comparison: Int, residual: Int = 0) {
        val last = labSelection
        if (last.options != options || last.level != level || last.comparison != comparison || last.residual != residual)
            labSelection = LabSelection(options, level, comparison, residual)
    }
    internal fun effectiveLab(): ImageLabPipeline.Applied? {
        val selection = labSelection
        return if (selection.level == 0 || !selection.options.hasImageEffects) ImageLabPipeline.Applied.OFF
            else selection.applied
    }
    @Volatile var onDraw: (() -> Unit)?=null
    @Volatile internal var imagePerformance: ImagePerformance? = null
    private val gpuTimer = ImageGpuTimer()
    private var drawStartNs = 0L
    private var drawEndNs = 0L

    // Called on the same EGL thread, just after WebRTC returns from swapBuffers.
    internal fun submitted(nowNs: Long) {
        val recorder = imagePerformance ?: return
        val targetBytes = tvScale.bytes + (pipeline?.estimatedTargetBytes() ?: 0L) + ((fsr as? Fsr1Drawer)?.estimatedTargetBytes() ?: 0L)
        recorder.submitted(nowNs, drawStartNs, drawEndNs, targetBytes, gpuTimer.state)
        drawStartNs = 0
        drawEndNs = 0
    }

    @Volatile internal var onShaderPreparation: ImageShaderPreparation.Observer? = null
    @Volatile private var pipeline: ImageTreatmentPipeline?=null
    // On original video keep only reusable programs, never a previous frame.
    // The UI only posts the pressure flag. GL objects belong to this EGL thread.
    @Volatile private var idlePipeline: ImageTreatmentPipeline? = null
    @Volatile private var idleFsr: Fsr1Drawer? = null
    @Volatile private var trimRequested = false
    private var memoryPressure = false
    internal val hasImagePrograms get() = pipeline != null || idlePipeline != null || fsr != null || idleFsr != null
    internal fun onMemoryPressure() { trimRequested = true }

    private fun releaseIdle() {
        val engine = idlePipeline
        val scaler = idleFsr
        idlePipeline = null
        idleFsr = null
        try { engine?.release() } finally { scaler?.release() }
    }

    private fun trimPrograms() {
        trimRequested = false
        memoryPressure = true
        releaseIdle()
        pipeline?.trimPrograms()
    }
    // EGL-only snapshots. The settings are immutable, while texture IDs, geometry,
    // scene exposure and the Lab's applied result are still evaluated on each draw.
    private class TreatmentConfig(val image: ImageTreatmentSettings, val detail: Boolean,
        val sharpness: Int, val saturation: Int, val brightness: Int, val contrast: Int,
        val automatic: Int, val economy: Boolean, val level: Int, val strength: Int,
        val motion: Boolean, val resolve: Boolean, val lab: LabSelection)
    private var appliedConfig: TreatmentConfig? = null
    private var treatmentOptions=org.webrtc.TreatmentOptions.OFF
    private class ScaleConfig(val image: ImageTreatmentSettings, val width: Int, val height: Int, val sharpness: Int,
                              val saturation: Int, val brightness: Int, val contrast: Int, val automatic: Int, val residual: Int)
    @Volatile private var scaleConfig: ScaleConfig? = null
    private var treatmentFailureReported=false
    @Volatile var onFsrDraw: (() -> Unit)?=null
    @Volatile private var fsr: FsrUpscaler?=null
    private var drawerMode=FsrMode.OFF
    private val plain = TextureDrawers(::GlRectDrawer)
    private val adjusted = TextureDrawers(::ImageAdjustmentDrawer)
    private var failureReported=false
    private fun checkFailure() {
        if(!failureReported) fsr?.failureReason()?.let {
            failureReported=true
            if(onScaleFailure!=null) onScaleFailure.invoke(drawerMode,it) else onFsrFailure(it)
        }
    }
    // Capture the ticket before drawing. An in-flight frame cannot acknowledge a later edit.
    private class DrawTicket(val onComplete: () -> Unit) {
        @Volatile var complete = false
    }
    @Volatile private var ticket: DrawTicket? = null
    internal fun onNextImageDraw(notify: () -> Unit) { ticket = DrawTicket(notify) }
    internal val awaitingImageDraw get() = ticket?.complete == false
    internal fun fsrStage() = when {
        !fsrEnabled -> FsrUpscaler.Stage.OFF
        awaitingImageDraw -> FsrUpscaler.Stage.PENDING
        else -> fsr?.stage() ?: FsrUpscaler.Stage.PENDING
    }

    fun isFsrBypassed(): Boolean = fsr?.isBypassed()==true
    fun treatmentDiagnostics(): String {
        val engine = pipeline ?: return "Treatment: off"
        val programs = engine.programDiagnostics()
        return if (programs.isEmpty()) engine.diagnostics() else engine.diagnostics() + "\n" + programs
    }
    fun effectiveNeural(): Int = pipeline?.effectiveNeural() ?: 0
    fun effectiveTemporal(): Int = pipeline?.effectiveTemporal() ?: 0
    fun fsrDiagnostics(): String = if(!fsrEnabled) UiText.text("AMD FSR 1.0.2: desligado")
        else fsr?.diagnostics() ?: UiText.text("AMD FSR 1.0.2: solicitado; aguardando vídeo")
    private fun upscaler(width: Int,height: Int): FsrUpscaler? {
        val mode=if(fsrEnabled) fsrMode else FsrMode.OFF
        if(drawerMode!=mode) {
            val previous = fsr
            fsr = null
            if (!memoryPressure && mode == FsrMode.OFF && previous is Fsr1Drawer && previous.failureReason() == null) {
                previous.showOriginal()
                idleFsr = previous
            } else {
                previous?.release()
            }
            scaleConfig=null;drawerMode=mode;failureReported=false
        }
        if(mode==FsrMode.OFF) return null
        if (fsr == null) {
            fsr = idleFsr ?: fsrFactory?.invoke()?.also { (it as? Fsr1Drawer)?.setGpuTimer(gpuTimer) }
            idleFsr = null
        }
        val scaler = fsr ?: return null
        val image = treatment
        val w = if (stretch) sourceWidth else width
        val h = if (stretch) sourceHeight else height
        val sharp = fsrSharpness
        val sat = saturation
        val bright = brightness
        val colorContrast = contrast
        val automatic = automaticFilter
        val residual = labSelection.residual
        val last = scaleConfig
        if (last != null && last.image == image && last.width == w && last.height == h &&
            last.sharpness == sharp && last.saturation == sat && last.brightness == bright &&
            last.contrast == colorContrast && last.automatic == automatic && last.residual == residual) return scaler

        scaler.configure(w, h, sharp, sat)
        // The selected SDR curve already owns contrast when combined with an upscaler.
        scaler.setProfileContrast(!image.toneActive && image.sharpening == ImageSharpening.RCAS_LUMA)
        scaler.setAutomaticFilter(automatic)
        scaler.setLabResidual(residual)
        scaler.setSimpleSharpness(image.simpleSharpness)
        scaler.setColorAdjustments(bright, colorContrast)
        scaler.setTreatmentFinishing(image.sharpening.ordinal, image.deband > 0)
        scaleConfig = ScaleConfig(image, w, h, sharp, sat, bright, colorContrast, automatic, residual)
        return scaler
    }
    private fun enhanced(kind: ImageTreatmentPipeline.Input,texture: Int,textures: IntArray?,matrix: FloatArray,
        fw: Int,fh: Int,x: Int,y: Int,w: Int,h: Int,upscaler: FsrUpscaler?, interpolated: Boolean = false): Boolean {
        val selection = labSelection
        val imageLab = selection.options
        val imageLabLevel = selection.level
        val globalImageComparison = selection.comparison
        val value=treatment
        val restoreDetail=upscaler!=null && fsrDetailLevel>0 && fsrDetailStrength>0
        val hasTreatment = value.toneActive || value.spatial || value.temporal > 0 || value.neural > 0 ||
            (sharpness > 0 && value.sharpening != ImageSharpening.LEGACY)
        val resolve = temporalUpscale && motionTemporalAllowed && globalImageComparison==0 &&
            value.temporal==0 && value.neural==0 && !value.spatial && !imageLab.neural &&
            (value.toneActive && imageLab.hasImageEffects || upscaler!=null && !value.toneActive)
        if(!resolve && !hasTreatment && !restoreDetail && globalImageComparison==0 && (!imageLab.hasImageEffects || imageLabLevel==0)) {
            val previous = pipeline ?: return false
            pipeline=null
            appliedConfig=null
            if (!memoryPressure && previous.failureReason() == null) {
                previous.showOriginal()
                idlePipeline = previous
            } else {
                previous.release()
            }
            return false
        }
        val engine = pipeline ?: (idlePipeline ?: treatmentFactory?.invoke())?.also {
            idlePipeline = null
            it.setGpuTimer(gpuTimer)
            if (memoryPressure) it.trimPrograms()
            pipeline = it
        } ?: return false
        engine.setUhdSource(tvScale.renderingUhd && !memoryPressure)
        applyConfig(engine, value, selection, resolve)
        val drawn=engine.draw(kind,texture,textures,matrix,fw,fh,if(stretch) sourceWidth else fw,
            if(stretch) sourceHeight else fh,x,y,w,h,upscaler,interpolated)
        val applied = if (drawn) engine.effectiveLab() else ImageLabPipeline.Applied.OFF
        if (selection.applied !== applied) selection.applied = applied
        if (!fsrEnabled && drawn && selection.appliedResidual != selection.residual)
            selection.appliedResidual = selection.residual
        if(drawn && engine.didScaleThisFrame()) onFsrDraw?.invoke()
        if(!treatmentFailureReported) engine.failureReason()?.let { treatmentFailureReported=true;onTreatmentFailure(it) }
        checkFailure()
        return drawn
    }
    private fun applyConfig(engine: ImageTreatmentPipeline, image: ImageTreatmentSettings, lab: LabSelection, resolve: Boolean) {
        val detail = toneDetail && image.toneActive
        val sharp = sharpness
        val sat = saturation
        val bright = brightness
        val colorContrast = contrast
        val automatic = automaticFilter
        val economy = economyFinish
        val level = fsrDetailLevel
        val strength = fsrDetailStrength
        val motion = motionTemporalAllowed
        val last = appliedConfig
        val changed = last == null || last.image != image || last.detail != detail
        if (!changed && last != null && last.lab === lab && last.resolve == resolve &&
            last.sharpness == sharp && last.saturation == sat && last.brightness == bright &&
            last.contrast == colorContrast && last.automatic == automatic && last.economy == economy &&
            last.level == level && last.strength == strength && last.motion == motion) return

        // Keep the same GL options object for intensity-independent edits. The
        // pipeline uses its identity to invalidate temporal history and exposure.
        if (changed) treatmentOptions = image.glOptions(detail)
        engine.configure(treatmentOptions, sharp, sat, bright, colorContrast, image.simpleSharpness)
        engine.configureAutomaticFilter(automatic, economy)
        engine.configureLabResidual(if (fsrEnabled) 0 else lab.residual)
        engine.configureFsrDetails(level, strength)
        engine.configureMotionHistory(motion)
        engine.configureTemporalResolve(resolve)
        if (last?.lab !== lab) {
            val options = lab.options
            engine.configureComparison(lab.comparison)
            engine.configureLab(options.hasImageEffects, options.restoration, options.protection.ordinal,
                options.supersampling.scale, options.comparison.ordinal, lab.level, options.neural)
        }
        appliedConfig = TreatmentConfig(image, detail, sharp, sat, bright, colorContrast, automatic,
            economy, level, strength, motion, resolve, lab)
    }
    private fun drawer(width: Int,height: Int,rgb: Boolean = false): RendererCommon.GlDrawer {
        val appliedSharpness = treatment.simpleSharpness.takeIf { it > 0 } ?: sharpness
        if(appliedSharpness==0 && saturation==100 && brightness==0 && contrast==100) return delegate ?: plain.get(rgb)
        return adjusted.get(rgb).also {
            it.setAutomaticFilter(automaticFilter)
            it.configure(appliedSharpness,saturation,if(stretch) sourceWidth else width,if(stretch) sourceHeight else height,brightness,contrast)
        }
    }
    private val transformed=FloatArray(16)
    private fun matrix(input: FloatArray): FloatArray {
        if(!stretch) return input
        AspectTransform.undoCrop(input,sourceAspect,layoutAspect,transformed)
        return transformed
    }
    private inline fun observeShaders(draw: () -> Unit) {
        val edit = ticket
        if (trimRequested) trimPrograms()
        val observer = onShaderPreparation
        val recorder = imagePerformance
        if (recorder != null) {
            drawStartNs = SystemClock.elapsedRealtimeNanos()
            recorder.latency?.drawing(drawStartNs)
            gpuTimer.start(drawStartNs, recorder)
        }
        try {
            if (observer == null) draw() else {
                val previous = ImageShaderPreparation.swap(observer)
                try { draw() } finally { ImageShaderPreparation.swap(previous) }
            }
        } finally {
            if (recorder != null) {
                gpuTimer.end()
                drawEndNs = SystemClock.elapsedRealtimeNanos()
            }
        }
        if (edit != null && !edit.complete && edit === ticket) {
            edit.complete = true
            edit.onComplete()
        }
    }

    internal val tvScale = TvScalePass()

    private fun render(kind: ImageTreatmentPipeline.Input, texture: Int, textures: IntArray?, texMatrix: FloatArray,
                       fw: Int, fh: Int, x: Int, y: Int, width: Int, height: Int, interpolated: Boolean = false) = observeShaders {
        val m = matrix(texMatrix)
        val scaler = upscaler(fw,fh)
        val staged = tvScale.begin(fw,fh,x,y,width,height)
        try {
            renderSource(kind,texture,textures,m,fw,fh,x,y,if (staged) fw else width,
                if (staged) fh else height,scaler,interpolated)
        } finally {
            if (staged) tvScale.restore()
        }
        if (staged) gpuTimer.stage(if (height == 2160) ImageGpuTimer.Stage.TV_SCALE
            else ImageGpuTimer.Stage.TV_SCALE_1440)
        if (staged && !tvScale.present(width,height)) {
            // A failed output shader must not lose the current video frame.
            plainDraw(kind,texture,textures,m,fw,fh,x,y,width,height)
        }
        onDraw?.invoke()
    }

    private fun renderSource(kind: ImageTreatmentPipeline.Input, texture: Int, textures: IntArray?, m: FloatArray,
                             fw: Int, fh: Int, x: Int, y: Int, w: Int, h: Int, f: FsrUpscaler?, interpolated: Boolean) {
        if (enhanced(kind,texture,textures,m,fw,fh,x,y,w,h,f,interpolated)) return
        if (f != null && when (kind) {
            ImageTreatmentPipeline.Input.OES -> f.drawOes(texture,m,fw,fh,x,y,w,h)
            ImageTreatmentPipeline.Input.RGB -> f.drawRgb(texture,m,fw,fh,x,y,w,h)
            ImageTreatmentPipeline.Input.YUV -> f.drawYuv(checkNotNull(textures),m,fw,fh,x,y,w,h)
        }) {
            onFsrDraw?.invoke()
            return
        }
        checkFailure()
        plainDraw(kind,texture,textures,m,fw,fh,x,y,w,h)
    }

    private fun plainDraw(kind: ImageTreatmentPipeline.Input, texture: Int, textures: IntArray?, m: FloatArray,
                          fw: Int, fh: Int, x: Int, y: Int, w: Int, h: Int) {
        val output = drawer(fw,fh,rgb = kind == ImageTreatmentPipeline.Input.RGB)
        when (kind) {
            ImageTreatmentPipeline.Input.OES -> output.drawOes(texture,m,fw,fh,x,y,w,h)
            ImageTreatmentPipeline.Input.RGB -> output.drawRgb(texture,m,fw,fh,x,y,w,h)
            ImageTreatmentPipeline.Input.YUV -> output.drawYuv(checkNotNull(textures),m,fw,fh,x,y,w,h)
        }
    }

    override fun drawOes(texture: Int, texMatrix: FloatArray, frameWidth: Int, frameHeight: Int,
                         x: Int, y: Int, width: Int, height: Int) =
        render(ImageTreatmentPipeline.Input.OES,texture,null,texMatrix,frameWidth,frameHeight,x,y,width,height)

    override fun drawRgb(texture: Int, texMatrix: FloatArray, frameWidth: Int, frameHeight: Int,
                         x: Int, y: Int, width: Int, height: Int) = motionTextures.draw(texture) { interpolated ->
        render(ImageTreatmentPipeline.Input.RGB,texture,null,texMatrix,frameWidth,frameHeight,x,y,width,height,interpolated)
    }

    override fun drawYuv(textures: IntArray, texMatrix: FloatArray, frameWidth: Int, frameHeight: Int,
                         x: Int, y: Int, width: Int, height: Int) =
        render(ImageTreatmentPipeline.Input.YUV,0,textures,texMatrix,frameWidth,frameHeight,x,y,width,height)

    override fun release() {
        ticket = null
        tvScale.release()
        gpuTimer.release()
        imagePerformance = null
        scaleConfig = null
        labSelection.applied = null
        appliedConfig = null
        val engine = pipeline
        val scaler = fsr
        pipeline = null
        fsr = null
        try {
            try { engine?.release() } finally { scaler?.release() }
        } finally {
            try { releaseIdle() } finally {
                try { adjusted.release() } finally { plain.release();delegate?.release() }
            }
        }
    }
}
