package com.xcloud.tclnative.i18n

import android.content.Context
import java.util.Locale

enum class AppLanguage(val tag: String,val nativeName: String) {
    PORTUGUESE("pt-BR","Português (Brasil)"), ENGLISH("en-US","English (United States)"),
    SPANISH("es-ES","Español (España)"), FRENCH("fr-FR","Français (France)"),
    GERMAN("de-DE","Deutsch (Deutschland)"), ITALIAN("it-IT","Italiano (Italia)"),
    JAPANESE("ja-JP","日本語（日本）"), KOREAN("ko-KR","한국어 (대한민국)"),
    CHINESE("zh-CN","简体中文（中国大陆）"), CHINESE_SINGAPORE("zh-SG","简体中文（新加坡）"),
    CHINESE_TAIWAN("zh-TW","繁體中文（台灣）"), CHINESE_HONG_KONG("zh-HK","繁體中文（香港）"),
    CHINESE_MACAU("zh-MO","繁體中文（澳門）"), RUSSIAN("ru-RU","Русский (Россия)"),
    TURKISH("tr-TR","Türkçe (Türkiye)");
    val locale: Locale get()=Locale.forLanguageTag(tag)
}

class AppLanguageStore(context: Context) {
    private val prefs=context.getSharedPreferences("app_language",Context.MODE_PRIVATE)
    fun read(): AppLanguage {
        val saved = prefs.getString("language", null)?.trim() ?: return AppLanguage.PORTUGUESE
        val tag = saved.replace('_', '-')
        val locale = Locale.forLanguageTag(tag)
        return AppLanguage.entries.firstOrNull { it.tag.equals(tag, true) || it.name.equals(saved, true) }
            ?: AppLanguage.entries.firstOrNull { it.locale.language.equals(locale.language, true) }
            ?: AppLanguage.PORTUGUESE
    }

    // One tiny preference, written only on an explicit language selection. Finish it before returning
    // to a screen that can launch another app (e.g. the Microsoft approval page).
    @android.annotation.SuppressLint("ApplySharedPref")
    fun save(language: AppLanguage) { prefs.edit().putString("language", language.tag).commit() }
}
