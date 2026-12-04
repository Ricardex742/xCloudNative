package com.xcloud.tclnative.touch

import com.xcloud.tclnative.i18n.UiText

import android.content.Context
import android.content.SharedPreferences
import com.xcloud.tclnative.catalog.GameLibrary
import com.xcloud.tclnative.settings.TouchMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.json.JSONArray
import java.util.Locale
import java.util.UUID

internal data class HudCopy(val name: String, val settings: HudSettings, val id: String? = null)

/** Each title owns its layout on this device, independently of refreshable login grants. */
class GameHudStore private constructor(private val context: Context, private val portrait: Boolean,
                                       private val writes: Mutex) {
    constructor(context: Context) : this(context, false, Mutex())

    internal fun portraitVersion() = GameHudStore(context, true, writes)
    private val library by lazy { context.getSharedPreferences("hud_library", Context.MODE_PRIVATE) }

    internal suspend fun <T> persist(write: () -> T): T =
        writes.withLock { withContext(Dispatchers.IO) { write() } }

    private fun action(data: JSONArray?): HudAction? {
        if(data==null) return null
        val keys=(0 until minOf(data.length(),HudBinding.entries.size)).mapNotNull { index ->
            HudBinding.entries.firstOrNull { it.name==data.optString(index) }
        }.toSet()
        return keys.takeIf { it.isNotEmpty() }?.let(::HudAction)
    }
    private fun encode(action: HudAction)=JSONArray(action.keys.map { it.name })
    private fun prefs(id: String, vertical: Boolean = portrait) = context.getSharedPreferences(
        "hud_" + GameLibrary.accountKey(id.uppercase(Locale.ROOT)) + if (vertical) "_portrait" else "", Context.MODE_PRIVATE
    )
    fun prefersNativeTouchWithController(id: String) = preferredTouchMode(id) == TouchMode.NATIVE
    fun prefersVirtualTouch(id: String) = preferredTouchMode(id) == TouchMode.VIRTUAL
    internal fun preferredTouchMode(id: String): TouchMode {
        val preference = prefs(id, false)
        return when {
            preference.getBoolean("native_touch_with_controller", false) -> TouchMode.NATIVE
            preference.getBoolean("prefer_virtual_touch", false) || prefs(id).getBoolean(REMEMBER_LOCAL_HUD, false) -> TouchMode.VIRTUAL
            else -> TouchMode.AUTO
        }
    }
    fun setTouchPreference(id: String, mode: TouchMode) {
        prefs(id, false).edit()
            .putBoolean("native_touch_with_controller", mode==TouchMode.NATIVE)
            .putBoolean("prefer_virtual_touch", mode==TouchMode.VIRTUAL)
            .remove(REMEMBER_LOCAL_HUD)
            .apply()
        prefs(id, true).edit().remove(REMEMBER_LOCAL_HUD).apply()
    }
    fun read(id: String): HudSettings {
        val prefs = prefs(id)
        return readLayout(prefs.getString("layout", null)) { prefs.edit().remove("layout").apply() }
    }

    private fun officialKey(layoutId: String) = "official:" + GameLibrary.accountKey(layoutId)

    internal fun readOfficial(id: String, layoutId: String): Map<String, HudPlacement> {
        val raw = prefs(id).getString(officialKey(layoutId), null) ?: return emptyMap()
        if (raw.length > 65536) return emptyMap()
        val positions = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyMap()
        return positions.keys().asSequence().take(128).mapNotNull { key ->
            val item = positions.optJSONObject(key) ?: return@mapNotNull null
            readPosition(item)?.let { key to it }
        }.toMap()
    }

    internal fun saveOfficial(id: String, layoutId: String, placements: Map<String, HudPlacement>) {
        val key = officialKey(layoutId)
        val editor = prefs(id).edit()
        if (placements.isEmpty()) editor.remove(key)
        else {
            val positions = JSONObject()
            placements.forEach { (controlId, geometry) ->
                positions.put(controlId, JSONObject().put("x", geometry.x).put("y", geometry.y).put("scale", geometry.scale))
            }
            editor.putString(key, positions.toString())
        }
        commit(editor)
    }

    private fun readPosition(item: JSONObject): HudPlacement? {
        val x = item.optDouble("x", Double.NaN).toFloat()
        val y = item.optDouble("y", Double.NaN).toFloat()
        val scale = item.optDouble("scale", 1.0).toFloat()
        if (!x.isFinite() || !y.isFinite() || !scale.isFinite()) return null
        return HudPlacement(x.coerceIn(0f, 1f), y.coerceIn(0f, 1f), scale.coerceIn(.55f, 1.7f))
    }

    private fun readLayout(raw: String?, discard: (() -> Unit)? = null): HudSettings { return try {
        val text=raw ?: return HudSettings()
        if(text.length>65536) return HudSettings()
        val data=JSONObject(text)
        // Removed presets must not carry their combat/build bindings into another layout.
        if(data.optString("preset") in setOf("FORTNITE","FORTNITE_BUILD")) {
            discard?.invoke()
            return HudSettings()
        }
        decodeLayout(data)
    } catch(_: Exception) { HudSettings() } }

    private fun decodeLayout(data: JSONObject): HudSettings {
        val positions=data.optJSONObject("controls") ?: JSONObject()
        val overrides=positions.keys().asSequence().take(64).mapNotNull { key ->
            val item=positions.optJSONObject(key) ?: return@mapNotNull null
            val position = readPosition(item) ?: return@mapNotNull null
            val gestures=item.optJSONObject("gestures")?.let { mapping ->
                HudSwipe.entries.mapNotNull gesture@ { direction ->
                    val saved=mapping.optJSONObject(direction.name) ?: return@gesture null
                    val input=action(saved.optJSONArray("keys")) ?: return@gesture null
                    direction to HudGesture(saved.optString("label",input.label).take(48),input)
                }.toMap()
            }
            key to position.copy(binding = HudBinding.entries.firstOrNull { it.name == item.optString("binding") },
                action = action(item.optJSONArray("keys")), gestures = gestures)
        }.toMap()
        return HudSettings(HudPreset.entries.firstOrNull { it.name==data.optString("preset") },
            data.optInt("opacity",62).coerceIn(20,100),data.optInt("scale",100).coerceIn(75,150),
            data.optInt("sensitivity",100).coerceIn(40,1200),overrides,
            data.optInt("lookDeadzone",12).coerceIn(0,35),
            FootballScheme.entries.firstOrNull { it.name==data.optString("footballScheme") } ?: FootballScheme.CLASSIC,
            data.optBoolean("aimAndFire",false),data.optBoolean("sprintGesture",true),
            HudAutoHide.entries.firstOrNull { it.name==data.optString("autoHide") } ?: HudAutoHide.OFF,
            codDpad=data.optBoolean("codDpad",false))
    }
    private fun encodeLayout(settings: HudSettings): String {
        val controls=JSONObject()
        settings.placements.forEach { (key,value) ->
            val control=JSONObject().put("x",value.x).put("y",value.y).put("scale",value.scale).put("binding",value.binding?.name)
            value.action?.let { control.put("keys",encode(it)) }
            value.gestures?.let { mappings ->
                val data=JSONObject()
                mappings.forEach { (direction,gesture) -> data.put(direction.name,JSONObject().put("label",gesture.label).put("keys",encode(gesture.action))) }
                control.put("gestures",data)
            }
            controls.put(key,control)
        }
        val data=JSONObject().put("version",3).put("preset",settings.preset?.name).put("opacity",settings.opacity)
            .put("scale",settings.scale).put("sensitivity",settings.sensitivity).put("controls",controls)
            .put("lookDeadzone",settings.lookDeadzone).put("footballScheme",settings.footballScheme.name)
            .put("aimAndFire",settings.aimAndFire).put("sprintGesture",settings.sprintGesture)
            .put("autoHide",settings.autoHide.name).put("codDpad",settings.codDpad)
        return data.toString()
    }

    internal fun currentCopy(id: String, name: String): HudCopy {
        val settings = read(id)
        val effectivePreset = settings.preset?.family ?: GameHud.automatic(id, name)
        return HudCopy(name.trim().take(MAX_NAME), settings.copy(preset = effectivePreset))
    }

    internal fun export(copy: HudCopy): String = JSONObject().put("format", "xcloud-hud")
        .put("version", 1).put("name", copy.name).put("layout", JSONObject(encodeLayout(copy.settings))).toString()

    internal fun import(raw: String): HudCopy? {
        if (raw.isBlank() || raw.length > MAX_DOCUMENT_BYTES) return null
        return runCatching {
            val document = JSONObject(raw)
            if (document.optString("format") != "xcloud-hud" || document.optInt("version") != 1) return null
            val layout = document.getJSONObject("layout")
            val preset = HudPreset.entries.firstOrNull { it.name == layout.optString("preset") && it.family == it }
                ?: return null
            if (layout.optInt("version") != 3) return null
            val controls = layout.getJSONObject("controls")
            if (controls.length() > 64 || controls.keys().asSequence().any { key ->
                    val item = controls.optJSONObject(key)
                    key.length !in 1..72 || item == null || readPosition(item) == null
                }) return null
            val name = document.getString("name").filterNot(Char::isISOControl).trim().take(MAX_NAME)
            if (name.isBlank()) return null
            HudCopy(name, decodeLayout(layout).copy(preset = preset))
        }.getOrNull()
    }

    internal fun copies(): List<HudCopy> = library.all.mapNotNull { (key, value) ->
        import(value as? String ?: return@mapNotNull null)?.copy(id = key)
    }.sortedWith(compareBy({ it.name.lowercase(Locale.ROOT) }, { it.id }))

    internal fun duplicate(copy: HudCopy): HudCopy {
        val names = copies().map { it.name }.toSet()
        val base = copy.name.take(MAX_NAME - 6)
        val name = if (copy.name !in names) copy.name else generateSequence(2) { it + 1 }
            .map { "$base ($it)" }.first { it !in names }
        val id = UUID.randomUUID().toString()
        val saved = copy.copy(name = name, id = id)
        commit(library.edit().putString(id, export(saved)))
        return saved
    }

    internal fun deleteCopy(id: String) = commit(library.edit().remove(id))

    internal fun hasPrevious(id: String) = prefs(id).contains(PREVIOUS_LAYOUT)

    internal fun applyCopy(id: String, copy: HudCopy): HudSettings {
        val prefs = prefs(id)
        val previous = read(id)
        val edit = prefs.edit().putString(PREVIOUS_LAYOUT, encodeLayout(previous))
            .putBoolean(PREVIOUS_LOCAL_HUD, prefs.getBoolean(REMEMBER_LOCAL_HUD, false))
            .putString("layout", encodeLayout(copy.settings))
        if (!prefersNativeTouchWithController(id)) edit.putBoolean(REMEMBER_LOCAL_HUD, true)
        commit(edit)
        return copy.settings
    }

    internal fun restorePrevious(id: String): HudSettings {
        val prefs = prefs(id)
        val previous = prefs.getString(PREVIOUS_LAYOUT, null) ?: return read(id)
        commit(prefs.edit().putString("layout", previous)
            .putBoolean(REMEMBER_LOCAL_HUD, prefs.getBoolean(PREVIOUS_LOCAL_HUD, false))
            .remove(PREVIOUS_LAYOUT).remove(PREVIOUS_LOCAL_HUD))
        return readLayout(previous)
    }
    fun save(id: String, settings: HudSettings, resetPresets: Boolean = false, preferLocalHud: Boolean = false) {
        val prefs = prefs(id)
        val editor = prefs.edit().putString("layout", encodeLayout(settings))
        if (preferLocalHud && !prefersNativeTouchWithController(id)) editor.putBoolean(REMEMBER_LOCAL_HUD, true)
        if (resetPresets) {
            editor.remove(REMEMBER_LOCAL_HUD)
            prefs.all.keys.filter { it.startsWith("layout:") }.forEach(editor::remove)
        }
        commit(editor)
    }
    fun selectPreset(id: String, automatic: HudPreset, preset: HudPreset?): HudSettings {
        val prefs = prefs(id)
        val current = read(id)
        val previous = (current.preset ?: automatic).family
        val next = (preset ?: automatic).family
        val edit = prefs.edit()
        if (preset != null && !prefersNativeTouchWithController(id)) edit.putBoolean(REMEMBER_LOCAL_HUD, true)
        val saved = if (previous == next) current else {
            edit.putString("layout:${previous.name}", encodeLayout(current))
            val archived = prefs.getString("layout:${next.name}", null)
            if (archived == null) current.copy(placements = emptyMap()) else readLayout(archived)
        }
        return saved.copy(preset = preset).also { commit(edit.putString("layout", encodeLayout(it))) }
    }
    private fun commit(editor: SharedPreferences.Editor) {
        if (!editor.commit()) throw java.io.IOException(UiText.text("Não foi possível salvar o HUD neste aparelho."))
    }

    private companion object {
        const val REMEMBER_LOCAL_HUD = "remember_local_hud"
        const val PREVIOUS_LAYOUT = "previous_shared_layout"
        const val PREVIOUS_LOCAL_HUD = "previous_shared_layout_preference"
        const val MAX_NAME = 64
    }
}

internal const val MAX_DOCUMENT_BYTES = 64 * 1024
