package com.minxf1.ayn_thor_bottom_screen_power_tool

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import androidx.core.content.edit
import org.json.JSONObject

private const val SEED_VERSION = "defaults_version_applied"
private const val LAYOUT_VERSION = "layout_version"
private const val CURSOR_SECTION = "cursor_library"
private const val MAX_BACKUP_BYTES = 12 * 1024 * 1024
private val metadata = setOf("overlay_running", "defaults_loaded", SEED_VERSION, CURSOR_REVISION_KEY)
private val stores = listOf(Stores.UI, Stores.POSITIONS, Stores.MIRROR, Stores.LEGACY_SIZES)

internal fun preferenceValue(store: String, key: String, value: Any): Any {
    if (store == Stores.UI) {
        if (key == CURSOR_ASSET_KEY) {
            val id = value as? String ?: error("Invalid $key")
            return if (CursorLibrary.validId(id)) id else ""
        }
        if (key == CURSOR_REVISION_KEY) return integer(key, value).coerceAtLeast(0)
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
        val library = CursorLibrary(context)
        val section = library.exportJson()
        // Never export a selection the library cannot satisfy.
        val ids = (0 until section.getJSONArray("entries").length())
            .map { section.getJSONArray("entries").getJSONObject(it).getString("id") }.toSet()
        root.getJSONObject(Stores.UI).let { ui ->
            val selected = ui.optString(CURSOR_ASSET_KEY, "")
            // Unset or explicitly built-in exports an explicit empty so restore overrides an active custom cursor.
            if (selected.isEmpty()) ui.put(CURSOR_ASSET_KEY, "")
            else if (selected !in ids) ui.remove(CURSOR_ASSET_KEY)
        }
        root.put(CURSOR_SECTION, section)
        checkNotNull(context.contentResolver.openOutputStream(uri)).bufferedWriter().use {
            it.write(root.toString(2))
        }
    }

    fun restore(uri: Uri) {
        val stream = checkNotNull(context.contentResolver.openInputStream(uri))
        merge(JSONObject(readBounded(stream)), onlyMissing = false, migrateLegacy = true)
    }

    private fun readBounded(stream: java.io.InputStream): String = stream.use {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val n = it.read(buffer)
            if (n < 0) break
            require(out.size() + n <= MAX_BACKUP_BYTES) { "Backup is too large" }
            out.write(buffer, 0, n)
        }
        out.toString(Charsets.UTF_8.name())
    }

    private fun merge(root: JSONObject, onlyMissing: Boolean, migrateLegacy: Boolean) {
        // Validate every supplied value before applying anything, including the layout version.
        val layoutVersion = if (root.has(LAYOUT_VERSION)) integer(LAYOUT_VERSION, root.get(LAYOUT_VERSION)) else null
        val staged = linkedMapOf<String, LinkedHashMap<String, Any>>()
        for (store in stores.filter(root::has)) {
            val section = root.getJSONObject(store)
            val prefs = prefs(store)
            val values = linkedMapOf<String, Any>()
            for (key in section.keys()) {
                if (key in metadata || (onlyMissing && prefs.contains(key))) continue
                values[key] = preferenceValue(store, key, section.get(key))
            }
            staged[store] = values
        }
        val parsed = if (onlyMissing || !root.has(CURSOR_SECTION)) null
        else CursorLibrary.parseBackup(root.getJSONObject(CURSOR_SECTION))
        require(staged.isNotEmpty() || parsed != null) { "No settings sections" }
        if (migrateLegacy && LayoutMigration.needsMigration(layoutVersion)) {
            val target = targetPositions(bundledSeed())
            staged[Stores.POSITIONS]?.let { it.putAll(LayoutMigration.fixes(it, target)) }
        }
        val library = CursorLibrary(context)
        // Capacity is checked inside restore before any mutation.
        val restored = parsed?.let { library.restore(it) }
        try {
            if (!onlyMissing) resolveCursorSelection(staged, library, restored)
            staged.forEach { (store, values) ->
                prefs(store).edit { values.forEach { (key, value) -> putValue(key, value) } }
            }
        } catch (t: Throwable) {
            restored?.rollback()
            throw t
        }
    }

    /** Keeps the active cursor id valid, remapping collisions, and invalidates renderer caches. */
    private fun resolveCursorSelection(
        staged: MutableMap<String, LinkedHashMap<String, Any>>,
        library: CursorLibrary,
        restored: CursorRestore?
    ) {
        val ui = prefs(Stores.UI)
        var changed = restored?.changed == true
        val supplied = staged[Stores.UI]?.get(CURSOR_ASSET_KEY) as? String
        if (supplied != null) {
            val mapped = restored?.idMap?.get(supplied) ?: supplied
            if (mapped.isEmpty() || library.contains(mapped)) staged.getValue(Stores.UI)[CURSOR_ASSET_KEY] = mapped
            else staged.getValue(Stores.UI).remove(CURSOR_ASSET_KEY)
            changed = true
        }
        val values = staged.getOrPut(Stores.UI) { linkedMapOf() }
        val active = (values[CURSOR_ASSET_KEY] as? String) ?: ui.getString(CURSOR_ASSET_KEY, "").orEmpty()
        if (active.isNotEmpty() && !library.contains(active)) {
            values[CURSOR_ASSET_KEY] = ""
            changed = true
        }
        if (changed) {
            val current = ui.getInt(CURSOR_REVISION_KEY, 0)
            values[CURSOR_REVISION_KEY] = if (current < 0 || current >= Int.MAX_VALUE - 1) 1 else current + 1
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
