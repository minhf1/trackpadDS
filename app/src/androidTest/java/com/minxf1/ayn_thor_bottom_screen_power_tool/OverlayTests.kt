package com.minxf1.ayn_thor_bottom_screen_power_tool

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.view.Display
import android.view.InputDevice
import android.view.MotionEvent
import android.view.Surface
import android.view.View
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.view.inspector.WindowInspector
import android.widget.Button
import android.widget.ImageButton
import androidx.core.view.allViews
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.concurrent.FutureTask

/** Run via tools/device_tests.py. Never exercise a user's normal package. */
abstract class OverlayTests(private val profile: String) {
    protected val instrumentation = InstrumentationRegistry.getInstrumentation()
    protected val context: Context = instrumentation.targetContext
    protected val displays = context.getSystemService(DisplayManager::class.java)
    protected val prefs = context.getSharedPreferences(Stores.UI, Context.MODE_PRIVATE)
    protected lateinit var lower: Display
    protected var activity: ActivityScenario<MainActivity>? = null
        private set
    private val service get() = Intent(context, PointerService::class.java)

    protected fun <T> ui(block: () -> T): T {
        val task = FutureTask { block() }
        instrumentation.runOnMainSync(task)
        return task.get()
    }

    protected fun await(description: String, timeoutMs: Long = 8000, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        do {
            if (ui(condition)) return
            SystemClock.sleep(60)
        } while (SystemClock.elapsedRealtime() < deadline)
        fail("Timed out waiting for $description")
    }

    protected fun views(displayId: Int) = WindowInspector.getGlobalWindowViews()
        .asSequence().filter { it.isAttachedToWindow && it.display.displayId == displayId }
        .flatMap { it.allViews }

    protected fun pads() = views(lower.displayId).filterIsInstance<TrackpadView>().toList()
    protected fun button(control: ButtonArt) = views(lower.displayId).filterIsInstance<ImageButton>()
        .single { it.contentDescription == control.label }

    private fun hasStartLabel(label: String) = views(Display.DEFAULT_DISPLAY)
        .filterIsInstance<Button>().any { it.text.toString().equals(label, ignoreCase = true) }

