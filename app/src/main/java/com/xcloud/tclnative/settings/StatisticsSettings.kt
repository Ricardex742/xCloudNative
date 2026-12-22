package com.xcloud.tclnative.settings

import android.content.Context
import com.xcloud.tclnative.i18n.UiText
import org.json.JSONArray
import org.json.JSONObject

enum class StatisticField(private val source: String) {
    FPS("FPS do vídeo"), RTT("Ping (RTT)"), BITRATE("Bitrate"), RESOLUTION("Resolução recebida"), CODEC("Codec recebido"),
    DECODE("Tempo de decodificação"), JITTER("Jitter da rede"), LOSS("Perda de pacotes"), BUFFER("Buffer de vídeo"),
    DROPPED("Quadros descartados"), INPUT("Agendador de input"), PLAYTIME("Tempo restante de nuvem");
    val label get()=UiText.text(source)
}
enum class StatisticsPosition(private val source: String) {
    TOP_LEFT("Superior esquerdo"), TOP_RIGHT("Superior direito"), BOTTOM_LEFT("Inferior esquerdo"), BOTTOM_RIGHT("Inferior direito");
    val label get()=UiText.text(source)
}
data class StatisticsSettings(val fields: Set<StatisticField> = DEFAULT_FIELDS,val detailed: Boolean=false,
                              val position: StatisticsPosition=StatisticsPosition.TOP_LEFT,val textSize: Int=12,val background: Int=70) {
    fun normalized()=copy(fields=fields.ifEmpty { DEFAULT_FIELDS },textSize=textSize.coerceIn(1,24),background=background.coerceIn(0,100))
    companion object { val DEFAULT_FIELDS=setOf(StatisticField.FPS,StatisticField.RTT,StatisticField.BITRATE) }
}
// Physical GamepadState bits, before the user's remap. Menu, View and Guide
// stay available to the system and to the playback menu.
internal enum class MarkerButton(val bit: Int) {
    L3(16384), R3(32768), LB(4096), RB(8192), A(16), B(32), X(64), Y(128)
}

internal data class MarkerShortcut(val enabled: Boolean = true,
                                   val first: MarkerButton = MarkerButton.L3,
                                   val second: MarkerButton = MarkerButton.R3) {
    init { require(first != second) }
    val mask = if (enabled) first.bit or second.bit else 0
}

class StatisticsSettingsStore(context: Context) {
    private val prefs=context.getSharedPreferences("stream_statistics",Context.MODE_PRIVATE)
    internal fun readMarker(): MarkerShortcut {
        val enabled = prefs.getBoolean("marker_enabled", true)
        val left = prefs.getString("marker_first", "L3")
        val right = prefs.getString("marker_second", "R3")
        val first = MarkerButton.entries.find { it.name == left }
        val second = MarkerButton.entries.find { it.name == right }
        return if (first == null || second == null || first == second) MarkerShortcut(enabled)
            else MarkerShortcut(enabled, first, second)
    }
    internal fun saveMarker(value: MarkerShortcut) {
        prefs.edit().putBoolean("marker_enabled", value.enabled).putString("marker_first", value.first.name)
            .putString("marker_second", value.second.name).apply()
    }
    fun read(): StatisticsSettings=try {
        val o=JSONObject(prefs.getString("layout",null) ?: "{}")
        val fields=o.optJSONArray("fields")?.let { values -> (0 until values.length()).mapNotNull { i ->
            StatisticField.entries.firstOrNull { it.name==values.optString(i) }
        }.toSet() } ?: StatisticsSettings.DEFAULT_FIELDS
        StatisticsSettings(fields,o.optBoolean("detailed"),StatisticsPosition.entries.firstOrNull { it.name==o.optString("position") }
            ?: StatisticsPosition.TOP_LEFT,o.optInt("size",12),o.optInt("background",70)).normalized()
    } catch(_: Exception) { StatisticsSettings() }
    fun save(value: StatisticsSettings) {
        val v=value.normalized()
        prefs.edit().putString("layout",JSONObject().put("fields",JSONArray(StatisticField.entries.filter { it in v.fields }.map { it.name }))
            .put("detailed",v.detailed).put("position",v.position.name).put("size",v.textSize).put("background",v.background).toString()).apply()
    }
}
