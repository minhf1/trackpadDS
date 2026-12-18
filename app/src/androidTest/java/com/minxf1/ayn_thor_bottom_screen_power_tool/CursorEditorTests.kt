package com.minxf1.ayn_thor_bottom_screen_power_tool

import android.app.ActivityOptions
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.SystemClock
import android.view.View
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.view.allViews
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.example.ayn_thor_bottom_screen_power_tool.R
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.concurrent.FutureTask
import kotlin.math.abs

// Cursor editor coverage. Runs only in the isolated automation package, drives the real editor
// activity through its views and never injects pad gestures or touches device settings.

private const val EDITOR_AUTOMATION_PACKAGE = "com.example.ayn_thor_bottom_screen_power_tool.automation"
private const val EDITOR_FIXTURE_PREFIX = "cursor_editor_fixture_"

class CursorEditorTests {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val prefs = context.getSharedPreferences(Stores.UI, Context.MODE_PRIVATE)
    private val library by lazy { CursorLibrary(context) }
    private var scenario: ActivityScenario<CursorEditorActivity>? = null
    private var activity: CursorEditorActivity? = null

    private fun resetState() {
        check(context.packageName == EDITOR_AUTOMATION_PACKAGE) {
            "Refusing to touch cursor state outside the isolated automation package"
        }
        for (entry in library.list()) library.delete(entry.id)
        for (name in listOf(Stores.UI, Stores.POSITIONS, Stores.MIRROR, Stores.LEGACY_SIZES)) {
            check(context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit())
        }
        context.cacheDir.listFiles { file -> file.name.startsWith(EDITOR_FIXTURE_PREFIX) }?.forEach { it.delete() }
    }

    @Before fun prepare() = resetState()

    @After fun finish() {
        if (context.packageName != EDITOR_AUTOMATION_PACKAGE) return
        scenario?.close()
        scenario = null
        resetState()
    }

    // ---- Helpers ----

