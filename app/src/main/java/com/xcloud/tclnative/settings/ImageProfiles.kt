package com.xcloud.tclnative.settings

import com.xcloud.tclnative.i18n.UiText

/** Everyday choices describe one processing chain; advanced preferences remain readable as Custom. */
enum class ImageProfile(private val source: String, val tone: SdrTone = SdrTone.OFF) {
    ORIGINAL("Imagem original"), LIGHT("Perfil leve"), FSR("AMD FSR 1.0.2"),
    LINHA_CLARA("Linha Clara"), PULSO_DE_COR("Pulso de Cor"),
    HDR("HDR10+ simulado", SdrTone.HDR),
    CINEMA_BRIGHT("Dolby Vision Bright", SdrTone.CINEMA_BRIGHT),
    CINEMA_DARK("Dolby Vision Dark", SdrTone.CINEMA_DARK),
    CUSTOM("Personalizado");
    val label get()=UiText.text(source)
    val adjustable get() = this != ORIGINAL && this != CUSTOM
}

object ImageProfiles {
    fun label(value: PlaybackSettings): String = selected(value).let { profile ->
        if((profile==ImageProfile.CUSTOM || profile.tone!=SdrTone.OFF) && value.fsr!=FsrMode.OFF) UiText.join(profile.label," • ",value.fsr.label)
        else profile.label
    }

    // While Auto is selected, manual stages remain stored for a reversible switch back.
    private fun activeSettings(value: PlaybackSettings): PlaybackSettings =
        if (value.autoFilters && value.imageTreatment.hasAdditionalFilters)
            value.copy(imageTreatment=value.imageTreatment.withoutAdditionalFilters()) else value

    fun selected(settings: PlaybackSettings): ImageProfile {
        val value = activeSettings(settings)
        if(value.imageTreatment.tone != SdrTone.OFF) return toneProfile(value.imageTreatment.tone)
        if(value.imageLab.hasImageEffects)return ImageProfile.CUSTOM
        val filters=value.imageTreatment
        if(value.fsr.spatialProfile && !filters.active && value.sharpness==0) {
            return if(value.fsr==FsrMode.LINHA_CLARA) ImageProfile.LINHA_CLARA else ImageProfile.PULSO_DE_COR
        }
        if(value.fsr==FsrMode.OFF && value.sharpness==0 && !filters.active) {
            val manual = filters.simpleSharpness > 0 || value.saturation != 100 || value.brightness != 0 || value.contrast != 100
            return if (manual && !value.neutralOriginal) ImageProfile.CUSTOM else ImageProfile.ORIGINAL
        }
        if(value.fsr==FsrMode.OFF && filters.sharpening==ImageSharpening.RCAS_LUMA && !filters.spatial &&
            filters.temporal==0 && filters.neural==0)return ImageProfile.LIGHT
        if(isFsrProfileBase(value) && value.reconstruction.strength==0 && filters.temporal==0)
            return ImageProfile.FSR
        return ImageProfile.CUSTOM
    }

    fun toneProfile(tone: SdrTone): ImageProfile = when (tone) {
        SdrTone.HDR -> ImageProfile.HDR
        SdrTone.CINEMA_BRIGHT -> ImageProfile.CINEMA_BRIGHT
        SdrTone.CINEMA_DARK -> ImageProfile.CINEMA_DARK
        SdrTone.OFF -> ImageProfile.ORIGINAL
    }

