package com.xcloud.tclnative.settings

import android.content.Context
import java.security.MessageDigest

/** Only the image pipeline is scoped. Display, audio and transport keep their existing stores. */
internal class GameImageSettings(context: Context, account: String, title: String,
                                 private val global: PlaybackSettingsStore) : PlaybackSettingsEditor {
    private val name = "game_image_" + MessageDigest.getInstance("SHA-256")
        .digest((account + "\u0000" + title.uppercase(java.util.Locale.ROOT)).toByteArray())
        .joinToString("") { "%02x".format(it) }
    private val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
    private val game by lazy { PlaybackSettingsStore(context, preferenceName = name) }
    val enabled get() = prefs.contains("fsr_mode")

    fun useGame(value: Boolean) {
        if (value && !enabled) game.save(global.read())
        if (!value) prefs.edit().clear().apply()
    }

    fun applyTo(base: PlaybackSettings) = if (enabled) base.withImage(game.read()) else base
    override fun read() = applyTo(global.read())
    override fun update(base: PlaybackSettings, edited: PlaybackSettings): PlaybackSettings {
        if (!enabled) return global.update(base, edited)
        global.update(base, edited.withImage(base))
        game.update(base, base.withImage(edited))
        return read()
    }

    private fun PlaybackSettings.withImage(source: PlaybackSettings) = copy(
        fsr = source.fsr, fsrOutput = source.fsrOutput, fsrSharpness = source.fsrSharpness,
        nativeUpscaling = source.nativeUpscaling, sharpness = source.sharpness,
        saturation = source.saturation, brightness = source.brightness, contrast = source.contrast,
        imageTreatment = source.imageTreatment,
        reconstruction = source.reconstruction, imageComparison = source.imageComparison, imageLab = source.imageLab
    )
}
