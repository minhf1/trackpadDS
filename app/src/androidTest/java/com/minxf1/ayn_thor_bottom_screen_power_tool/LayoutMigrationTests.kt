package com.minxf1.ayn_thor_bottom_screen_power_tool

import android.content.Context
import androidx.core.content.edit
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Exercises SettingsBackup.seedLayout against the real asset. Runs only in the isolated automation package. */
class LayoutMigrationTests {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val allStores = listOf(Stores.UI, Stores.POSITIONS, Stores.MIRROR, Stores.LEGACY_SIZES)
    private val appliedKey = "defaults_version_applied"

    private fun prefs(name: String) = context.getSharedPreferences(name, Context.MODE_PRIVATE)
    private fun wipe() {
        for (name in allStores) assertTrue(prefs(name).edit().clear().commit())
    }

    private fun setPositions(vararg pairs: Pair<String, Int>) =
        prefs(Stores.POSITIONS).edit { pairs.forEach { (k, v) -> putInt(k, v) } }

    private fun position(control: Control) =
        prefs(Stores.POSITIONS).getInt("${control.positionKey}_x", -1) to
            prefs(Stores.POSITIONS).getInt("${control.positionKey}_y", -1)

    private fun snapshot() = allStores.associateWith { prefs(it).all.toMap() }

    @Before fun prepare() {
        check(context.packageName == "com.example.ayn_thor_bottom_screen_power_tool.automation") {
            "Refusing to touch settings outside the isolated automation package"
        }
        wipe()
    }

    @After fun cleanup() {
        if (context.packageName.endsWith(".automation")) wipe()
    }

    // SeedConfig lives in the host test source set, so read the packaged asset directly.
    private fun seedVersion() = context.assets.open("default_config.json").bufferedReader()
        .use { org.json.JSONObject(it.readText()) }.getInt("version")

    // Corrected coordinates come from the bundled asset so they are defined in one place.
    private fun seedPosition(control: Control): Pair<Int, Int> {
        val section = context.assets.open("default_config.json").bufferedReader()
            .use { org.json.JSONObject(it.readText()) }.getJSONObject(Stores.POSITIONS)
        return section.getInt("${control.positionKey}_x") to section.getInt("${control.positionKey}_y")
    }

    private fun backupFile(json: org.json.JSONObject): android.net.Uri {
        val file = java.io.File(context.cacheDir, "layout_migration_backup.json")
        file.writeText(json.toString())
        return android.net.Uri.fromFile(file)
    }

    private fun legacyBackup(layoutVersion: Int?, vararg pairs: Pair<String, Int>): org.json.JSONObject {
        val positions = org.json.JSONObject()
        pairs.forEach { (k, v) -> positions.put(k, v) }
        val root = org.json.JSONObject().put("version", 1).put(Stores.POSITIONS, positions)
        if (layoutVersion != null) root.put("layout_version", layoutVersion)
        return root
    }

    private fun oldPairs() = arrayOf(
        "${Control.ZOOM_OUT.positionKey}_x" to 1139, "${Control.ZOOM_OUT.positionKey}_y" to 516,
        "${Control.ZOOM_IN.positionKey}_x" to 0, "${Control.ZOOM_IN.positionKey}_y" to 516,
        "${Control.SWAP.positionKey}_x" to 780, "${Control.SWAP.positionKey}_y" to 978
    )

    @Test fun version2OriginalPositionsMigrateToCorrectedSeed() {
        prefs(Stores.UI).edit { putInt(appliedKey, 2) }
        setPositions(*oldPairs())
        SettingsBackup(context).seedLayout()
        assertEquals(seedPosition(Control.ZOOM_OUT), position(Control.ZOOM_OUT))
        assertEquals(seedPosition(Control.ZOOM_IN), position(Control.ZOOM_IN))
        assertEquals(seedPosition(Control.SWAP), position(Control.SWAP))
        assertEquals(seedVersion(), prefs(Stores.UI).getInt(appliedKey, 0))
    }

