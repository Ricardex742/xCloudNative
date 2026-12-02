package com.xcloud.tclnative.settings

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

internal data class SessionDataSettings(val wifiOnly: Boolean = false, val warningBytes: Long = 0) {
    companion object {
        val warningOptions = listOf(0L, 500_000_000L, 1_000_000_000L, 2_000_000_000L, 5_000_000_000L)
    }
}

internal class SessionDataStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("session_data", Context.MODE_PRIVATE)

    fun read() = SessionDataSettings(prefs.getBoolean("wifi_only", false),
        prefs.getLong("warning_bytes", 0).takeIf { it in SessionDataSettings.warningOptions } ?: 0)

    fun save(settings: SessionDataSettings) {
        prefs.edit().putBoolean("wifi_only", settings.wifiOnly).putLong("warning_bytes", settings.warningBytes).apply()
    }
}

internal fun ConnectivityManager.defaultCapabilities(): NetworkCapabilities? =
    runCatching { activeNetwork?.let(::getNetworkCapabilities) }.getOrNull()

internal fun NetworkCapabilities?.isFixedNetwork(): Boolean = this != null &&
    !hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) &&
    (hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
