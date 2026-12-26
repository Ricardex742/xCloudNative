package com.xcloud.tclnative.settings

import com.xcloud.tclnative.i18n.UiText

import android.content.Context
import android.content.SharedPreferences
import com.xcloud.tclnative.webrtc.StreamResolution
import org.json.JSONObject
import java.security.MessageDigest

enum class IpPreference(private val sourceLabel: String,val preferredFamily: Int? = null) {
    AUTO("Automático — IPv4/IPv6 durante a partida"),
    IPV4("Preferir IPv4 — com IPv6 disponível",4),
    IPV6("Preferir IPv6 — experimental, com IPv4 disponível",6);
    val label: String get()=UiText.text(sourceLabel)
}
enum class DesktopInputMode(private val sourceLabel: String) { OFF("Desativado"), EMULATED("Emular controle com mouse e teclado"), NATIVE("Mouse e teclado nativos — jogos compatíveis") ;
    val label: String get()=UiText.text(sourceLabel)
}
enum class GyroSource(private val sourceLabel: String) {
    AUTO("Automático"), DEVICE("Aparelho"), CONTROLLER("Controle físico");
    val label get() = UiText.text(sourceLabel)
}

enum class GyroMethod {
    AUTO, PHYSICAL, VIRTUAL, TILT, STICK;
    val label get() = when (this) {
        AUTO -> UiText.text("Automático")
        PHYSICAL -> UiText.text("Giroscópio físico")
        VIRTUAL -> UiText.text("Giroscópio virtual")
        TILT -> UiText.text("Inclinação")
        STICK -> UiText.text("Precisão do analógico")
    }
}

enum class GyroMode(private val sourceLabel: String) { OFF("Desativado"), LT("Enquanto segurar LT"), LB("Enquanto segurar LB"), ALWAYS("Sempre durante a partida") ;
    val label: String get()=UiText.text(sourceLabel)
}

enum class SessionDnsPreference {
    SYSTEM, ADAPTIVE;
    val label get() = when (this) {
        SYSTEM -> UiText.text("DNS do sistema")
        ADAPTIVE -> UiText.text("Melhor DNS para a sessão")
    }
}

enum class PresentationRate(val fps: Int) {
    AUTO(0), FPS_30(30), FPS_60(60);
    val label get() = if (fps == 0) UiText.text("Automático") else "$fps FPS"
}

enum class StreamNetworkMode(private val source: String) {
    DEFAULT("Padrão do app"), LATENCY("Priorizar latência"), QUALITY("Priorizar qualidade"), NONE("Sem ajustes extras");
    val label get() = UiText.text(source)
}

enum class TransmissionColor(private val source: String) {
    DEFAULT("Padrão"), SATURATION("Mais saturação"), CONTRAST("Mais contraste");
    val label get() = UiText.text(source)

    internal fun apply(settings: PlaybackSettings) = when (this) {
        DEFAULT -> settings
        SATURATION -> settings.copy(saturation = 115)
        CONTRAST -> settings.copy(contrast = 115)
    }
}

enum class TransmissionPreset(private val source: String, val maxKbps: Int, val resolution: StreamResolution,
                              val rate: PresentationRate, val network: StreamNetworkMode) {
    BALANCED("Balanceado", 0, StreamResolution.HD_1080, PresentationRate.FPS_60, StreamNetworkMode.DEFAULT),
    ECONOMY("Economia de dados", 5_000, StreamResolution.HD_720, PresentationRate.FPS_30, StreamNetworkMode.QUALITY),
    LATENCY("Priorizar latência", 0, StreamResolution.HD_1080, PresentationRate.FPS_60, StreamNetworkMode.LATENCY),
    QUALITY("Priorizar qualidade", 0, StreamResolution.HD_1080_HQ, PresentationRate.FPS_60, StreamNetworkMode.QUALITY);
    val label get() = UiText.text(source)

    internal fun apply(options: SessionOptions) = options.copy(preset = this, maxBitrateKbps = maxKbps,
        resolution = resolution, presentationRate = rate, networkMode = network, aspect = null,
        color = TransmissionColor.DEFAULT)
}

