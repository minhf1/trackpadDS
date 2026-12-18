package com.minxf1.ayn_thor_bottom_screen_power_tool

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.util.Base64
import androidx.core.content.edit
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/** Exercises CursorLibrary and its backup. Runs only in the isolated automation package. */
class CursorLibraryTests {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val allStores = listOf(Stores.UI, Stores.POSITIONS, Stores.MIRROR, Stores.LEGACY_SIZES)
    private lateinit var library: CursorLibrary

    private fun ui() = context.getSharedPreferences(Stores.UI, Context.MODE_PRIVATE)

    private fun wipe() {
        for (name in allStores + CursorLibrary.META_STORE) {
            assertTrue(context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit())
        }
        File(context.filesDir, CursorLibrary.DIR_NAME).deleteRecursively()
    }

    @Before fun prepare() {
        check(context.packageName == "com.example.ayn_thor_bottom_screen_power_tool.automation") {
            "Refusing to touch cursors outside the isolated automation package"
        }
        wipe()
        library = CursorLibrary(context)
    }

    @After fun cleanup() {
        if (context.packageName.endsWith(".automation")) wipe()
    }

    private fun png(width: Int = 32, height: Int = 16, color: Int = Color.RED): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(color)
        return java.io.ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private fun source(name: String, bytes: ByteArray): Uri {
        val file = File(context.cacheDir, name)
        file.writeBytes(bytes)
        return Uri.fromFile(file)
    }

    private fun import(color: Int = Color.RED, name: String = "Cursor") =
        library.importImage(source("src_$color.png", png(color = color)), name)

    private fun exportJson(): JSONObject {
        val uri = Uri.fromFile(File(context.cacheDir, "cursor_backup.json"))
        SettingsBackup(context).export(uri)
        return JSONObject(File(checkNotNull(uri.path)).readText())
    }

    private fun restore(json: JSONObject) {
        val file = File(context.cacheDir, "cursor_restore.json")
        file.writeText(json.toString())
        SettingsBackup(context).restore(Uri.fromFile(file))
    }

    @Test fun fullLifecycleSurvivesNewInstancesAndSourceRemoval() {
        val file = File(context.cacheDir, "lifecycle.png").apply { writeBytes(png(1200, 600)) }
        val entry = library.importImage(Uri.fromFile(file), "  a/b\\Pointer\u0007  ")
        assertEquals("Pointer", entry.name)
        assertTrue(file.delete())
        assertEquals("", ui().getString(CURSOR_ASSET_KEY, ""))

        val bitmap = library.load(entry.id)
        assertEquals(512, maxOf(bitmap.width, bitmap.height))

        val revision = ui().getInt(CURSOR_REVISION_KEY, 0)
        library.update(entry.copy(name = "Renamed", hotX = 2f, hotY = 0.25f, tint = true))
        assertTrue(ui().getInt(CURSOR_REVISION_KEY, 0) > revision)
        val stored = CursorLibrary(context).list().single()
        assertEquals(CursorEntry(entry.id, "Renamed", 1f, 0.25f, true), stored)
        assertTrue(runCatching { library.update(entry.copy(hotX = Float.NaN)) }.isFailure)

        ui().edit { putString(CURSOR_ASSET_KEY, entry.id) }
        library.delete(entry.id)
        assertTrue(library.list().isEmpty())
        assertFalse(ui().contains(CURSOR_ASSET_KEY))
        assertTrue(runCatching { library.load(entry.id) }.isFailure)
        // Reimport after delete yields a new immutable id.
        assertNotEquals(entry.id, import().id)
    }

    @Test fun limitsAreEnforcedWithoutPartialState() {
        repeat(CursorLibrary.MAX_ENTRIES) { import(Color.rgb(it, 0, 0)) }
        assertTrue(runCatching { import(Color.BLUE) }.isFailure)
        assertEquals(CursorLibrary.MAX_ENTRIES, library.list().size)
        library.delete(library.list().first().id)
        import(Color.BLUE)
        assertEquals(CursorLibrary.MAX_ENTRIES, library.list().size)
    }

    @Test fun oversizedImportIsRejected() {
        assertTrue(runCatching {
            library.importImage(source("oversize.bin", ByteArray(CursorDecoder.MAX_BYTES + 1)), "x")
        }.isFailure)
        assertTrue(library.list().isEmpty())
    }

    @Test fun backupAfterDeletionRestoresAndIsNotDuplicated() {
        val entry = import(Color.GREEN, "Green")
        library.update(entry.copy(hotX = 0.1f, hotY = 0.9f, tint = true))
        ui().edit { putString(CURSOR_ASSET_KEY, entry.id) }
        val backup = exportJson()
        assertEquals(entry.id, backup.getJSONObject(Stores.UI).getString(CURSOR_ASSET_KEY))

        library.delete(entry.id)
        val revision = ui().getInt(CURSOR_REVISION_KEY, 0)
        restore(backup)
        restore(backup)
        val restored = library.list().single()
        assertEquals(CursorEntry(entry.id, "Green", 0.1f, 0.9f, true), restored)
        assertEquals(entry.id, ui().getString(CURSOR_ASSET_KEY, ""))
        assertTrue(ui().getInt(CURSOR_REVISION_KEY, 0) > revision)
        assertTrue(library.load(entry.id).width > 0)
    }