    private fun <T> ui(block: () -> T): T {
        // Conditions run on the main thread already and may call helpers that use ui().
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) return block()
        val task = FutureTask { block() }
        instrumentation.runOnMainSync(task)
        return task.get()
    }

    private fun await(description: String, timeoutMs: Long = 8000, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        do {
            if (ui(condition)) return
            SystemClock.sleep(60)
        } while (SystemClock.elapsedRealtime() < deadline)
        fail("Timed out waiting for $description")
    }

    private fun png(name: String, color: Int): Uri {
        val bitmap = Bitmap.createBitmap(64, 32, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(color)
        val file = File(context.cacheDir, EDITOR_FIXTURE_PREFIX + name)
        file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        bitmap.recycle()
        return Uri.fromFile(file)
    }

    /** Imports an unselected fixture and stores its hotspot. */
    private fun addEntry(name: String, color: Int, hotX: Float, hotY: Float): CursorEntry {
        val entry = library.importImage(png("$name.png", color), name).copy(hotX = hotX, hotY = hotY, tint = false)
        library.update(entry)
        return entry
    }

    private fun open() {
        val options = ActivityOptions.makeBasic().setLaunchDisplayId(android.view.Display.DEFAULT_DISPLAY)
        val launched = ActivityScenario.launch(CursorEditorActivity::class.java, options.toBundle())
        scenario = launched
        launched.onActivity { activity = it }
        await("editor library to load") { views().none { it is TextView && it.text.toString() == context.getString(R.string.cursor_editor_loading) } }
    }

    private fun close() {
        scenario?.close()
        scenario = null
        activity = null
    }

    private fun views(): List<View> = activity!!.window.decorView.allViews.toList()

    private fun byDescription(description: String): View =
        checkNotNull(views().firstOrNull { it.contentDescription?.toString() == description }) {
            "No view described \"$description\""
        }

    private fun click(description: String) = ui { check(byDescription(description).performClick()) }

    private fun tile(name: String) = context.getString(R.string.cursor_editor_library_item, name)

    private fun isSelected(name: String) = ui {
        byDescription(tile(name)).stateDescription?.toString() == context.getString(R.string.cursor_editor_selected)
    }

    private fun readout(): String = ui {
        views().filterIsInstance<TextView>().first { it.text.startsWith("X ") && it.text.contains("Y ") }.text.toString()
    }

    private fun readoutFor(x: Float, y: Float) =
        context.getString(R.string.cursor_editor_hotspot_value, CursorEditorMath.percent(x), CursorEditorMath.percent(y))

    /** A nudge is ignored until the full image decodes, so retry until the readout reacts. */
    private fun nudge(descriptionRes: Int) {
        val before = readout()
        val deadline = SystemClock.elapsedRealtime() + 8000
        do {
            click(context.getString(descriptionRes))
            if (readout() != before) return
            SystemClock.sleep(100)
        } while (SystemClock.elapsedRealtime() < deadline)
        fail("Nudge never changed the hotspot readout")
    }

    private fun applyAndAwaitClose() {
        click(context.getString(R.string.cursor_editor_apply))
        val launched = checkNotNull(scenario)
        val deadline = SystemClock.elapsedRealtime() + 8000
        while (launched.state != Lifecycle.State.DESTROYED) {
            if (SystemClock.elapsedRealtime() > deadline) fail("Editor did not close after Apply")
            SystemClock.sleep(60)
        }
        scenario = null
        activity = null
    }

    private fun selectedAsset() = prefs.getString(CURSOR_ASSET_KEY, "").orEmpty()

    private fun near(expected: Float, actual: Float) = abs(expected - actual) < 1e-4f

    // ---- Tests ----

    @Test fun selectionIsADraftUntilApplyAndCancelWritesNothing() {
        val first = addEntry("Editor A", Color.RED, 0.25f, 0.75f)
        val second = addEntry("Editor B", Color.BLUE, 0.5f, 0.5f)
        assertEquals("Import must not select", "", selectedAsset())
        open()

        assertTrue("Built-in pointer starts selected", isSelected("Pointer"))
        click(tile(first.name))
        await("first entry selected") { isSelected(first.name) }
        assertEquals(readoutFor(first.hotX, first.hotY), readout())
        click(tile(second.name))
        await("second entry selected") { isSelected(second.name) && !isSelected(first.name) }
        assertEquals(readoutFor(second.hotX, second.hotY), readout())
        assertEquals("Selecting must not write before Apply", "", selectedAsset())

        click(context.getString(R.string.cursor_editor_cancel))
        val launched = checkNotNull(scenario)
        // ActivityScenario.state must not be read on the main thread, so poll from the test thread.
        val closeDeadline = SystemClock.elapsedRealtime() + 8000
        while (launched.state != Lifecycle.State.DESTROYED) {
            if (SystemClock.elapsedRealtime() > closeDeadline) fail("Editor did not close after Cancel")
            SystemClock.sleep(60)
        }
        scenario = null
        activity = null
        assertEquals("", selectedAsset())
        assertEquals(listOf(first, second).map { it.id }.toSet(), library.list().map { it.id }.toSet())
        assertEquals("Cancel keeps stored hotspots", second, library.list().first { it.id == second.id })
    }

    @Test fun hotspotNudgeApplyPersistsAndReopenShowsTheStoredStyle() {
        val entry = addEntry("Editor Nudge", Color.GREEN, 0.25f, 0.75f)
        val image = library.load(entry.id)
        open()

        click(tile(entry.name))
        await("entry selected") { isSelected(entry.name) }
        nudge(R.string.cursor_editor_nudge_right)
        nudge(R.string.cursor_editor_nudge_up)
        val expectedX = CursorEditorMath.nudge(entry.hotX, 1, image.width)
        val expectedY = CursorEditorMath.nudge(entry.hotY, -1, image.height)
        assertTrue(expectedX > entry.hotX && expectedY < entry.hotY)
        assertEquals(readoutFor(expectedX, expectedY), readout())

        // Size is part of the same draft.
        val targetSize = ui {
            val bar = byDescription(context.getString(R.string.cursor_editor_size_slider)) as SeekBar
            (bar.min + (bar.max - bar.min) / 2).also { bar.progress = it }
        }
        assertEquals("Nothing is stored before Apply", entry, library.list().single())
        assertEquals("", selectedAsset())

        applyAndAwaitClose()
        assertEquals(entry.id, selectedAsset())
        assertEquals(targetSize, prefs.getInt(IntSetting.CURSOR_SIZE_DP.key, -1))
        val stored = library.list().single()
        assertTrue("hotX ${stored.hotX} != $expectedX", near(expectedX, stored.hotX))
        assertTrue("hotY ${stored.hotY} != $expectedY", near(expectedY, stored.hotY))
        assertEquals(entry.name, stored.name)

        open()
        await("applied entry selected on reopen") { isSelected(entry.name) }
        assertEquals(readoutFor(stored.hotX, stored.hotY), readout())
        ui {
            val bar = byDescription(context.getString(R.string.cursor_editor_size_slider)) as SeekBar
            assertEquals(targetSize, bar.progress)
        }
        close()
    }

    @Test fun builtInSwitchingAppliesClearsAssetAndSurvivesReopen() {
        val entry = addEntry("Editor Built-in", Color.YELLOW, 0.5f, 0.5f)
        check(prefs.edit().putString(CURSOR_ASSET_KEY, entry.id).putBoolean(Flag.CURSOR_USE_POINTER_SHAPE.key, true).commit())
        open()
        await("stored custom entry selected") { isSelected(entry.name) }

        click(tile("Dot"))
        await("dot selected") { isSelected("Dot") && !isSelected(entry.name) }
        assertEquals("Switching is a draft", entry.id, selectedAsset())
        applyAndAwaitClose()
        assertEquals("", selectedAsset())
        assertEquals(false, prefs.getBoolean(Flag.CURSOR_USE_POINTER_SHAPE.key, true))
        assertEquals("Library entry survives switching to a built-in", entry, library.list().single())

        open()
        await("dot selected on reopen") { isSelected("Dot") && !isSelected("Pointer") }
        click(tile("Pointer"))
        await("pointer selected") { isSelected("Pointer") && !isSelected("Dot") }
        applyAndAwaitClose()
        assertEquals("", selectedAsset())
        assertEquals(true, prefs.getBoolean(Flag.CURSOR_USE_POINTER_SHAPE.key, false))

        open()
        await("pointer selected on reopen") { isSelected("Pointer") }
        close()
    }
}