    @Before fun prepare() {
        check(context.packageName == "com.example.ayn_thor_bottom_screen_power_tool.automation")
        check(InstrumentationRegistry.getArguments().getString("profile") == profile)
        check(Settings.canDrawOverlays(context)) { "Missing isolated test overlay permission" }
        lower = checkNotNull(context.secondaryDisplay()) { "A second display is required" }
        check(!PointerService.running.value)
        for (name in listOf(Stores.UI, Stores.POSITIONS, Stores.MIRROR, Stores.LEGACY_SIZES)) {
            check(context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit())
        }
        val options = ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY)
        activity = ActivityScenario.launch(MainActivity::class.java, options.toBundle())
        if (profile == "emulator") {
            activity!!.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
            await("emulator primary display rotation") {
                displays.getDisplay(Display.DEFAULT_DISPLAY).rotation == Surface.ROTATION_90
            }
        }
        await("upper settings screen") { hasStartLabel("Start Overlay") }
    }

    @After fun finish() {
        if (activity == null) return
        try {
            context.stopService(service)
            await("overlay shutdown") { !PointerService.running.value && pads().isEmpty() }
        } finally {
            activity?.close()
        }
    }

    protected fun start() {
        // The isolated APK can exercise the service without enabling accessibility on a real Thor.
        activity!!.onActivity { it.startForegroundService(service) }
        await("both pads and Stop button") {
            PointerService.running.value && pads().size == 2 &&
                pads().all { it.width > 0 } && hasStartLabel("Stop Overlay")
        }
    }

    @Test fun defaultLayoutAndStopRestart() {
        start()
        ui {
            val auto = button(Control.AUTO_CLICK)
            val lp = auto.layoutParams as LayoutParams
            val bounds = auto.context.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
            assertTrue("Auto-click out of bounds", lp.x >= 0 && lp.y >= 0 &&
                lp.x + lp.width <= bounds.width() && lp.y + lp.height <= bounds.height())
            assertTrue(button(Control.STOP).performClick())
        }
        await("lower Stop updates upper button") {
            !PointerService.running.value && pads().isEmpty() && hasStartLabel("Start Overlay")
        }
        start()
        ui { assertEquals(2, pads().size) }
    }

    @Test fun clickThroughSurvivesSettingsAndButtonRecreation() {
        start()
        fun View.touchable() = (rootView.layoutParams as LayoutParams).flags and LayoutParams.FLAG_NOT_TOUCHABLE == 0
        ui {
            assertTrue(button(Control.HIDE).performLongClick())
            assertTrue(pads().none { it.touchable() })
            prefs.edit().putBoolean(Flag.SHOW_NAV_BUTTONS.key, true).apply()
            assertTrue(pads().none { it.touchable() })
            assertFalse(button(Control.STOP).touchable())
            assertTrue(button(Control.HIDE).touchable())
            button(Control.HIDE).performLongClick()
            assertTrue(pads().all { it.touchable() })
            prefs.edit().putBoolean(Flag.SHOW_HIDE_BTN.key, false).apply()
            prefs.edit().putBoolean(Flag.SHOW_HIDE_BTN.key, true)
                .putBoolean(Flag.HIDE_FLOATING_DISABLE_COMPONENT.key, true).apply()
        }
        await("replacement hide control") {
            views(lower.displayId).count { it.contentDescription == Control.HIDE.label } == 1
        }
        ui {
            val eye = button(Control.HIDE)
            fun checkState(visible: Boolean, interactive: Boolean) {
                assertEquals(2, pads().size)
                for (pad in pads()) {
                    assertEquals(visible, pad.rootView.alpha > 0f)
                    assertEquals(interactive, pad.touchable())
                }
                assertEquals(visible, button(Control.CLICK).alpha > 0f)
                assertEquals(interactive, button(Control.CLICK).touchable())
                assertTrue(eye.alpha > 0f && eye.touchable())
            }
            checkState(visible = true, interactive = true)
            assertTrue(eye.performClick())
            checkState(visible = false, interactive = false)
            assertTrue(eye.performLongClick())
            checkState(visible = false, interactive = true)
            assertTrue(eye.performLongClick())
            checkState(visible = false, interactive = false)
            assertTrue(eye.performClick())
            checkState(visible = true, interactive = true)
        }
    }

    protected fun View.send(action: Int, x: Float, y: Float, down: Long) {
        val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
        try { dispatchTouchEvent(event) } finally { event.recycle() }
    }

    @Test fun bothPadsDriveOneCursorAndCancelDoesNotClick() {
        requireNoRealGestureDelivery()
        start()
        ui {
            assertEquals(Surface.ROTATION_90, displays.getDisplay(Display.DEFAULT_DISPLAY).rotation)
            PointerBus.set(200f, 200f)
            val sorted = pads().sortedBy { (it.rootView.layoutParams as LayoutParams).x }
            sorted.forEachIndexed { i, pad ->
                val time = SystemClock.uptimeMillis()
                pad.send(MotionEvent.ACTION_DOWN, 50f, 50f, time)
                pad.send(MotionEvent.ACTION_MOVE, if (i == 0) 90f else 50f, if (i == 0) 50f else 90f, time)
                pad.send(MotionEvent.ACTION_CANCEL, 50f, 50f, time)
            }
            assertEquals(380f, PointerBus.get().x, 0.1f)
            assertEquals(380f, PointerBus.get().y, 0.1f)
            button(Control.DRAG).performClick()
            val drag = button(Control.DRAG)
            val time = SystemClock.uptimeMillis()
            drag.send(MotionEvent.ACTION_DOWN, 20f, 20f, time)
            drag.send(MotionEvent.ACTION_CANCEL, 20f, 20f, time)
            assertTrue(prefs[Flag.DRAG_MODE_ENABLED])
        }
    }

    @Test fun blackoutKeepsBlindPadInputAndUpperRecovery() {
        start()
        ui { button(Control.LIGHT).performClick() }
        await("upper recovery bulb") { views(0).filterIsInstance<ImageButton>().any { it.rootView === it } }
        ui {
            assertEquals(0f, button(Control.MIRROR).alpha, 0f)
            assertTrue(pads().all { it.rootView.alpha == 0f })
            views(0).filterIsInstance<ImageButton>().single { it.rootView === it }.performClick()
            assertFalse(prefs[Flag.LIGHT_OVERLAY_ENABLED])
            assertEquals(1f, button(Control.MIRROR).alpha, 0f)
        }
    }

    @Test fun backupRoundTripAndInvalidSectionDoesNotPartiallyApply() {
        val file = File(context.cacheDir, "settings-test.json")
        val uri = Uri.fromFile(file)
        val backup = SettingsBackup(context)
        prefs.edit().putFloat(FloatSetting.CURSOR_SENSITIVITY.key, 3f).apply()
        backup.export(uri)
        prefs.edit().putFloat(FloatSetting.CURSOR_SENSITIVITY.key, 5f).apply()
        backup.restore(uri)
        assertEquals(3f, prefs[FloatSetting.CURSOR_SENSITIVITY], 0f)
        file.writeText("""{"ui_config":{"cursor_sensitivity":4},"floating_positions":{"pad_a_x":false}}""")
        assertThrows(IllegalArgumentException::class.java) { backup.restore(uri) }
        assertEquals(3f, prefs[FloatSetting.CURSOR_SENSITIVITY], 0f)
    }

    // ---- Gesture, visibility and click-through coverage. None of these need accessibility. ----

    protected fun View.windowTouchable() =
        (rootView.layoutParams as LayoutParams).flags and LayoutParams.FLAG_NOT_TOUCHABLE == 0

    protected class Finger(val id: Int, var x: Float, var y: Float)

    /** Physical-device safety: never inject pad gestures if a live accessibility service could tap the Thor. */
    protected fun requireNoRealGestureDelivery() {
        check(profile == "emulator" || PointerAccessibilityService.instance == null) {
            "Refusing to inject trackpad gestures while accessibility could deliver them to the physical Thor"
        }
    }

    protected fun TrackpadView.touch(action: Int, down: Long, index: Int, fingers: List<Finger>) {
        val properties = Array(fingers.size) { i ->
            MotionEvent.PointerProperties().apply { id = fingers[i].id; toolType = MotionEvent.TOOL_TYPE_FINGER }
        }
        val coordinates = Array(fingers.size) { i ->
            MotionEvent.PointerCoords().apply { x = fingers[i].x; y = fingers[i].y; pressure = 1f; size = 1f }
        }
        val masked = if (action == MotionEvent.ACTION_POINTER_DOWN || action == MotionEvent.ACTION_POINTER_UP) {
            action or (index shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
        } else action
        val event = MotionEvent.obtain(
            down, SystemClock.uptimeMillis(), masked, fingers.size, properties, coordinates,
            0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0
        )
        try { dispatchTouchEvent(event) } finally { event.recycle() }
    }

    /** Cursor delta for a raw pad movement, using the live primary rotation and sensitivity. */
    protected fun expectedCursorDelta(rawDx: Float, rawDy: Float): Pair<Float, Float> {
        val sensitivity = prefs[FloatSetting.CURSOR_SENSITIVITY]
        val rotation = displays.getDisplay(Display.DEFAULT_DISPLAY).rotation
        return RotationUtil.mapDeltaForRotation(rotation, rawDx * sensitivity, rawDy * sensitivity)
    }

    private fun twoFingerDrag(alwaysSwipe: Boolean, keepPosition: Boolean, primaryLiftsFirst: Boolean) {
        requireNoRealGestureDelivery()
        check(
            prefs.edit().putBoolean(Flag.ALWAYS_SWIPE_ENABLED.key, alwaysSwipe)
                .putBoolean(Flag.NO_RETURN_CURSOR_AFTER_DRAG.key, keepPosition).commit()
        )
        val label = "alwaysSwipe=$alwaysSwipe keep=$keepPosition primaryFirst=$primaryLiftsFirst"
        // Pads exist only while the service runs; start after the prefs so it reads them.
        start()
        ui {
            val pad = checkNotNull(pads().firstOrNull()) { "$label: no trackpad attached after start()" }
            val state = PointerBus.get()
            val originX = state.displayW / 2f
            val originY = state.displayH / 2f
            PointerBus.set(originX, originY)
            val a = Finger(0, 100f, 100f)
            val b = Finger(1, 200f, 200f)
            val time = SystemClock.uptimeMillis()
            pad.touch(MotionEvent.ACTION_DOWN, time, 0, listOf(a))
            assertFalse(label, PointerBus.getGhostCursor().active)
            pad.touch(MotionEvent.ACTION_POINTER_DOWN, time, 1, listOf(a, b))
            val ghost = PointerBus.getGhostCursor()
            assertEquals("$label ghost shows drag origin", !alwaysSwipe, ghost.active)
            if (!alwaysSwipe) {
                assertEquals(label, originX, ghost.x, 0.5f)
                assertEquals(label, originY, ghost.y, 0.5f)
            }
            a.x += 20f; a.y += 10f; b.x += 20f; b.y += 10f
            pad.touch(MotionEvent.ACTION_MOVE, time, 0, listOf(a, b))
            val (dx, dy) = expectedCursorDelta(40f, 20f)
            assertEquals("$label both fingers move the cursor", originX + dx, PointerBus.get().x, 0.5f)
            assertEquals(label, originY + dy, PointerBus.get().y, 0.5f)
            val remaining = if (primaryLiftsFirst) listOf(b) else listOf(a)
            pad.touch(MotionEvent.ACTION_POINTER_UP, time, if (primaryLiftsFirst) 0 else 1, listOf(a, b))
            assertFalse("$label ghost cleared on first lift", PointerBus.getGhostCursor().active)
            val stays = alwaysSwipe || keepPosition
            val expectedX = if (stays) originX + dx else originX
            val expectedY = if (stays) originY + dy else originY
            assertEquals("$label cursor after first lift", expectedX, PointerBus.get().x, 0.5f)
            assertEquals(label, expectedY, PointerBus.get().y, 0.5f)
            // The last finger has travelled well beyond the tap distance, so this release is not a click.
            pad.touch(MotionEvent.ACTION_UP, time, 0, remaining)
            assertFalse(label, PointerBus.getGhostCursor().active)
            assertEquals("$label cursor after final lift", expectedX, PointerBus.get().x, 0.5f)
            assertEquals(label, expectedY, PointerBus.get().y, 0.5f)
        }
    }

    @Test fun twoFingerDragReturnsCursorWhenSecondFingerLiftsFirst() = twoFingerDrag(false, false, false)
    @Test fun twoFingerDragReturnsCursorWhenFirstFingerLiftsFirst() = twoFingerDrag(false, false, true)
    @Test fun twoFingerDragKeepsCursorWhenNoReturnAndSecondFingerLiftsFirst() = twoFingerDrag(false, true, false)
    @Test fun twoFingerDragKeepsCursorWhenNoReturnAndFirstFingerLiftsFirst() = twoFingerDrag(false, true, true)
    @Test fun alwaysSwipeNeverReturnsCursorWhenSecondFingerLiftsFirst() = twoFingerDrag(true, false, false)
    @Test fun alwaysSwipeNeverReturnsCursorWhenFirstFingerLiftsFirst() = twoFingerDrag(true, false, true)

    @Test fun alwaysSwipeButtonTogglesTheSharedPreference() {
        start()
        ui {
            assertFalse(prefs[Flag.ALWAYS_SWIPE_ENABLED])
            button(Control.ALWAYS_SWIPE).performClick()
            assertTrue(prefs[Flag.ALWAYS_SWIPE_ENABLED])
            button(Control.ALWAYS_SWIPE).performClick()
            assertFalse(prefs[Flag.ALWAYS_SWIPE_ENABLED])
        }
    }

    @Test fun tapAndStationaryTouchLeaveCursorAndGhostUntouched() {
        requireNoRealGestureDelivery()
        start()
        ui {
            val pad = pads().first()
            PointerBus.set(300f, 300f)
            val finger = Finger(0, 80f, 80f)
            val time = SystemClock.uptimeMillis()
            pad.touch(MotionEvent.ACTION_DOWN, time, 0, listOf(finger))
            pad.touch(MotionEvent.ACTION_UP, time, 0, listOf(finger))
            assertEquals(300f, PointerBus.get().x, 0.01f)
            assertEquals(300f, PointerBus.get().y, 0.01f)
            assertFalse(PointerBus.getGhostCursor().active)
        }
    }

    @Test fun cancelAndThirdFingerEndTheDragAndTheNextGestureStartsClean() {
        requireNoRealGestureDelivery()
        start()
        ui {
            val pad = pads().first()
            val state = PointerBus.get()
            PointerBus.set(state.displayW / 2f, state.displayH / 2f)
            val a = Finger(0, 100f, 100f)
            val b = Finger(1, 200f, 200f)
            val c = Finger(2, 300f, 300f)
            val time = SystemClock.uptimeMillis()
            pad.touch(MotionEvent.ACTION_DOWN, time, 0, listOf(a))
            pad.touch(MotionEvent.ACTION_POINTER_DOWN, time, 1, listOf(a, b))
            assertTrue(PointerBus.getGhostCursor().active)
            pad.touch(MotionEvent.ACTION_CANCEL, time, 0, listOf(a, b))
            assertFalse("Cancel clears the ghost", PointerBus.getGhostCursor().active)

            pad.touch(MotionEvent.ACTION_DOWN, time, 0, listOf(a))
            pad.touch(MotionEvent.ACTION_POINTER_DOWN, time, 1, listOf(a, b))
            assertTrue(PointerBus.getGhostCursor().active)
            pad.touch(MotionEvent.ACTION_POINTER_DOWN, time, 2, listOf(a, b, c))
            assertFalse("A third finger abandons the drag", PointerBus.getGhostCursor().active)
            pad.touch(MotionEvent.ACTION_CANCEL, time, 0, listOf(a, b, c))

            val before = PointerBus.get()
            pad.touch(MotionEvent.ACTION_DOWN, time, 0, listOf(a))
            a.x += 10f
            pad.touch(MotionEvent.ACTION_MOVE, time, 0, listOf(a))
            pad.touch(MotionEvent.ACTION_CANCEL, time, 0, listOf(a))
            val (dx, dy) = expectedCursorDelta(10f, 0f)
            assertEquals(before.x + dx, PointerBus.get().x, 0.5f)
            assertEquals(before.y + dy, PointerBus.get().y, 0.5f)
        }
    }

    @Test fun freshInstallShowsOnlyDefaultControlsAndFollowsSettingChanges() {
        start()
        fun count(control: Control) = views(lower.displayId)
            .count { it is ImageButton && it.contentDescription == control.label }
        for (control in Control.entries) {
            val expected = if (control.available && control.setting.default) 1 else 0
            assertEquals(control.name, expected, ui { count(control) })
        }
        assertEquals(0, ui { count(Control.TASK_VIEW) })
        prefs.edit().putBoolean(Flag.SHOW_TASK_VIEW_BTN.key, true).putBoolean(Flag.SHOW_BACK_BTN.key, false).commit()
        await("task view added and back removed") { count(Control.TASK_VIEW) == 1 && count(Control.BACK) == 0 }
        prefs.edit().putBoolean(Flag.SHOW_TASK_VIEW_BTN.key, false).putBoolean(Flag.SHOW_BACK_BTN.key, true).commit()
        await("defaults restored without duplicates") { count(Control.TASK_VIEW) == 0 && count(Control.BACK) == 1 }
    }

    @Test fun blindBlackoutKeepsInputAndClickThroughStillRecovers() {
        start()
        ui { button(Control.LIGHT).performClick() }
        await("blackout") { prefs[Flag.LIGHT_OVERLAY_ENABLED] && pads().all { it.rootView.alpha == 0f } }
        ui {
            assertTrue("Blind pads keep input", pads().all { it.windowTouchable() })
            assertTrue(button(Control.HIDE).performLongClick())
        }
        await("click-through while dark") { pads().none { it.windowTouchable() } }
        ui {
            assertTrue(button(Control.HIDE).windowTouchable())
            assertFalse(button(Control.STOP).windowTouchable())
            views(0).filterIsInstance<ImageButton>().single { it.rootView === it }.performClick()
            assertFalse(prefs[Flag.LIGHT_OVERLAY_ENABLED])
        }
        await("lights restored") { button(Control.MIRROR).alpha == 1f }
        ui {
            assertTrue("Click-through survives lights returning", pads().none { it.windowTouchable() })
            assertTrue(button(Control.HIDE).performLongClick())
        }
        await("click-through cleared") { pads().all { it.windowTouchable() } }
    }

    @Test fun blackoutWithoutKeepControlsAndHiddenInputDisableCombine() {
        check(
            prefs.edit().putBoolean(Flag.LIGHT_OFF_KEEP_CONTROLS.key, false)
                .putBoolean(Flag.HIDE_FLOATING_DISABLE_COMPONENT.key, true).commit()
        )
        start()
        ui { button(Control.LIGHT).performClick() }
        await("blackout without blind input") { prefs[Flag.LIGHT_OVERLAY_ENABLED] }
        ui {
            assertTrue("Pads stay visible and usable", pads().all { it.rootView.alpha > 0f && it.windowTouchable() })
            button(Control.HIDE).performClick()
        }
        await("hidden disables pads") { pads().none { it.windowTouchable() } }
        ui {
            assertTrue(button(Control.HIDE).windowTouchable())
            button(Control.HIDE).performClick()
        }
        await("shown re-enables pads") { pads().all { it.windowTouchable() } }
    }

    private fun autoClickColor() = (button(Control.AUTO_CLICK).background as GradientDrawable).color!!.defaultColor

    @Test fun autoClickStopsWhenInputPassesThroughHidesOrItsControlDisappears() {
        requireNoRealGestureDelivery()
        start()
        requireNoRealGestureDelivery()
        val idle = ui { autoClickColor() }
        fun startAuto() {
            ui { button(Control.AUTO_CLICK).performClick() }
            await("auto-click active") { autoClickColor() != idle }
        }

        startAuto()
        ui { assertTrue(button(Control.HIDE).performLongClick()) }
        await("auto-click stops in manual click-through") { autoClickColor() == idle }
        ui {
            button(Control.AUTO_CLICK).performClick()
            assertEquals("Auto-click must not start during click-through", idle, autoClickColor())
            button(Control.HIDE).performLongClick()
        }
        await("click-through cleared") { pads().all { it.windowTouchable() } }
        ui { assertEquals("Auto-click must not resume by itself", idle, autoClickColor()) }

        startAuto()
        ui { button(Control.HIDE).performClick() }
        await("auto-click stops when hidden") { autoClickColor() == idle }
        ui { button(Control.HIDE).performClick() }
        await("shown again") { pads().all { it.windowTouchable() } }
        ui { assertEquals(idle, autoClickColor()) }

        check(prefs.edit().putBoolean(Flag.HIDE_FLOATING_DISABLE_COMPONENT.key, true).commit())
        startAuto()
        ui { button(Control.HIDE).performClick() }
        await("auto-click stops when hidden input is disabled") { autoClickColor() == idle }
        ui { button(Control.HIDE).performClick() }
        await("shown again with input restored") { pads().all { it.windowTouchable() } }

        startAuto()
        check(prefs.edit().putBoolean(Flag.SHOW_AUTO_CLICK_BTN.key, false).commit())
        await("auto-click button removed") {
            views(lower.displayId).none { it is ImageButton && it.contentDescription == Control.AUTO_CLICK.label }
        }
        check(prefs.edit().putBoolean(Flag.SHOW_AUTO_CLICK_BTN.key, true).commit())
        await("auto-click button recreated") {
            views(lower.displayId).count { it is ImageButton && it.contentDescription == Control.AUTO_CLICK.label } == 1
        }
        ui { assertEquals("A recreated control starts idle", idle, autoClickColor()) }
    }
}

class PhysicalThorTests : OverlayTests("device") {
    @Test fun thorDisplayRouting() {
        assertTrue(Build.MODEL.contains("Thor", ignoreCase = true))
        assertTrue(lower.isValid)
        assertNotEquals(Display.DEFAULT_DISPLAY, lower.displayId)
        start()
        ui {
            assertTrue(pads().all { it.display.displayId == lower.displayId })
            assertTrue(views(0).any { it is CursorDotView })
            assertFalse(views(lower.displayId).any { it is CursorDotView })
        }
    }
}
