package com.minxf1.ayn_thor_bottom_screen_power_tool

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.hardware.display.DisplayManager
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import android.util.TypedValue
import android.view.Display
import android.view.WindowManager.LayoutParams
import android.view.inspector.WindowInspector
import androidx.core.view.allViews
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.concurrent.FutureTask
import kotlin.math.abs
import kotlin.math.max

// Custom cursor coverage. Everything here runs only in the isolated automation package and never
// injects pad gestures, changes device settings or starts screen capture.

private const val AUTOMATION_PACKAGE = "com.example.ayn_thor_bottom_screen_power_tool.automation"

private fun requireIsolated(context: Context) = check(context.packageName == AUTOMATION_PACKAGE) {
    "Refusing to touch cursor state outside the isolated automation package"
}

/** Empties the isolated package's cursor library and preferences. */
private fun resetCursorState(context: Context) {
    requireIsolated(context)
    val library = CursorLibrary(context)
    for (entry in library.list()) library.delete(entry.id)
    for (name in listOf(Stores.UI, Stores.POSITIONS, Stores.MIRROR, Stores.LEGACY_SIZES)) {
        check(context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit())
    }
}

private object CursorFixtures {
    val RED = Color.rgb(255, 0, 0)
    val GREEN = Color.rgb(0, 255, 0)
    val BLUE = Color.rgb(0, 0, 255)
    val YELLOW = Color.rgb(255, 255, 0)

    /** Opaque PNG with four solid quadrants: top-left red, top-right green, bottom-left blue, bottom-right yellow. */
    fun png(context: Context, name: String, width: Int, height: Int): Uri {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint()
        val halfW = width / 2f
        val halfH = height / 2f
        fun quadrant(color: Int, l: Float, t: Float, r: Float, b: Float) {
            paint.color = color
            canvas.drawRect(l, t, r, b, paint)
        }
        quadrant(RED, 0f, 0f, halfW, halfH)
        quadrant(GREEN, halfW, 0f, width.toFloat(), halfH)
        quadrant(BLUE, 0f, halfH, halfW, height.toFloat())
        quadrant(YELLOW, halfW, halfH, width.toFloat(), height.toFloat())
        val file = File(context.cacheDir, name)
        file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        bitmap.recycle()
        return Uri.fromFile(file)
    }

    fun cleanup(context: Context) {
        context.cacheDir.listFiles { file -> file.name.startsWith("cursor_fixture_") }?.forEach { it.delete() }
    }
}

/** Runs on both profiles. Uses the real PointerService and its real primary-display cursor windows. */
class CursorOverlayTests {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val displays = context.getSystemService(DisplayManager::class.java)
    private val prefs = context.getSharedPreferences(Stores.UI, Context.MODE_PRIVATE)
    private val library by lazy { CursorLibrary(context) }
    private var activity: ActivityScenario<MainActivity>? = null
    private val service get() = Intent(context, PointerService::class.java)

    private fun <T> ui(block: () -> T): T {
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

    private fun cursors() = WindowInspector.getGlobalWindowViews().asSequence()
        .filter { it.isAttachedToWindow && it.display.displayId == Display.DEFAULT_DISPLAY }
        .flatMap { it.allViews }.filterIsInstance<CursorDotView>().toList()

    private val CursorDotView.params get() = rootView.layoutParams as LayoutParams

    private fun CursorDotView.sizePx(dp: Int) =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp.toFloat(), resources.displayMetrics)

    private fun CursorDotView.hasSize(dp: Int) = width > 0 && abs(width - sizePx(dp)) <= 1.5f && height == width

    private fun CursorDotView.hotspotNear(x: Float, y: Float) =
        abs(getHotspotX() - x) < 0.75f && abs(getHotspotY() - y) < 0.75f

    private fun CursorDotView.hotspotMatches(bitmap: Bitmap, entry: CursorEntry): Boolean {
        val rect = CursorGeometry.fit(width, height, bitmap.width, bitmap.height)
        return hotspotNear(rect.left + entry.hotX * rect.width, rect.top + entry.hotY * rect.height)
    }

    /** The window must sit so that its hotspot is on the point, within the integer truncation of the layout. */
    private fun CursorDotView.hotspotAt(x: Float, y: Float) =
        abs(params.x + getHotspotX() - x) <= 1.01f && abs(params.y + getHotspotY() - y) <= 1.01f

    private fun CursorDotView.snapshot(): Bitmap =
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { draw(Canvas(it)) }