    @Test fun legacyBackupWithoutLayoutVersionMigratesOnlySuppliedOldPairs() {
        // SWAP supplies only x, so it is not a complete pair and must stay as written.
        val uri = backupFile(legacyBackup(null, *oldPairs().take(4).toTypedArray(),
            "${Control.SWAP.positionKey}_x" to 780))
        SettingsBackup(context).restore(uri)
        assertEquals(seedPosition(Control.ZOOM_OUT), position(Control.ZOOM_OUT))
        assertEquals(seedPosition(Control.ZOOM_IN), position(Control.ZOOM_IN))
        assertEquals(780, prefs(Stores.POSITIONS).getInt("${Control.SWAP.positionKey}_x", -1))
        assertFalse(prefs(Stores.POSITIONS).contains("${Control.SWAP.positionKey}_y"))
    }

    @Test fun legacyBackupOlderThanV3MigratesAndCustomPairsSurvive() {
        val uri = backupFile(legacyBackup(2, *oldPairs(),
            "${Control.BACK.positionKey}_x" to 11, "${Control.BACK.positionKey}_y" to 516))
        SettingsBackup(context).restore(uri)
        assertEquals(seedPosition(Control.SWAP), position(Control.SWAP))
        assertEquals(11 to 516, position(Control.BACK))

        val custom = backupFile(legacyBackup(2,
            "${Control.ZOOM_OUT.positionKey}_x" to 1139, "${Control.ZOOM_OUT.positionKey}_y" to 520))
        SettingsBackup(context).restore(custom)
        assertEquals(1139 to 520, position(Control.ZOOM_OUT))
    }

    @Test fun invalidBackupAppliesNothingAndIsNotMigrated() {
        val bad = legacyBackup(null, *oldPairs()).put(Stores.UI, org.json.JSONObject().put("button_size", "big"))
        assertTrue(runCatching { SettingsBackup(context).restore(backupFile(bad)) }.isFailure)
        assertTrue(prefs(Stores.POSITIONS).all.isEmpty())
    }

    @Test fun currentVersionBackupIsNotMigrated() {
        val uri = backupFile(legacyBackup(seedVersion(), *oldPairs()))
        SettingsBackup(context).restore(uri)
        assertEquals(1139 to 516, position(Control.ZOOM_OUT))
        assertEquals(780 to 978, position(Control.SWAP))
    }

    @Test fun exportCarriesLayoutVersionAndRoundTripsUnchanged() {
        val backup = SettingsBackup(context)
        backup.seedLayout()
        // A user position that happens to equal an old default pair must survive a v3 round trip.
        setPositions("${Control.ZOOM_OUT.positionKey}_x" to 1139, "${Control.ZOOM_OUT.positionKey}_y" to 516)
        val uri = android.net.Uri.fromFile(java.io.File(context.cacheDir, "layout_migration_export.json"))
        backup.export(uri)
        val exported = org.json.JSONObject(java.io.File(checkNotNull(uri.path)).readText())
        assertEquals(seedVersion(), exported.getInt("layout_version"))

        val before = snapshot()
        val effectiveBefore = effectiveUi()
        backup.restore(uri)
        val after = snapshot()

        // Export fills in missing ui keys, so raw maps may gain entries; nothing stored may change or vanish.
        for (store in allStores) {
            for ((key, value) in before.getValue(store)) {
                assertEquals("$store/$key", value, after.getValue(store)[key])
            }
            // Every supplied value must now be stored exactly as the restore validation would parse it.
            val supplied = exported.getJSONObject(store)
            for (key in supplied.keys()) {
                assertEquals("$store/$key", preferenceValue(store, key, supplied.get(key)), after.getValue(store)[key])
            }
        }
        assertEquals(effectiveBefore, effectiveUi())
        assertEquals(1139 to 516, position(Control.ZOOM_OUT))
    }