data class SessionOptions(val maxBitrateKbps: Int=0,val locale: String="pt-BR",val region: String="",
                          val dns: SessionDnsPreference = SessionDnsPreference.SYSTEM,
                          val resolution: StreamResolution? = null,
                          val presentationRate: PresentationRate = PresentationRate.AUTO,
                          val networkMode: StreamNetworkMode = StreamNetworkMode.DEFAULT,
                          val aspect: VideoAspect? = null,
                          val color: TransmissionColor = TransmissionColor.DEFAULT,
                          val preset: TransmissionPreset? = null) {
    internal fun localImage(base: PlaybackSettings) = color.apply(base.copy(aspect = aspect ?: base.aspect))

    internal fun playback(base: PlaybackSettings): PlaybackSettings {
        val effective = localImage(base).copy(resolution = resolution ?: base.resolution,
            presentationRate = presentationRate).forSession()
        if (effective.tryDirectOutput || effective.videoMode == VideoMode.COMPATIBILITY) return effective
        return when (networkMode) {
            StreamNetworkMode.LATENCY, StreamNetworkMode.NONE -> effective.copy(presentationPacing = PresentationPacing.OFF)
            StreamNetworkMode.QUALITY -> effective.copy(presentationPacing = PresentationPacing.SMOOTH)
            StreamNetworkMode.DEFAULT -> effective
        }
    }

    fun normalized()=copy(maxBitrateKbps=if(maxBitrateKbps==0) 0 else maxBitrateKbps.coerceIn(1000,50000),
        locale=locale.takeIf { it in LOCALES } ?: "pt-BR",region=region.take(100))
    companion object {
        val LOCALES=linkedMapOf("pt-BR" to "Português (Brasil)","en-US" to "English (US)","es-MX" to "Español (México)",
            "es-ES" to "Español (España)","fr-FR" to "Français","de-DE" to "Deutsch","it-IT" to "Italiano","ja-JP" to "日本語",
            "zh-CN" to "简体中文（中国大陆）", "zh-TW" to "繁體中文（台灣）")
    }
}

enum class SessionOptionField(val key: String) {
    BITRATE("bitrate"), REGION("region"), LOCALE("locale"), DNS("dns"),
    RESOLUTION("resolution"), PRESENTATION_RATE("presentation_rate"), NETWORK_MODE("network_mode"),
    ASPECT("aspect"), COLOR("color"), PRESET("preset")
}

/** Account-scoped, field-level overrides. Existing full snapshots remain explicit overrides. */
class SessionOptionsStore(private val context: Context, account: String, legacyAccount: String? = null) {
    internal val portablePreferences get() = prefs
    private val accountPrefs = preferences(account)
    private val prefs get() = accountPrefs.getString("migrated_to", null)
        ?.takeIf(verifiedAccount::matches)?.let(::preferences) ?: accountPrefs

    init {
        if (legacyAccount != null && legacyAccount != account && verifiedAccount.matches(account)) {
            synchronized(writes) { migrate(preferences(legacyAccount), account) }
        }
    }

    private fun preferences(account: String): SharedPreferences {
        val scope = MessageDigest.getInstance("SHA-256").digest(account.toByteArray()).joinToString("") { "%02x".format(it) }
        return context.getSharedPreferences("session_options_$scope", Context.MODE_PRIVATE)
    }

    private fun migrate(previous: SharedPreferences, account: String) {
        if (previous.contains("migrated_to")) return
        val editor = accountPrefs.edit()
        for ((key, raw) in previous.all) {
            if ((key != "default" && !key.startsWith("game:")) || raw !is String) continue
            val old = parse(raw)
            val saved = parse(accountPrefs.getString(key, null))
            for (field in SessionOptionField.entries) {
                if (!saved.has(field.key) && old.has(field.key)) saved.put(field.key, old.get(field.key))
            }
            if (saved.length() > 0) editor.putString(key, saved.toString())
        }
        if (editor.commit()) previous.edit().putString("migrated_to", account).commit()
    }

    private companion object {
        const val DEFAULT_VALUE = "DEFAULT"
        const val CUSTOM = "CUSTOM"
        val transmissionFields = setOf(SessionOptionField.BITRATE, SessionOptionField.RESOLUTION,
            SessionOptionField.PRESENTATION_RATE, SessionOptionField.NETWORK_MODE, SessionOptionField.ASPECT,
            SessionOptionField.COLOR)
        val verifiedAccount = Regex("xuid:[0-9]{1,20}")
        val writes = Any()
        fun parse(raw: String?) = runCatching { JSONObject(raw ?: "{}") }.getOrElse { JSONObject() }
    }
    fun read(game: String?=null): SessionOptions {
        val stored = prefs
        val defaults=decode(stored.getString("default",null),SessionOptions())
        return if(game==null) defaults else decode(stored.getString("game:$game",null),defaults)
    }
    fun hasOverride(game: String)=prefs.contains("game:$game")
    fun hasOverride(game: String,field: SessionOptionField)=raw(game).has(field.key)
    internal fun hasTransmissionOverride(game: String): Boolean = raw(game).let { value ->
        value.has(SessionOptionField.PRESET.key) || transmissionFields.any { value.has(it.key) }
    }
    fun set(game: String?,field: SessionOptionField,value: Any?) = synchronized(writes) {
        val normalized=when(field) {
            SessionOptionField.BITRATE -> SessionOptions(maxBitrateKbps=value as Int).normalized().maxBitrateKbps
            SessionOptionField.REGION -> SessionOptions(region=value as String).normalized().region
            SessionOptionField.LOCALE -> SessionOptions(locale=value as String).normalized().locale
            SessionOptionField.DNS -> (value as SessionDnsPreference).name
            SessionOptionField.RESOLUTION -> (value as StreamResolution?)?.name ?: DEFAULT_VALUE
            SessionOptionField.PRESENTATION_RATE -> (value as PresentationRate).name
            SessionOptionField.NETWORK_MODE -> (value as StreamNetworkMode).name
            SessionOptionField.ASPECT -> (value as VideoAspect?)?.name ?: DEFAULT_VALUE
            SessionOptionField.COLOR -> (value as TransmissionColor).name
            SessionOptionField.PRESET -> (value as TransmissionPreset?)?.name ?: CUSTOM
        }
        val snapshot = raw(game).put(field.key, normalized)
        if (field in transmissionFields && snapshot.has(SessionOptionField.PRESET.key))
            snapshot.put(SessionOptionField.PRESET.key, CUSTOM)
        write(game, snapshot)
    }