    @Test fun mergePreservesLocalEntriesAndRemapsCollisions() {
        val first = import(Color.GREEN, "Remote")
        val backup = exportJson()
        // Same id, different bytes: must not overwrite the local image.
        val entries = backup.getJSONObject("cursor_library").getJSONArray("entries")
        entries.getJSONObject(0).put("data", Base64.encodeToString(png(8, 8, Color.BLUE), Base64.NO_WRAP))
        backup.getJSONObject(Stores.UI).put(CURSOR_ASSET_KEY, first.id)
        val local = import(Color.YELLOW, "Local")

        restore(backup)
        val list = library.list()
        assertEquals(3, list.size)
        assertTrue(list.any { it.id == first.id } && list.any { it.id == local.id })
        val remapped = list.single { it.id != first.id && it.id != local.id }
        assertEquals("Remote", remapped.name)
        assertEquals(remapped.id, ui().getString(CURSOR_ASSET_KEY, ""))
        restore(backup)
        assertEquals(3, library.list().size)
    }

    @Test fun corruptBackupAppliesNothing() {
        val keep = import(Color.GREEN, "Keep")
        val backup = exportJson()
        val bad = JSONObject(backup.toString())
        bad.getJSONObject(Stores.UI).put(IntSetting.BUTTON_OPACITY.key, 10)
        bad.getJSONObject("cursor_library").getJSONArray("entries").getJSONObject(0).put("data", "!!not-an-image!!")
        val before = allStores.associateWith { context.getSharedPreferences(it, Context.MODE_PRIVATE).all.toMap() }
        assertTrue(runCatching { restore(bad) }.isFailure)
        assertEquals(before, allStores.associateWith { context.getSharedPreferences(it, Context.MODE_PRIVATE).all.toMap() })
        assertEquals(listOf(keep), library.list())

        // Valid image data under an invalid hotspot must also be rejected whole.
        val worse = JSONObject(backup.toString())
        worse.getJSONObject(Stores.UI).put(IntSetting.BUTTON_OPACITY.key, 10)
        worse.getJSONObject("cursor_library").getJSONArray("entries").getJSONObject(0).put("hotX", "nan")
        assertTrue(runCatching { restore(worse) }.isFailure)
        assertEquals(before, allStores.associateWith { context.getSharedPreferences(it, Context.MODE_PRIVATE).all.toMap() })
    }

    @Test fun capacityOverflowInRestoreAppliesNothing() {
        repeat(CursorLibrary.MAX_ENTRIES) { import(Color.rgb(it, 0, 0)) }
        val backup = exportJson()
        library.delete(library.list().first().id)
        import(Color.WHITE, "Extra")
        val before = library.list()
        assertTrue(runCatching { restore(backup) }.isFailure)
        assertEquals(before, library.list())
    }

    @Test fun legacyBackupKeepsLibraryAndClearsStaleSelection() {
        val keep = import(Color.GREEN, "Keep")
        ui().edit { putString(CURSOR_ASSET_KEY, keep.id) }
        val legacy = JSONObject().put("version", 1).put(
            Stores.UI,
            JSONObject().put(IntSetting.BUTTON_OPACITY.key, 40).put(CURSOR_ASSET_KEY, "ghost-id").put(CURSOR_REVISION_KEY, 99)
        )
        restore(legacy)
        assertEquals(40, ui().getInt(IntSetting.BUTTON_OPACITY.key, -1))
        assertEquals(listOf(keep), library.list())
        assertEquals(keep.id, ui().getString(CURSOR_ASSET_KEY, ""))
        assertNotEquals(99, ui().getInt(CURSOR_REVISION_KEY, 0))

        // A selection that no library entry satisfies is cleared, never left stale.
        ui().edit { putString(CURSOR_ASSET_KEY, "stale-id") }
        restore(JSONObject().put("version", 1).put(Stores.UI, JSONObject().put(IntSetting.BUTTON_OPACITY.key, 41)))
        assertEquals("", ui().getString(CURSOR_ASSET_KEY, ""))
    }

    @Test fun builtInSelectionRoundtripsOverActiveCustom() {
        val entry = import(Color.GREEN, "Green")
        // Unset selection exports an explicit empty value.
        assertEquals("", exportJson().getJSONObject(Stores.UI).getString(CURSOR_ASSET_KEY))
        ui().edit { putString(CURSOR_ASSET_KEY, "") }
        val backup = exportJson()
        assertTrue(backup.getJSONObject(Stores.UI).has(CURSOR_ASSET_KEY))
        assertEquals("", backup.getJSONObject(Stores.UI).getString(CURSOR_ASSET_KEY))

        ui().edit { putString(CURSOR_ASSET_KEY, entry.id) }
        restore(backup)
        assertEquals("", ui().getString(CURSOR_ASSET_KEY, null))
        assertEquals(listOf(entry), library.list())
    }

    @Test fun exportOmitsStaleSelectionAndRevision() {
        ui().edit { putString(CURSOR_ASSET_KEY, "stale-id"); putInt(CURSOR_REVISION_KEY, 7) }
        val ui = exportJson().getJSONObject(Stores.UI)
        assertFalse(ui.has(CURSOR_ASSET_KEY))
        assertFalse(ui.has(CURSOR_REVISION_KEY))
    }
}
