package com.xcloud.tclnative.settings

import android.content.Context
import java.security.MessageDigest

/** The screen format is a service default. Per-title format overrides still belong to SessionOptions. */
internal fun isImageKey(key: String) = when (key) {
    "contrast", "sharpness", "brightness", "saturation", "native_upscaling" -> true
    else -> key.startsWith("image_") || key.startsWith("fsr_") || key.startsWith("reconstruction_")
}

internal abstract class ScopedImageSettings(
    context: Context, private val global: PlaybackSettingsStore, name: String,
    private val includeAspect: Boolean
) : PlaybackSettingsEditor {
    protected val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
    private val image by lazy { PlaybackSettingsStore(context, preferenceName = name) }
    open val enabled get() = prefs.contains("fsr_mode")

    protected fun seed() = image.seedImage(global, includeAspect)
    fun applyTo(base: PlaybackSettings) = if (enabled) base.withImage(image.read()) else base
    override fun read() = applyTo(global.read())

    override fun update(base: PlaybackSettings, edited: PlaybackSettings): PlaybackSettings {
        if (!enabled) return global.update(base, edited)
        // Both stores diff against the editor's snapshot so stale dialogs cannot overwrite unrelated changes.
        val shared = edited.withImage(base)
        if (shared != base) global.update(base, shared)
        val local = base.withImage(edited)
        if (local != base) image.update(base, local)
        return read()
    }

    private fun PlaybackSettings.withImage(source: PlaybackSettings) = copy(
        aspect = if (includeAspect) source.aspect else aspect,
        fsr = source.fsr, fsrOutput = source.fsrOutput, fsrSharpness = source.fsrSharpness,
        nativeUpscaling = source.nativeUpscaling, sharpness = source.sharpness,
        saturation = source.saturation, brightness = source.brightness, contrast = source.contrast,
        imageTreatment = source.imageTreatment, neutralOriginal = source.neutralOriginal,
        savedFsrIntensity = source.savedFsrIntensity,
        autoFilters = source.autoFilters, autoNativeSharpness = source.autoNativeSharpness,
        reconstruction = source.reconstruction, imageComparison = source.imageComparison, imageLab = source.imageLab
    )
}

internal class RemoteImageSettings(context: Context, global: PlaybackSettingsStore) :
    ScopedImageSettings(context, global, FILE, includeAspect = true) {
    companion object { const val FILE = "remote_play_image" }
    // Snapshot the pre-split default on startup, even if the user edits xCloud before playing remotely.
    init { seed() }
    override val enabled get() = true
}

internal class GameImageSettings(context: Context, account: String, title: String, global: PlaybackSettingsStore) :
    ScopedImageSettings(context, global, fileName(account, title), includeAspect = false) {
    companion object {
        fun fileName(account: String, title: String): String {
            val bytes = MessageDigest.getInstance("SHA-256").digest((account + "\u0000" + title.uppercase(java.util.Locale.ROOT)).toByteArray())
            return "game_image_" + bytes.joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
        }
        fun indexName(account: String) = "image_index_" + com.xcloud.tclnative.catalog.GameLibrary.accountKey(account)
    }
    private val titleKey = title
    private val index = context.getSharedPreferences(indexName(account), Context.MODE_PRIVATE)

    fun useGame(value: Boolean) {
        if (value) seed()
        if (!value) prefs.edit().clear().apply()
        if (value) index.edit().putBoolean(titleKey, true).apply() else index.edit().remove(titleKey).apply()
    }
}