    private fun isFsrProfileBase(value: PlaybackSettings): Boolean {
        val filters=value.imageTreatment
        return filters.tone==SdrTone.OFF && value.fsr==FsrMode.FSR1 && value.fsrOutput==FsrOutput.AUTO &&
            value.reconstruction.quality==ReconstructionQuality.AUTO && !filters.spatial && filters.neural==0 &&
            filters.sharpening==ImageSharpening.RCAS_LUMA && !value.imageLab.hasImageEffects
    }
    fun apply(value: PlaybackSettings,profile: ImageProfile): PlaybackSettings {
        if(profile==ImageProfile.CUSTOM)return value
        // Changing a spatial preset should not cancel a separately enabled motion session.
        val lab = value.imageLab
        val motionOnly = if (lab.enabled && lab.frameGeneration != ExperimentalFrameGeneration.OFF)
            lab.copy(restoration = 0, supersampling = ImageSupersampling.OFF, neural = false,
                comparison = ImageComparison.PROCESSED)
        else lab.copy(enabled = false)
        val fsrLevel = if (value.fsr == FsrMode.FSR1) value.fsrSharpness else value.savedFsrIntensity
        val base=value.copy(neutralOriginal = profile == ImageProfile.ORIGINAL, savedFsrIntensity = fsrLevel,
            nativeUpscaling=true,fsr=FsrMode.OFF,fsrOutput=FsrOutput.AUTO,sharpness=0,
            imageTreatment=ImageTreatmentSettings(simpleSharpness=value.imageTreatment.simpleSharpness,
                toneIntensity=value.imageTreatment.toneIntensity),
            reconstruction=ReconstructionSettings(),imageLab=motionOnly,
            imageComparison=ImageComparison.PROCESSED)
        return when(profile) {
            ImageProfile.LIGHT -> base.copy(sharpness=25,imageTreatment=base.imageTreatment.copy(sharpening=ImageSharpening.RCAS_LUMA))
            ImageProfile.FSR -> base.copy(fsr=FsrMode.FSR1,fsrSharpness=fsrLevel,
                imageTreatment=base.imageTreatment.copy(sharpening=ImageSharpening.RCAS_LUMA))
            ImageProfile.LINHA_CLARA -> base.copy(fsr=FsrMode.LINHA_CLARA,fsrSharpness=100)
            ImageProfile.PULSO_DE_COR -> base.copy(fsr=FsrMode.PULSO_DE_COR,fsrSharpness=100)
            ImageProfile.HDR, ImageProfile.CINEMA_BRIGHT, ImageProfile.CINEMA_DARK -> base.copy(
                imageTreatment = base.imageTreatment.copy(tone = profile.tone),
                // Keep manual choices and any explicit frame generation opt-in. Auto tuning is session-only.
                imageLab = value.imageLab.copy(comparison = ImageComparison.PROCESSED))
            else -> base
        }
    }
    fun intensity(value: PlaybackSettings)=when(selected(value)) {
        ImageProfile.HDR, ImageProfile.CINEMA_BRIGHT, ImageProfile.CINEMA_DARK -> value.imageTreatment.toneIntensity
        ImageProfile.LIGHT -> value.sharpness
        ImageProfile.FSR, ImageProfile.LINHA_CLARA, ImageProfile.PULSO_DE_COR -> value.fsrSharpness
        else -> 0
    }
    fun withIntensity(value: PlaybackSettings,amount: Int): PlaybackSettings {
        val level=amount.coerceIn(0,100)
        return when(selected(value)) {
            ImageProfile.HDR, ImageProfile.CINEMA_BRIGHT, ImageProfile.CINEMA_DARK -> value.copy(imageTreatment=value.imageTreatment.copy(toneIntensity=level))
            ImageProfile.LIGHT -> value.copy(sharpness=level)
            ImageProfile.FSR -> value.copy(fsrSharpness=level, savedFsrIntensity=level)
            ImageProfile.LINHA_CLARA, ImageProfile.PULSO_DE_COR -> value.copy(fsrSharpness=level)
            else -> value
        }
    }

    internal fun migrateFsrPreset(value: PlaybackSettings): PlaybackSettings {
        val strength=value.reconstruction.strength
        val filters=value.imageTreatment
        return when {
            strength>0 && isFsrProfileBase(value) && filters.temporal==strength/2 && value.fsrSharpness==strength/2 ->
                value.copy(fsrSharpness=strength,reconstruction=ReconstructionSettings(),imageTreatment=filters.copy(temporal=0))
            // Older builds populated this strength even when the user never opened the detail controls.
            value.reconstruction==ReconstructionSettings(strength=50) && !value.imageLab.enabled &&
                !filters.spatial && filters.temporal==0 && filters.neural==0 -> value.copy(reconstruction=ReconstructionSettings())
            else -> value
        }
    }

    /** Original is a reversible bypass. Keep the stored sliders for the next processed profile. */
    internal fun manualAdjustments(value: PlaybackSettings): PlaybackSettings =
        if (value.neutralOriginal && selected(value) == ImageProfile.ORIGINAL)
            value.copy(saturation = 100, brightness = 0, contrast = 100,
                imageTreatment = value.imageTreatment.copy(simpleSharpness = 0))
        else value

    internal fun forRendering(value: PlaybackSettings, directOutput: Boolean = false): PlaybackSettings =
        render(activeSettings(value), directOutput)

    private fun render(value: PlaybackSettings, directOutput: Boolean): PlaybackSettings = when {
        directOutput -> value.copy(fsr = FsrMode.OFF, sharpness = 0, saturation = 100, brightness = 0, contrast = 100,
            imageTreatment = ImageTreatmentSettings(), reconstruction = ReconstructionSettings(),
            imageLab = ImageLabSettings(), imageComparison = ImageComparison.PROCESSED)
        value.fsrSharpness == 0 && (value.fsr.spatialProfile || selected(value) == ImageProfile.FSR) ->
            value.copy(fsr = FsrMode.OFF, imageTreatment = value.imageTreatment.copy(sharpening = ImageSharpening.LEGACY))
        else -> manualAdjustments(value)
    }
}
