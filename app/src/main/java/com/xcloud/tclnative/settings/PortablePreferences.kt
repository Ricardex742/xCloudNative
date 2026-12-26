package com.xcloud.tclnative.settings

import android.content.Context
import android.content.SharedPreferences
import com.xcloud.tclnative.catalog.GameLibrary
import org.json.JSONArray
import org.json.JSONObject

internal enum class BackupGroup(val label: String) {
    FAVORITES("Favoritos"), IMAGE("Imagem"), STREAM("Transmissão"), CONTROLS("Controles")
}

/** Version 1 stores only explicitly selected settings. Session and account stores are never enumerated. */
internal class PortablePreferences(
    private val context: Context,
    private val account: String,
    private val library: GameLibrary,
    private val titles: List<String>
) {
    private val scope = GameLibrary.accountKey(account)
    private val profilePrefix = "title/$scope/"
    private val options = SessionOptionsStore(context, account).portablePreferences
    private val playback = PlaybackSettingsStore(context)
    private val types = playback.values(PlaybackSettings())
    private val remoteImage by lazy { RemoteImageSettings(context, playback) }
    private val gameKeys = types.keys.filterTo(mutableSetOf(), ::isImageKey)
    private val imageKeys = gameKeys + "aspect"
    private val controlKeys = types.keys.filter { it.startsWith("gyro_") || it in setOf("touch_mode","local_coop",
        "try_idle_gamepad_cadence","rumble","rumble_strength","rumble_output","touch_rumble","desktop_input","mouse_sensitivity") }
    private val streamKeys = types.keys - imageKeys - controlKeys.toSet() - setOf("microphone", "session_report")
    private fun prefs(name: String) = context.getSharedPreferences(name, Context.MODE_PRIVATE)
    private val index = prefs(GameImageSettings.indexName(account))
    private val controller = prefs("controller_profiles")
    private fun profileKey(key: String) = key.startsWith(profilePrefix) || '/' !in key
    private fun optionKey(key: String) = key == "default" || key.startsWith("game:")
    private fun images(): Map<String, SharedPreferences> {
        // Pre-index versions keyed each file by a digest of account + title.
        val existing = java.io.File(context.applicationInfo.dataDir, "shared_prefs").list()?.toSet().orEmpty()
        val known = index.all.keys + library.records().keys + titles
        return known.associateWith { GameImageSettings.fileName(account, it) }
            .filter { (id, name) -> index.contains(id) || "$name.xml" in existing }
            .mapValues { prefs(it.value) }.filterValues { it.contains("fsr_mode") }
    }

    private fun imageFields(obj: JSONObject): Map<String, Any> {
        val fields = entries(obj).toMutableMap()
        // When merging an older backup, existing auto flags must not shadow its manual values.
        if ("image_lab_frame_generation" in fields && "image_lab_generation_destination" !in fields) {
            val legacy = fields["image_lab_frame_generation"]
            if (fields["image_lab_enabled"] != true) fields["image_lab_frame_generation"] = ExperimentalFrameGeneration.OFF.name
            fields["image_lab_generation_performance"] = legacy != ExperimentalFrameGeneration.TRIAL_30_TO_60_NO_SUSPENSION.name
            fields["image_lab_generation_destination"] = if (legacy == ExperimentalFrameGeneration.TRIAL_60_TO_120.name)
                GenerationDestination.FPS_120.name else GenerationDestination.DISPLAY.name
            fields["image_lab_generation_multiplier"] = GenerationMultiplier.AUTO.name
        }
        if ("image_lab_enabled" in fields && "image_lab_auto" !in fields)
            fields["image_lab_auto"] = fields["image_lab_enabled"] != true
        if ("image_lab_enabled" in fields && "image_lab_auto_v2" !in fields) {
            if (fields["image_lab_enabled"] == false) {
                fields["image_lab_auto"] = true
                fields["image_lab_auto_tone"] = true
            }
            fields["image_lab_auto_v2"] = true
        }
        if ("reconstruction_strength" in fields && "reconstruction_auto_strength" !in fields)
            fields["reconstruction_auto_strength"] = fields["reconstruction_strength"] == 0
        return fields + retiredScaleMigration(fields["fsr_mode"] as? String,
            fields["fsr_sharpness"] as? Int ?: 100, fields["image_sharpening"] as? String)
    }

    fun export(groups: Set<BackupGroup>): JSONObject {
        val result = JSONObject().put("format", "xcloud-android").put("version", 1)
        val globals = playback.values(playback.read())
        if (BackupGroup.FAVORITES in groups) result.put("owner", scope).put("favorites", JSONArray(library.favorites))
        if (BackupGroup.IMAGE in groups) {
            val games = JSONObject()
            images().forEach { (id, store) ->
                val fields = JSONObject(store.all.filterKeys { it in gameKeys })
                games.put(id, JSONObject(imageFields(fields)))
            }
            result.put("image", JSONObject(globals.filterKeys { it in imageKeys })).put("games", games)
            result.put("remoteImage", JSONObject(playback.values(remoteImage.read()).filterKeys { it in imageKeys }))
        }
        if (BackupGroup.STREAM in groups) {
            result.put("stream", JSONObject(globals.filterKeys { it in streamKeys }))
            result.put("options", JSONObject(options.all.filterKeys(::optionKey)))
        }
        if (BackupGroup.CONTROLS in groups) {
            val profiles = JSONObject()
            controller.all.filterKeys(::profileKey).forEach { (key, value) ->
                profiles.put(key.replaceFirst(profilePrefix, "title/"), value)
            }
            result.put("controls", JSONObject(globals.filterKeys { it in controlKeys })).put("profiles", profiles)
        }
        return result
    }

    fun inspect(data: JSONObject): Map<BackupGroup, Int> {
        require(data.getString("format") == "xcloud-android" && data.get("version") == 1)
        val counts = linkedMapOf<BackupGroup, Int>()
        fun fields(obj: JSONObject, allowed: Collection<String>) {
            for (key in obj.keys()) {
                val value = obj.get(key)
                require(key in allowed && value.javaClass == types.getValue(key).javaClass)
                if (value is String) require(value.length <= 100)
            }
        }
        if (data.has("favorites") && data.optString("owner") == scope) {
            val list = data.getJSONArray("favorites")
            require(list.length() <= 10000)
            repeat(list.length()) { require(validId(list.get(it) as String)) }
            counts[BackupGroup.FAVORITES] = list.length()
        }
        require(!data.has("remoteImage") || data.has("image"))
        if (data.has("image")) {
            fields(data.getJSONObject("image"), imageKeys)
            if (data.has("remoteImage")) {
                val remote = data.getJSONObject("remoteImage")
                require(remote.has("fsr_mode"))
                fields(remote, imageKeys)
            }
            val games = data.getJSONObject("games")
            require(games.length() <= 2000)
            for (key in games.keys()) {
                require(validId(key))
                val game = games.getJSONObject(key)
                require(game.has("fsr_mode"))
                fields(game, gameKeys)
            }
            counts[BackupGroup.IMAGE] = games.length() + if (data.has("remoteImage")) 2 else 1
        }
        if (data.has("stream")) {
            fields(data.getJSONObject("stream"), streamKeys + "aspect") // Older backups kept the xCloud aspect here.
            val records = data.getJSONObject("options")
            val allowed = SessionOptionField.entries.map { it.key }
            for (key in records.keys()) {
                require(optionKey(key) && validId(key.removePrefix("game:")))
                val value = JSONObject(records.get(key) as String)
                for (field in value.keys()) {
                    require(field in allowed)
                    if (field == "bitrate") require(value.get(field) is Int)
                    else require(validId(value.get(field) as String) || field == "region" && value.get(field) == "")
                }
            }
            counts[BackupGroup.STREAM] = 1 + records.length()
        }
        if (data.has("controls")) {
            fields(data.getJSONObject("controls"), controlKeys)
            val profiles = data.getJSONObject("profiles")
            for (key in profiles.keys()) {
                require(validId(key) && ('/' !in key || key.matches(Regex("title/[0-9a-f]{24}/[^/]+"))))
                val profile = JSONObject(profiles.get(key) as String)
                val keys = setOf("ld","rd","ls","rs","td","curve","il","ir","st","mapping")
                require(profile.keys().asSequence().toSet() == keys)
                for (name in listOf("ls", "rs")) require(profile.get(name) as Int in 25..200)
                for (name in listOf("ld", "rd", "td")) require(profile.get(name) as Int in 0..40)
                for (name in listOf("il", "ir", "st")) require(profile.get(name) is Boolean)
                require(StickCurve.entries.any { it.name == profile.get("curve") })
                val mapping = profile.getJSONObject("mapping")
                val buttons = (0..15).map { 1 shl it }
                for (source in mapping.keys()) {
                    require(source.toIntOrNull() in buttons)
                    val target = mapping.get(source) as Int
                    require(target == 0 || target in buttons)
                }
            }
            counts[BackupGroup.CONTROLS] = 1 + profiles.length()
        }
        require(counts.isNotEmpty())
        return counts
    }

    private fun validId(id: String) = id.isNotBlank() && id.length <= 300 && id.none { it.isISOControl() }
    private fun entries(obj: JSONObject) = obj.keys().asSequence().associateWith { obj.get(it) }

    fun restore(data: JSONObject, selected: Set<BackupGroup>, replace: Boolean) {
        require(selected.isNotEmpty() && inspect(data).keys.containsAll(selected))
        val changes = linkedMapOf<SharedPreferences, MutableMap<String, Any?>>()
        fun patch(store: SharedPreferences, fields: Map<String, Any>, include: (String) -> Boolean) {
            val pending = changes.getOrPut(store) { mutableMapOf() }
            if (replace) store.all.keys.filter(include).forEach { pending[it] = null }
            pending.putAll(fields)
        }
        val globals = prefs("stream_preferences")
        if (BackupGroup.IMAGE in selected) {
            val cloud = imageFields(data.getJSONObject("image"))
            patch(globals, cloud) { it in gameKeys || (it == "aspect" && it in cloud) }
            // Version 1 backups may predate Remote Play image settings. Leave that default intact then.
            if (data.has("remoteImage")) {
                val remote = imageFields(data.getJSONObject("remoteImage")) + ("fsr_base_profile_migrated" to true)
                patch(prefs(RemoteImageSettings.FILE), remote) { it in imageKeys }
            }
            val games = data.getJSONObject("games")
            if (replace) images().forEach { (title, store) ->
                if (!games.has(title)) patch(store, emptyMap()) { it in gameKeys }
            }
            for (id in games.keys()) {
                val store = prefs(GameImageSettings.fileName(account,id))
                patch(store, imageFields(games.getJSONObject(id)) + ("fsr_base_profile_migrated" to true)) { it in gameKeys }
            }
            patch(index, games.keys().asSequence().associateWith { true }) { true }
        }
        if (BackupGroup.STREAM in selected) {
            patch(globals, entries(data.getJSONObject("stream"))) { it in streamKeys }
            patch(options, entries(data.getJSONObject("options")), ::optionKey)
        }
        if (BackupGroup.CONTROLS in selected) {
            patch(globals, entries(data.getJSONObject("controls"))) { it in controlKeys }
            patch(controller, entries(data.getJSONObject("profiles")).mapKeys { (key, _) ->
                if (key.startsWith("title/")) profilePrefix + key.removePrefix("title/") else key
            }, ::profileKey)
        }
        val rollback = linkedMapOf<SharedPreferences, Map<String, Any?>>()
        try {
            changes.forEach { (store, patch) ->
                val old = store.all
                rollback[store] = patch.keys.associateWith { old[it] }
                check(write(store, patch))
            }
            if (BackupGroup.FAVORITES in selected) {
                val list = data.getJSONArray("favorites")
                library.importFavorites((0 until list.length()).map { list.getString(it) }.toSet(), replace)
            }
        } catch (error: Exception) {
            rollback.forEach { (store, patch) -> write(store, patch) }
            throw error
        }
    }

    private fun write(store: SharedPreferences, patch: Map<String, Any?>): Boolean {
        val edit = store.edit()
        patch.forEach { (key, value) ->
            when (value) {
                null -> edit.remove(key)
                is Boolean -> edit.putBoolean(key, value)
                is String -> edit.putString(key, value)
                is Int -> edit.putInt(key, value)
                else -> error("Unsupported value")
            }
        }
        return edit.commit()
    }
}