    /** Effective ui settings: stored value, or the default when absent. */
    private fun effectiveUi(): Map<String, Any?> {
        val all = prefs(Stores.UI).all
        val result = linkedMapOf<String, Any?>()
        for (flag in Flag.entries) result[flag.key] = all[flag.key] ?: flag.default
        for (setting in IntSetting.entries) result[setting.key] = all[setting.key] ?: setting.default
        for (setting in FloatSetting.entries) result[setting.key] = all[setting.key] ?: setting.default
        return result
    }

    @Test fun customizedPositionsArePreserved() {
        prefs(Stores.UI).edit { putInt(appliedKey, 2) }
        setPositions(
            "${Control.ZOOM_OUT.positionKey}_x" to 1139, "${Control.ZOOM_OUT.positionKey}_y" to 520, // y moved
            "${Control.ZOOM_IN.positionKey}_x" to 5, "${Control.ZOOM_IN.positionKey}_y" to 516,       // x moved
            "${Control.SWAP.positionKey}_x" to 300, "${Control.SWAP.positionKey}_y" to 400
        )
        SettingsBackup(context).seedLayout()
        assertEquals(1139 to 520, position(Control.ZOOM_OUT))
        assertEquals(5 to 516, position(Control.ZOOM_IN))
        assertEquals(300 to 400, position(Control.SWAP))
    }

    @Test fun repeatedSeedIsIdempotentAndKeepsLaterEdits() {
        val backup = SettingsBackup(context)
        backup.seedLayout()
        val first = snapshot()
        backup.seedLayout()
        assertEquals(first, snapshot())

        // A user edit after seeding must survive another seed, even when the applied version is rewound to 2
        // and the stored value is not an original conflicting pair.
        setPositions("${Control.ZOOM_OUT.positionKey}_x" to 700, "${Control.ZOOM_OUT.positionKey}_y" to 300)
        backup.seedLayout()
        assertEquals(700 to 300, position(Control.ZOOM_OUT))
        prefs(Stores.UI).edit { putInt(appliedKey, 2) }
        backup.seedLayout()
        assertEquals(700 to 300, position(Control.ZOOM_OUT))
    }

    @Test fun oldSettingsAreBackedByExistingValuesAndMissingKeysAreSeeded() {
        prefs(Stores.UI).edit { putInt(appliedKey, 2); putInt("button_size", 77) }
        prefs(Stores.MIRROR).edit { putBoolean(MirrorConstants.Prefs.DRAG_ENABLED, true) }
        prefs(Stores.LEGACY_SIZES).edit { putInt("legacy_width", 123) }
        setPositions("${Control.BACK.positionKey}_x" to 11, "${Control.BACK.positionKey}_y" to 22)

        SettingsBackup(context).seedLayout()

        assertEquals(77, prefs(Stores.UI).getInt("button_size", -1))
        assertTrue(prefs(Stores.MIRROR).getBoolean(MirrorConstants.Prefs.DRAG_ENABLED, false))
        assertEquals(123, prefs(Stores.LEGACY_SIZES).getInt("legacy_width", -1))
        assertEquals(11 to 22, position(Control.BACK))
        // Keys that were absent now exist.
        assertTrue(prefs(Stores.POSITIONS).contains("${Control.ZOOM_OUT.positionKey}_x"))
        assertFalse(prefs(Stores.UI).getInt("button_size", -1) == -1)
    }

    @Test fun currentVersionIsLeftUntouched() {
        prefs(Stores.UI).edit { putInt(appliedKey, seedVersion()) }
        setPositions("${Control.ZOOM_OUT.positionKey}_x" to 1139, "${Control.ZOOM_OUT.positionKey}_y" to 516)
        SettingsBackup(context).seedLayout()
        assertEquals(1139 to 516, position(Control.ZOOM_OUT))
        assertFalse(prefs(Stores.POSITIONS).contains("${Control.ZOOM_IN.positionKey}_x"))
    }
}
