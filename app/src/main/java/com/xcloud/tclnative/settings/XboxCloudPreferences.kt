package com.xcloud.tclnative.settings

import android.content.Context

internal class XboxCloudPreferences(context: Context) {
    private val prefs = context.getSharedPreferences("xbox_cloud_presentation", Context.MODE_PRIVATE)

    var navigationSounds: Boolean
        get() = prefs.getBoolean("navigation_sounds", true)
        set(value) { prefs.edit().putBoolean("navigation_sounds", value).apply() }

    var streamingStatistics: Boolean
        get() = prefs.getBoolean("streaming_statistics", false)
        set(value) { prefs.edit().putBoolean("streaming_statistics", value).apply() }

    var highContrast: Boolean
        get() = prefs.getBoolean("high_contrast", false)
        set(value) { prefs.edit().putBoolean("high_contrast", value).apply() }
}
