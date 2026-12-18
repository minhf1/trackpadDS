package com.minxf1.ayn_thor_bottom_screen_power_tool

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import androidx.core.content.edit
import org.json.JSONObject

private const val SEED_VERSION = "defaults_version_applied"
private const val LAYOUT_VERSION = "layout_version"
private val metadata = setOf("overlay_running", "defaults_loaded", SEED_VERSION)
private val stores = listOf(Stores.UI, Stores.POSITIONS, Stores.MIRROR, Stores.LEGACY_SIZES)

internal fun preferenceValue(store: String, key: String, value: Any): Any {
    if (store == Stores.UI) {
        if (Flag.entries.any { it.key == key }) return value as? Boolean ?: error("Invalid $key")
        FloatSetting.entries.find { it.key == key }?.let {
            require(value.toString().toFloatOrNull()?.isFinite() == true) { "Invalid $key" }
            return it.parse(value)
        }
        IntSetting.entries.find { it.key == key }?.let { return it.clamp(integer(key, value)) }
        if (key == BUTTON_SIZE_KEY || key.endsWith("_width") || key.endsWith("_height")) {
            return integer(key, value)
        }
    }
    if (store == Stores.MIRROR && key == MirrorConstants.Prefs.DRAG_ENABLED) {
        return value as? Boolean ?: error("Invalid $key")
    }
    if (store == Stores.LEGACY_SIZES || key.endsWith("_x") || key.endsWith("_y")) {
        return integer(key, value)
    }
    // Preserve extra scalar keys from older releases.
    return when (value) {
        is Boolean, is Int, is Long, is String -> value
        is Double -> value.toFloat()
        else -> error("Unsupported value for $key")
    }
}

private fun integer(key: String, value: Any): Int {
    require(value is Number && value.toDouble() == value.toInt().toDouble()) { "Invalid $key" }
    return value.toInt()
}

class SettingsBackup(private val context: Context) {
    private fun prefs(name: String) = context.getSharedPreferences(name, Context.MODE_PRIVATE)

    private fun bundledSeed() =
        context.assets.open("default_config.json").bufferedReader().use { JSONObject(it.readText()) }

    private fun targetPositions(seed: JSONObject): Map<String, Any> {
        val section = seed.optJSONObject(Stores.POSITIONS) ?: return emptyMap()
        return section.keys().asSequence().associateWith { section.get(it) }
    }

    fun seedLayout() {
        val ui = prefs(Stores.UI)
        val root = bundledSeed()
        val version = root.getInt("version")
        val applied = ui.getInt(SEED_VERSION, 0)
        if (applied >= version) return
        if (LayoutMigration.needsMigration(applied) && version >= LayoutMigration.SINCE_VERSION) {
            val positions = prefs(Stores.POSITIONS)
            val fixes = LayoutMigration.fixes(positions.all, targetPositions(root))
            if (fixes.isNotEmpty()) positions.edit { fixes.forEach { (key, value) -> putInt(key, value) } }
        }
        merge(root, onlyMissing = true, migrateLegacy = false)
        ui.edit { putInt(SEED_VERSION, version) }
    }

    fun export(uri: Uri) {
        val root = JSONObject().put("version", UiConstants.Backup.VERSION)
            .put(LAYOUT_VERSION, bundledSeed().getInt("version"))
        for (store in stores) {
            val values = JSONObject()
            if (store == Stores.UI) {
                // Export effective values so a later change of defaults cannot change an old backup.
                for (flag in Flag.entries) values.put(flag.key, flag.default)
                for (setting in IntSetting.entries) values.put(setting.key, setting.default)
                for (setting in FloatSetting.entries) values.put(setting.key, setting.default)
            }
            prefs(store).all.forEach { (key, value) ->
                if (key !in metadata) values.put(key, value)
            }
            root.put(store, values)
        }
        checkNotNull(context.contentResolver.openOutputStream(uri)).bufferedWriter().use {
            it.write(root.toString(2))
        }
    }

    fun restore(uri: Uri) {
        val stream = checkNotNull(context.contentResolver.openInputStream(uri))
        merge(stream.bufferedReader().use { JSONObject(it.readText()) }, onlyMissing = false, migrateLegacy = true)
    }

    private fun merge(root: JSONObject, onlyMissing: Boolean, migrateLegacy: Boolean) {
        // Validate every supplied value before applying anything, including the layout version.
        val layoutVersion = if (root.has(LAYOUT_VERSION)) integer(LAYOUT_VERSION, root.get(LAYOUT_VERSION)) else null
        val staged = stores.filter(root::has).map { store ->
            val section = root.getJSONObject(store)
            val prefs = prefs(store)
            val values = linkedMapOf<String, Any>()
            for (key in section.keys()) {
                if (key in metadata || (onlyMissing && prefs.contains(key))) continue
                values[key] = preferenceValue(store, key, section.get(key))
            }
            store to values
        }
        require(staged.isNotEmpty()) { "No settings sections" }
        if (migrateLegacy && LayoutMigration.needsMigration(layoutVersion)) {
            val target = targetPositions(bundledSeed())
            staged.filter { it.first == Stores.POSITIONS }.forEach { (_, values) ->
                values.putAll(LayoutMigration.fixes(values, target))
            }
        }
        staged.forEach { (store, values) ->
            prefs(store).edit { values.forEach { (key, value) -> putValue(key, value) } }
        }
    }

    private fun SharedPreferences.Editor.putValue(key: String, value: Any) {
        when (value) {
            is Boolean -> putBoolean(key, value)
            is Int -> putInt(key, value)
            is Long -> putLong(key, value)
            is Float -> putFloat(key, value)
            is String -> putString(key, value)
            else -> error("Unsupported value for $key")
        }
    }
}
