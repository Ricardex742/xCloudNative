package com.xcloud.tclnative.settings

/** Independent opt-in; no vendor runtime or game-engine data is implied. */
enum class HudProtection { OFF, AUTO, CORNERS }
enum class ImageSupersampling(val scale: Float) { OFF(1f), X125(1.25f), X150(1.5f), X200(2f) }
enum class GenerationDestination(val fps: Int) { DISPLAY(120), FPS_60(60), FPS_90(90), FPS_120(120) }
enum class GenerationMultiplier { AUTO, X150, X200 }
enum class ExperimentalFrameGeneration(val sourceFps: Int) {
    OFF(0), AUTO_30_TO_60(30), TRIAL_30_TO_60_NO_SUSPENSION(30), TRIAL_60_TO_120(60),
    AUTO_60_TO_DISPLAY(60), AUTO(60), CUSTOM_AUTO(60);

    val detectsSource get() = this == AUTO || this == CUSTOM_AUTO
    val displayAdaptive get() = detectsSource || this == AUTO_60_TO_DISPLAY
    val custom get() = this != OFF && this != AUTO

    val suspendOnPerformance get() = this != TRIAL_30_TO_60_NO_SUSPENSION && this != AUTO_60_TO_DISPLAY

    /** One intermediate per pair at most. A display request alone never authorizes synthesis. */
    fun targetFps(activeHz: Float): Int = when {
        sourceFps != 60 -> sourceFps * 2
        !activeHz.isFinite() || activeHz <= 60f -> 60
        this == TRIAL_60_TO_120 -> if (activeHz >= 119f) 120 else 60
        else -> kotlin.math.round(activeHz).toInt().coerceIn(60, 120)
    }
}
data class ImageLabSettings(val enabled: Boolean=false,val restoration: Int=35,
    val protection: HudProtection=HudProtection.AUTO,val supersampling: ImageSupersampling=ImageSupersampling.OFF,
    val frameGeneration: ExperimentalFrameGeneration=ExperimentalFrameGeneration.OFF,
    val comparison: ImageComparison=ImageComparison.PROCESSED,val neural: Boolean=false,
    val autoToneLab: Boolean=true,
    val generationThermalProtection: Boolean=true,
    val autoLab: Boolean = !enabled,
    val generationPerformanceProtection: Boolean=true,
    val destination: GenerationDestination=GenerationDestination.DISPLAY,
    val multiplier: GenerationMultiplier=GenerationMultiplier.AUTO,
    val customSource: ExperimentalFrameGeneration=if (frameGeneration.custom) frameGeneration else ExperimentalFrameGeneration.CUSTOM_AUTO) {
    // Automatic always uses safe defaults. Custom preferences survive a trip through Auto or Off.
    val thermalProtection get() = !frameGeneration.custom || generationThermalProtection
    val performanceProtection get() = !frameGeneration.custom || generationPerformanceProtection
    val effectiveMultiplier get() = if (frameGeneration.custom) multiplier else GenerationMultiplier.AUTO
    val fpsLimit get() = if (!frameGeneration.custom) 120 else minOf(destination.fps,
        if (multiplier == GenerationMultiplier.X150) 90 else 120)
    fun selectGeneration(mode: ExperimentalFrameGeneration) = copy(frameGeneration=mode,
        customSource=if (mode.custom) mode else customSource)

    // Explicit global selection wins. Only an enabled lab can supply the legacy value.
    internal fun effectiveComparison(global: ImageComparison) =
        if (enabled && global == ImageComparison.PROCESSED) comparison else global

    val hasImageEffects get()=enabled && (restoration>0 || supersampling!=ImageSupersampling.OFF)
    fun bounded()=copy(restoration=restoration.coerceIn(0,100))
    fun forDevice(constrainedMemory: Boolean)=if(!constrainedMemory) bounded() else bounded().copy(
        restoration=restoration.coerceIn(0,25),neural=false,supersampling=ImageSupersampling.OFF,
        frameGeneration=ExperimentalFrameGeneration.OFF)
}