    internal fun applyRegionSuggestion(game: String?, region: String, preset: TransmissionPreset?) = synchronized(writes) {
        val snapshot = raw(game).put(SessionOptionField.REGION.key, region.take(100))
        preset?.let { snapshot.put(SessionOptionField.PRESET.key, it.name) }
        write(game, snapshot)
    }

    internal fun resetTransmission(game: String?) = synchronized(writes) {
        val value = raw(game)
        transmissionFields.forEach { value.remove(it.key) }
        value.remove(SessionOptionField.PRESET.key)
        write(game, value)
    }

    fun inherit(game: String,field: SessionOptionField) = synchronized(writes) {
        val value=raw(game).apply { remove(field.key) }
        write(game, value)
    }
    private fun write(game: String?, value: JSONObject) {
        val key = if (game == null) "default" else "game:$game"
        val editor = prefs.edit()
        if (value.length() == 0) editor.remove(key) else editor.putString(key, value.toString())
        editor.apply()
    }
    private fun raw(game: String?): JSONObject = parse(prefs.getString(if(game==null) "default" else "game:$game",null))
    fun save(game: String?,options: SessionOptions) = synchronized(writes) {
        val value=options.normalized()
        val snapshot = raw(game).put("bitrate", value.maxBitrateKbps).put("locale", value.locale).put("region", value.region)
        // Legacy snapshots did not override DNS. Selecting System explicitly goes through set().
        if (value.dns != SessionDnsPreference.SYSTEM) snapshot.put(SessionOptionField.DNS.key, value.dns.name)
        val optional = mapOf(
            SessionOptionField.RESOLUTION to value.resolution?.name,
            SessionOptionField.PRESENTATION_RATE to value.presentationRate.takeUnless { it == PresentationRate.AUTO }?.name,
            SessionOptionField.NETWORK_MODE to value.networkMode.takeUnless { it == StreamNetworkMode.DEFAULT }?.name,
            SessionOptionField.ASPECT to value.aspect?.name,
            SessionOptionField.COLOR to value.color.takeUnless { it == TransmissionColor.DEFAULT }?.name,
            SessionOptionField.PRESET to value.preset?.name
        )
        optional.forEach { (field, saved) ->
            if (saved != null || snapshot.has(field.key))
                snapshot.put(field.key, saved ?: if (field == SessionOptionField.PRESET) CUSTOM else DEFAULT_VALUE)
        }
        write(game, snapshot)
    }
    fun reset(game: String) = synchronized(writes) { prefs.edit().remove("game:$game").apply() }
    private fun decode(raw: String?,defaults: SessionOptions): SessionOptions = runCatching {
        if(raw==null) defaults else JSONObject(raw).let { stored ->
            val custom = SessionOptions(stored.optInt("bitrate",defaults.maxBitrateKbps),
                stored.optString("locale",defaults.locale), stored.optString("region",defaults.region),
                stored.choice(SessionOptionField.DNS, defaults.dns) ?: SessionDnsPreference.SYSTEM,
                resolution = stored.choice(SessionOptionField.RESOLUTION, defaults.resolution),
                presentationRate = stored.choice(SessionOptionField.PRESENTATION_RATE, defaults.presentationRate) ?: PresentationRate.AUTO,
                networkMode = stored.choice(SessionOptionField.NETWORK_MODE, defaults.networkMode) ?: StreamNetworkMode.DEFAULT,
                aspect = stored.choice(SessionOptionField.ASPECT, defaults.aspect),
                color = stored.choice(SessionOptionField.COLOR, defaults.color) ?: TransmissionColor.DEFAULT
            ).normalized()
            val inheritsProfile = !stored.has(SessionOptionField.PRESET.key) && transmissionFields.none { stored.has(it.key) }
            val preset = stored.choice<TransmissionPreset>(SessionOptionField.PRESET, null)
                ?: defaults.preset.takeIf { inheritsProfile }
            preset?.apply(custom) ?: custom
        }
    }.getOrDefault(defaults)

    private inline fun <reified E : Enum<E>> JSONObject.choice(field: SessionOptionField, fallback: E?): E? {
        val value = optString(field.key)
        return if (value == DEFAULT_VALUE) null else enumValues<E>().firstOrNull { it.name == value } ?: fallback
    }
}