    /** Draws the view into a bitmap and reads the pixel at a fraction of the fitted image rectangle. */
    private fun CursorDotView.pixel(bitmap: Bitmap, fx: Float, fy: Float): Int {
        val shot = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            draw(Canvas(shot))
            val rect = CursorGeometry.fit(width, height, bitmap.width, bitmap.height)
            return shot.getPixel(
                (rect.left + fx * rect.width).toInt().coerceIn(0, width - 1),
                (rect.top + fy * rect.height).toInt().coerceIn(0, height - 1),
            )
        } finally {
            shot.recycle()
        }
    }

    private fun near(expected: Int, actual: Int) = Color.alpha(actual) >= 250 &&
        abs(Color.red(expected) - Color.red(actual)) <= 6 &&
        abs(Color.green(expected) - Color.green(actual)) <= 6 &&
        abs(Color.blue(expected) - Color.blue(actual)) <= 6

    private fun CursorDotView.quadrants(bitmap: Bitmap) = listOf(
        0.25f to 0.25f, 0.75f to 0.25f, 0.25f to 0.75f, 0.75f to 0.75f,
    ).map { (fx, fy) -> pixel(bitmap, fx, fy) }

    @Before fun prepare() {
        requireIsolated(context)
        check(Settings.canDrawOverlays(context)) { "Missing isolated test overlay permission" }
        check(InstrumentationRegistry.getArguments().getString("profile") in setOf("emulator", "device"))
        checkNotNull(context.secondaryDisplay()) { "A second display is required" }
        check(displays.getDisplay(Display.DEFAULT_DISPLAY) != null)
        check(!PointerService.running.value)
        resetCursorState(context)
        PointerBus.clearGhostCursor()
        val options = ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY)
        activity = ActivityScenario.launch(MainActivity::class.java, options.toBundle())
    }

    @After fun finish() {
        if (activity == null) return
        try {
            PointerBus.clearGhostCursor()
            context.stopService(service)
            await("overlay shutdown") { !PointerService.running.value && cursors().isEmpty() }
        } finally {
            activity?.close()
            activity = null
            resetCursorState(context)
            CursorFixtures.cleanup(context)
        }
    }

    private fun start() {
        // The isolated APK can run the service without enabling accessibility on a real Thor.
        activity!!.onActivity { it.startForegroundService(service) }
        await("one sized cursor") { PointerService.running.value && cursors().singleOrNull()?.width.let { it != null && it > 0 } }
    }

    private class Fixture(val entry: CursorEntry, val bitmap: Bitmap)

    private fun importFixture(): Fixture {
        val uri = CursorFixtures.png(context, "cursor_fixture_overlay.png", 64, 32)
        val imported = library.importImage(uri, "Overlay fixture")
        assertEquals("Import must not select", "", prefs.getString(CURSOR_ASSET_KEY, "").orEmpty())
        val entry = imported.copy(hotX = 0.25f, hotY = 0.75f, tint = false)
        library.update(entry)
        val bitmap = library.load(entry.id)
        assertTrue(max(bitmap.width, bitmap.height) <= 512)
        return Fixture(entry, bitmap)
    }

    private fun runCustomCursorLifecycle(pointerShape: Boolean, deleteWhileActive: Boolean) {
        check(
            prefs.edit().putBoolean(Flag.CURSOR_USE_POINTER_SHAPE.key, pointerShape)
                .putInt(IntSetting.CURSOR_SIZE_DP.key, 96)
                .putInt(IntSetting.CURSOR_COLOR_R.key, 10)
                .putInt(IntSetting.CURSOR_COLOR_G.key, 20)
                .putInt(IntSetting.CURSOR_COLOR_B.key, 230).commit()
        )
        start()
        val builtIn = ui { cursors().single().let { Triple(it, it.getHotspotX(), it.getHotspotY()) } }
        val main = builtIn.first
        // The built-in reference is captured at the same 96 dp the custom image uses, so size
        // never explains a hotspot or pixel difference.
        assertTrue("Built-in cursor is 96 dp", ui { main.hasSize(96) })
        val builtInShot = ui { main.snapshot() }
        fun backToBuiltIn(description: String) {
            await(description) {
                main.isAttachedToWindow && main.hasSize(96) && main.hotspotNear(builtIn.second, builtIn.third) &&
                    main.hotspotAt(PointerBus.get().x, PointerBus.get().y)
            }
            // Fallback must draw the same pixels as the original built-in cursor.
            await("$description pixels") { main.snapshot().let { shot -> shot.sameAs(builtInShot).also { shot.recycle() } } }
        }

        // Switch from the old dot or pointer to the custom image while the service is running.
        val fixture = importFixture()
        var entry = fixture.entry
        val bitmap = fixture.bitmap
        check(prefs.edit().putString(CURSOR_ASSET_KEY, entry.id).commit())
        await("custom image, size and hotspot") {
            main.hasSize(96) && main.hotspotMatches(bitmap, entry) && main.hotspotAt(PointerBus.get().x, PointerBus.get().y)
        }
        assertNotEquals("Custom hotspot must differ from the built-in one", builtIn.second, ui { main.getHotspotX() })
        val original = listOf(CursorFixtures.RED, CursorFixtures.GREEN, CursorFixtures.BLUE, CursorFixtures.YELLOW)
        await("original pixels") { main.quadrants(bitmap).zip(original).all { (a, e) -> near(e, a) } }
        ui {
            val rect = CursorGeometry.fit(main.width, main.height, bitmap.width, bitmap.height)
            // Nothing, not even a built-in outline, is drawn outside the fitted image.
            val shot = Bitmap.createBitmap(main.width, main.height, Bitmap.Config.ARGB_8888)
            main.draw(Canvas(shot))
            assertTrue(rect.top >= 2f)
            assertEquals(0, Color.alpha(shot.getPixel(main.width / 2, (rect.top - 1f).toInt())))
            shot.recycle()
        }

        // Tint uses the configured cursor RGB; library updates reach the live cursor.
        entry = entry.copy(tint = true)
        library.update(entry)
        val tinted = Color.rgb(10, 20, 230)
        await("tinted pixels") { main.quadrants(bitmap).all { near(tinted, it) } }

        for (dp in listOf(12, 96)) {
            check(prefs.edit().putInt(IntSetting.CURSOR_SIZE_DP.key, dp).commit())
            await("size $dp dp") { main.hasSize(dp) && main.hotspotMatches(bitmap, entry) }
        }

        // The window hotspot lands on the point at both extreme corners and the center.
        val bus = PointerBus.get()
        val points = listOf(
            Triple(0f to 0f, 0f, 0f),
            Triple((bus.displayW - 1f) to (bus.displayH - 1f), 1f, 1f),
            Triple(bus.displayW / 2f to bus.displayH / 2f, 0.5f, 0.5f),
        )
        for ((point, hotX, hotY) in points) {
            entry = entry.copy(hotX = hotX, hotY = hotY)
            library.update(entry)
            PointerBus.set(point.first, point.second)
            await("hotspot ($hotX, $hotY) at $point") {
                val state = PointerBus.get()
                main.hotspotMatches(bitmap, entry) && main.hotspotAt(state.x, state.y)
            }
        }

        // The ghost cursor uses the same image and hotspot.
        val ghostX = bus.displayW / 4f
        val ghostY = bus.displayH / 4f
        PointerBus.setGhostCursor(ghostX, ghostY)
        await("ghost cursor") {
            val ghost = cursors().firstOrNull { it !== main }
            ghost != null && ghost.hasSize(96) && ghost.hotspotMatches(bitmap, entry) && ghost.hotspotAt(ghostX, ghostY)
        }
        ui {
            val ghost = cursors().first { it !== main }
            assertTrue("Ghost draws the custom image", Color.alpha(ghost.pixel(bitmap, 0.5f, 0.5f)) > 0)
        }
        PointerBus.clearGhostCursor()
        await("ghost removed") { cursors().size == 1 }

        if (deleteWhileActive) {
            library.delete(entry.id)
            assertTrue(library.list().none { it.id == entry.id })
            await("selection cleared") { prefs.getString(CURSOR_ASSET_KEY, "").isNullOrEmpty() }
            backToBuiltIn("built-in cursor after deleting the active image")
        } else {
            check(prefs.edit().putString(CURSOR_ASSET_KEY, "").commit())
            backToBuiltIn("built-in cursor after restoring default")
            assertTrue("Library entry survives restoring the default", library.list().any { it.id == entry.id })
        }
        assertEquals(1, ui { cursors().size })
        assertTrue(PointerService.running.value)
    }

    @Test fun customImageReplacesPointerWhileRunningThenRestoresDefault() = runCustomCursorLifecycle(true, false)
    @Test fun customImageReplacesDotWhileRunningThenRestoresDefault() = runCustomCursorLifecycle(false, false)
    @Test fun deletingTheActivePointerReplacementFallsBackWhileRunning() = runCustomCursorLifecycle(true, true)
    @Test fun deletingTheActiveDotReplacementFallsBackWhileRunning() = runCustomCursorLifecycle(false, true)

    @Test fun missingAssetIdFallsBackToTheBuiltInCursor() {
        start()
        val main = ui { cursors().single() }
        val hotX = ui { main.getHotspotX() }
        val hotY = ui { main.getHotspotY() }
        check(prefs.edit().putString(CURSOR_ASSET_KEY, "does-not-exist").commit())
        SystemClock.sleep(300)
        await("built-in hotspot kept") { main.isAttachedToWindow && main.hotspotNear(hotX, hotY) }
        assertTrue(PointerService.running.value)
    }
}
