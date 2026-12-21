package com.xcloud.tclnative.renderer

import android.os.PowerManager
import com.xcloud.tclnative.i18n.UiText
import com.xcloud.tclnative.settings.ExperimentalFrameGeneration
import com.xcloud.tclnative.settings.ImageComparison
import com.xcloud.tclnative.settings.ImageLabSettings
import java.util.Locale

enum class FrameGenerationPhase(private val source: String) {
    OFF("Desativada"), WAITING("Aguardando conteúdo estável a 30 FPS"),
    WAITING_60("Aguardando quadros distintos para interpolar"), ACTIVE("Ativa"), ORIGINAL("Imagem original"),
    WAITING_DISPLAY("Aguardando taxa de atualização compatível"),
    UNSUPPORTED("Indisponível neste aparelho ou modo"), NEXT_SESSION("Aplica na próxima partida"),
    POWER_SAVE("Pausada pela economia de energia"), THERMAL("Pausada por limite térmico do Android"),
    MEMORY("Suspensa por pouca memória até a próxima partida"),
    PROTECTED("Suspensa pela proteção de desempenho"), LATE("Quadros gerados fora do prazo"),
    UNAVAILABLE("Quadro intermediário indisponível"), ERROR("Falha no processamento"), COMPARISON("Suspensa durante a comparação");
    val label get()=UiText.text(source)
}

/**
 * Shared by track attachment and the status shown before a sink exists.
 * A null result allows attachment. Temporary power and display limits are
 * evaluated separately by GenerationTarget so the sink can resume in place.
 */
internal fun generationBlocker(
    lab: ImageLabSettings,
    comparison: ImageComparison,
    presentationFps: Int,
    direct: Boolean,
    compatibility: Boolean,
    constrainedMemory: Boolean,
    memoryPressure: Boolean,
    glesVersion: Int
): FrameGenerationPhase? {
    val mode = lab.frameGeneration
    return when {
        mode == ExperimentalFrameGeneration.OFF -> FrameGenerationPhase.OFF
        direct || compatibility -> FrameGenerationPhase.UNSUPPORTED
        memoryPressure -> FrameGenerationPhase.MEMORY
        constrainedMemory || glesVersion < 0x30000 || presentationFps == 30 -> FrameGenerationPhase.UNSUPPORTED
        mode.sourceFps == 60 && presentationFps != 0 && !mode.detectsSource -> FrameGenerationPhase.UNSUPPORTED
        lab.effectiveComparison(comparison) != ImageComparison.PROCESSED -> FrameGenerationPhase.COMPARISON
        else -> null
    }
}

/** Only an active display rate can authorize synthesis. The requested mode is just a hint. */
internal data class GenerationTarget(val fps: Int, val pause: FrameGenerationPhase? = null) {
    companion object {
        fun effectiveHz(appHz: Float, panelHz: Float): Float? {
            if (!appHz.isFinite() || appHz <= 0 || !panelHz.isFinite() || panelHz <= 0) return null
            return minOf(appHz, panelHz)
        }

        fun select(mode: ExperimentalFrameGeneration, hz: Float?, windowReady: Boolean,
                   powerSave: Boolean, thermalStatus: Int?, thermalProtection: Boolean = true, fpsLimit: Int = 120): GenerationTarget {
            // Only the app's early intervention is optional. Never request extra
            // frames under critical pressure, even if the user turned it off.
            val adaptive = mode.displayAdaptive
            val target = minOf(mode.targetFps(hz ?: 0f), fpsLimit)
            val pause = when {
                !windowReady -> FrameGenerationPhase.WAITING_DISPLAY
                powerSave -> FrameGenerationPhase.POWER_SAVE
                thermalStatus != null && thermalStatus >= PowerManager.THERMAL_STATUS_CRITICAL ->
                    FrameGenerationPhase.THERMAL
                thermalProtection && thermalStatus != null && thermalStatus >= PowerManager.THERMAL_STATUS_SEVERE ->
                    FrameGenerationPhase.THERMAL
                thermalProtection && !adaptive && thermalStatus == PowerManager.THERMAL_STATUS_MODERATE ->
                    FrameGenerationPhase.THERMAL
                hz == null || hz < 59f || (!mode.detectsSource && target <= mode.sourceFps) -> FrameGenerationPhase.WAITING_DISPLAY
                // Halve only the extra slots at moderate pressure. Keep the display request
                // and all real frames so generation can recover without restarting playback.
                thermalProtection && adaptive && thermalStatus == PowerManager.THERMAL_STATUS_MODERATE ->
                    return GenerationTarget(mode.sourceFps + (target - mode.sourceFps + 1) / 2)
                else -> return GenerationTarget(target)
            }
            return GenerationTarget(mode.sourceFps, pause)
        }
    }
}

/** Driven by the existing thermal samples on the UI thread, without polling per frame. */
internal class MotionThermalBudget {
    // The FPS cap follows the current sample, even while the lighter search is cooling down.
    @Volatile var moderate = false
        private set
    private var since = -1L
    private var lastReading = -1L
    private var limited = false

    private fun select(value: Boolean): Boolean {
        since = -1L
        limited = value
        return value
    }

    fun observe(status: Int?, protection: Boolean, nowMs: Long): Boolean {
        // Background time without samples cannot prove either sustained
        // light pressure or cooling. Match the display ramp's sample window.
        if (lastReading >= 0 && nowMs - lastReading !in 0L..5_000L) since = -1L
        lastReading = nowMs
        // Android before API 29 supplies no reading. Moderate pressure already
        // changes the target, so apply the lighter search immediately as well.
        if (protection && status != null && status >= PowerManager.THERMAL_STATUS_MODERATE) {
            moderate = true
            return select(true)
        }
        moderate = false
        val warm = when {
            !protection || status == null -> return select(false)
            status >= PowerManager.THERMAL_STATUS_LIGHT -> true
            else -> false
        }
        if (warm == limited) return select(limited)
        if (since < 0 || nowMs < since) since = nowMs
        // Ignore a transient light warning and require sustained cooling.
        val delayMs = if (warm) 3_000L else 12_000L
        return if (nowMs - since >= delayMs) select(warm) else limited
    }
}

/** Rates describe our renderer pipeline, never the game's or the physical display's FPS. */
data class FrameGenerationSnapshot(val phase: FrameGenerationPhase,val generated: Long=0,
    val submittedPerSecond: Double?=null,val drawsPerSecond: Double?=null,val generatedPerSecond: Double?=null) {
    fun text(targetFps: Int? = null, thermalLimit: Boolean = false): String {
        val status = UiText.text("Geração: {0} | gerados {1} | enviados/s {2} | desenhos/s {3}",
            UiText.nested(phase.label), UiText.nested(generated), UiText.nested(rate(submittedPerSecond)), UiText.nested(rate(drawsPerSecond)))
        if (targetFps == null) return status
        val target = if (thermalLimit) UiText.text("Meta de {0} FPS por limite térmico", UiText.nested(targetFps))
            else UiText.text("Meta de {0} FPS", UiText.nested(targetFps))
        return UiText.join(status, " | ", target)
    }
    private fun rate(value: Double?)=value?.let { String.format(Locale.US,"%.1f",it) } ?: "n/d"
}
