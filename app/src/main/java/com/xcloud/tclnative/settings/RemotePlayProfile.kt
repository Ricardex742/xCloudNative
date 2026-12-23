package com.xcloud.tclnative.settings

import android.content.Context
import com.xcloud.tclnative.catalog.GameLibrary
import com.xcloud.tclnative.i18n.FeatureStatus
import com.xcloud.tclnative.i18n.UiText
import com.xcloud.tclnative.net.RemoteMediaRoute
import com.xcloud.tclnative.net.RemoteRouteObservation
import com.xcloud.tclnative.webrtc.StreamResolution
import org.json.JSONObject

internal enum class RemoteResolution(val stream: StreamResolution?) {
    AUTO(null), HD(StreamResolution.HD_720), FULL_HD(StreamResolution.HD_1080),
    QHD(StreamResolution.QHD_1440);

    val label get() = if (this == QHD) FeatureStatus.REVIEW.label("1440p") else stream?.label ?: UiText.text("Automático")
}

internal data class RemotePlayProfile(
    val resolution: RemoteResolution = RemoteResolution.AUTO,
    val maxBitrateKbps: Int = 0,
    val microphone: Boolean = false,
    val preferLan: Boolean = false,
    val screenOnly: Boolean = false
) {
    fun options(locale: String) = SessionOptions(locale = locale, resolution = resolution.stream,
        maxBitrateKbps = maxBitrateKbps).normalized()
}

internal class RemotePlayProfileStore(context: Context, account: String) {
    private val prefs = context.applicationContext.getSharedPreferences(
        "remote_console_" + GameLibrary.accountKey(account), Context.MODE_PRIVATE
    )

    private fun key(serverId: String) = GameLibrary.accountKey(serverId)
    private fun json(name: String) = runCatching { JSONObject(prefs.getString(name, null).orEmpty()) }.getOrNull()

    fun read(serverId: String): RemotePlayProfile {
        val stored = json("profile:" + key(serverId)) ?: return RemotePlayProfile()
        val resolution = RemoteResolution.entries.firstOrNull { it.name == stored.optString("resolution") }
            ?: RemoteResolution.AUTO
        val bitrate = stored.optInt("bitrate").takeIf { it in 1000..50000 } ?: 0
        return RemotePlayProfile(resolution, bitrate, stored.optBoolean("microphone"),
            stored.optBoolean("preferLan"), stored.optBoolean("screenOnly"))
    }

    fun save(serverId: String, profile: RemotePlayProfile) {
        val record = JSONObject().put("resolution", profile.resolution.name)
            .put("bitrate", profile.options("pt-BR").maxBitrateKbps).put("microphone", profile.microphone)
            .put("preferLan", profile.preferLan).put("screenOnly", profile.screenOnly)
        prefs.edit().putString("profile:" + key(serverId), record.toString()).apply()
    }

    fun lastRoute(serverId: String): RemoteRouteObservation? {
        val record = json("route:" + key(serverId)) ?: return null
        val route = RemoteMediaRoute.entries.firstOrNull { it.name == record.optString("route") } ?: return null
        return RemoteRouteObservation(route, record.optDouble("rtt").takeIf { it.isFinite() && it >= 0 },
            record.optLong("at").takeIf { it > 0 } ?: return null)
    }

    fun saveRoute(serverId: String, observation: RemoteRouteObservation) {
        val record = JSONObject().put("route", observation.route.name).put("at", observation.atMs)
        observation.rttMs?.takeIf { it.isFinite() && it >= 0 }?.let { record.put("rtt", it) }
        prefs.edit().putString("route:" + key(serverId), record.toString()).apply()
    }
}
