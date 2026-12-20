package com.xcloud.tclnative.diagnostics

import com.xcloud.tclnative.settings.FsrMode
import com.xcloud.tclnative.settings.FsrOutput
import com.xcloud.tclnative.settings.ImageComparison
import com.xcloud.tclnative.settings.ImageProfile
import com.xcloud.tclnative.settings.ImageProfiles
import com.xcloud.tclnative.settings.PlaybackSettings
import org.json.JSONObject

/** Capture the selection before compatibility, comparisons and performance limits are applied. */
data class ImageRequest(val profile: ImageProfile, val intensity: Int, val simpleSharpness: Int,
                        val scaling: FsrMode, val output: FsrOutput, val comparison: ImageComparison) {
    internal fun label() = listOfNotNull(profile.label,
        if (scaling == FsrMode.FSR1 && profile != ImageProfile.FSR) scaling.label else null,
        if (profile.adjustable) "$intensity%" else null,
        if (scaling == FsrMode.FSR1) output.label else null).joinToString(" · ")

    internal fun json() = JSONObject().put("profile",profile.name).put("intensity",intensity)
        .put("simpleSharpness",simpleSharpness).put("scaling",scaling.name)
        .put("output",output.name).put("comparison",comparison.name)

    companion object {
        internal fun from(settings: PlaybackSettings): ImageRequest {
            val profile = ImageProfiles.selected(settings)
            return ImageRequest(profile, ImageProfiles.intensity(settings),
                if (settings.neutralOriginal && profile == ImageProfile.ORIGINAL) 0 else settings.imageTreatment.simpleSharpness,
                settings.fsr, settings.fsrOutput, settings.effectiveImageComparison())
        }

        internal fun read(value: JSONObject?): ImageRequest? {
            if (value == null) return null
            return ImageRequest(ImageProfile.entries.firstOrNull { it.name == value.optString("profile") } ?: return null,
                value.optInt("intensity").coerceIn(0,100), value.optInt("simpleSharpness").coerceIn(0,100),
                FsrMode.entries.firstOrNull { it.name == value.optString("scaling") } ?: return null,
                FsrOutput.entries.firstOrNull { it.name == value.optString("output") } ?: return null,
                ImageComparison.entries.firstOrNull { it.name == value.optString("comparison") } ?: return null)
        }
    }
}

/** If a second edit arrives before a frame is drawn, the first stays unconfirmed. */
data class ImageProfileChange(val ms: Long, val requested: ImageRequest, val applied: ImageFilterSample? = null) {
    internal fun json() = JSONObject().put("ms",ms).put("requested",requested.json())
        .put("applied",applied?.json())

    companion object {
        internal fun read(value: JSONObject): ImageProfileChange? {
            val ms = value.optLong("ms",-1).takeIf { it >= 0 } ?: return null
            val request = ImageRequest.read(value.optJSONObject("requested")) ?: return null
            return ImageProfileChange(ms,request,ImageFilterSample.read(value.optJSONObject("applied")))
        }
    }
}
