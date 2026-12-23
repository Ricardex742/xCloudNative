package com.xcloud.tclnative.settings

import com.xcloud.tclnative.i18n.FeatureStatus
import com.xcloud.tclnative.i18n.UiText
import org.webrtc.TreatmentOptions

enum class ImageSharpening(private val text: String) {
    LEGACY("Padrão"), RCAS_LUMA("RCAS adaptativo — luminância"), USM_LUMA("USM — luminância");
    val label: String get() = UiText.text(text)
}

enum class PresentationPacing(private val text: String) {
    OFF("Desativado"), SMOOTH("Suave");
    val label: String get() = if (this == SMOOTH) FeatureStatus.REVIEW.label(UiText.text(text)) else UiText.text(text)
}

/** Display-referred SDR rendering only. Never advertises an HDR surface or changes the stream. */
enum class SdrTone(val shaderId: Int) {
    OFF(0), HDR(TreatmentOptions.TONE_HDR),
    CINEMA_BRIGHT(TreatmentOptions.TONE_CINEMA_BRIGHT),
    CINEMA_DARK(TreatmentOptions.TONE_CINEMA_DARK);

    companion object {
        // The legacy cinema preset lifted shadows. Keep that behavior on upgrade.
        fun fromStored(name: String?) = if (name == "CINEMA") CINEMA_BRIGHT
            else entries.firstOrNull { it.name == name } ?: OFF
    }
}

/** Opt-in stages; saved values are never rewritten by the per-session performance guard. */
data class ImageTreatmentSettings(
    val sharpening: ImageSharpening = ImageSharpening.LEGACY,
    val deband: Int = 0,
    val cleanup: Int = 0,
    val chroma: Int = 0,
    val antialias: Int = 0,
    val temporal: Int = 0,
    val neural: Int = 0,
    val autoProtect: Boolean = true,
    val simpleSharpness: Int = 0,
    val tone: SdrTone = SdrTone.OFF,
    val toneIntensity: Int = 75
) {
    val hasAdditionalFilters get() = spatial || temporal > 0 || neural > 0
    fun withoutAdditionalFilters() = if (hasAdditionalFilters)
        copy(deband=0, cleanup=0, chroma=0, antialias=0, temporal=0, neural=0) else this
    val toneActive get() = tone != SdrTone.OFF && toneIntensity > 0
    val active: Boolean get() = sharpening != ImageSharpening.LEGACY || spatial || temporal > 0 || neural > 0 || toneActive
    val spatial: Boolean get() = deband > 0 || cleanup > 0 || chroma > 0 || antialias > 0
    fun bounded() = copy(deband=deband.coerceIn(0,100),cleanup=cleanup.coerceIn(0,100),
        chroma=chroma.coerceIn(0,100),antialias=antialias.coerceIn(0,100),
        temporal=temporal.coerceIn(0,50),neural=neural.coerceIn(0,100),
        simpleSharpness=simpleSharpness.coerceIn(0,100),toneIntensity=toneIntensity.coerceIn(0,100))
    fun glOptions(toneDetail: Boolean = true) = bounded().let { TreatmentOptions(it.sharpening.ordinal,it.deband,it.cleanup,
        it.chroma,it.antialias,it.temporal,it.neural,it.tone.shaderId,it.toneIntensity,toneDetail) }
}
