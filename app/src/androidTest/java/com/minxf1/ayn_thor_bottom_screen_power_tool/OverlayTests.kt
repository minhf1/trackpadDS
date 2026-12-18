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
import android.view.ViewConfiguration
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

    private fun configureAllOverlayControls() {
        val editor = prefs.edit()
        Control.entries.forEach { editor.putBoolean(it.setting.key, true) }
        Pad.entries.forEach { editor.putBoolean(it.setting.key, true) }
        check(editor.putBoolean(Flag.NAV_BUTTONS_ENABLED.key, true)
            .putBoolean(Flag.DRAG_MODE_ENABLED.key, false)
            .putBoolean(Flag.ALWAYS_SWIPE_ENABLED.key, false)
            .putBoolean(Flag.HIDE_FLOATING_DISABLE_COMPONENT.key, false)
            .putBoolean(Flag.LIGHT_OVERLAY_ENABLED.key, false)
            .putInt(IntSetting.BUTTON_OPACITY.key, 100)
            .putInt(IntSetting.TRACKPAD_OPACITY.key, 100)
            .putInt(IntSetting.CURSOR_OPACITY.key, 100)
            .commit())
    }

    private fun attachedOverlayState() = OverlayStateChecks(
        views(lower.displayId).toList(), views(Display.DEFAULT_DISPLAY).toList()
    )

    @Test fun everyControlFollowsEyeVisibilityAndPassThroughIndependently() {
        configureAllOverlayControls()
        start()
        ui {
            val eye = button(Control.HIDE)
            val eyeOnly = setOf(Control.HIDE)
            attachedOverlayState().check("visible interactive")
            assertTrue(eye.performLongClick())
            attachedOverlayState().check("visible pass-through", interactive = false)
            assertTrue(eye.performClick())
            attachedOverlayState().check("hidden pass-through", false, false, eyeOnly)
            assertTrue(eye.performLongClick())
            attachedOverlayState().check("hidden interactive", false, true, eyeOnly)
            assertTrue(eye.performClick())
            attachedOverlayState().check("visible interactive restored")
            prefs.edit().putBoolean(Flag.HIDE_FLOATING_DISABLE_COMPONENT.key, true).apply()
            assertTrue(eye.performClick())
            attachedOverlayState().check("auto-disable eye tap", false, false, eyeOnly)
            assertTrue(eye.performLongClick())
            attachedOverlayState().check("auto-disable hidden hold override", false, true, eyeOnly)
            assertTrue(eye.performLongClick())
            attachedOverlayState().check("auto-disable hidden hold restored", false, false, eyeOnly)
            assertTrue(eye.performClick())
            attachedOverlayState().check("auto-disable show restores touch")
        }
    }

    @Test fun settingsRebuildPreservesCoverageForPadsHeadersAndControls() {
        configureAllOverlayControls()
        start()
        val eye = ui { button(Control.HIDE) }
        val rightClick = ui { button(Control.RIGHT_CLICK) }
        ui { assertTrue(button(Control.NAVIGATION).performClick()) }
        await("floating navigation removed") { views(lower.displayId).none { it.contentDescription == Control.STOP.label } }
        ui {
            attachedOverlayState().check("header navigation", navigation = false)
            assertTrue(button(Control.DRAG).performClick())
            attachedOverlayState().check("edit exposes handles and labels", navigation = false, editing = true)
            assertTrue(eye.performLongClick())
            attachedOverlayState().check("edit in pass-through", interactive = false, navigation = false, editing = true)
            prefs.edit().putBoolean(Flag.SHOW_TRACKPAD_LEFT.key, false)
                .putBoolean(Flag.SHOW_RIGHT_CLICK_BTN.key, false).apply()
        }
        await("right click detached") { !rightClick.isAttachedToWindow }
        ui {
            attachedOverlayState().check("settings removal during pass-through", interactive = false,
                navigation = false, editing = true, disabledPads = setOf("L"), removed = setOf(Control.RIGHT_CLICK))
            prefs.edit().putBoolean(Flag.SHOW_TRACKPAD_LEFT.key, true)
                .putBoolean(Flag.SHOW_TRACKPAD_RIGHT.key, false).apply()
            attachedOverlayState().check("other pad disabled during pass-through", interactive = false,
                navigation = false, editing = true, disabledPads = setOf("R"), removed = setOf(Control.RIGHT_CLICK))
            prefs.edit().putBoolean(Flag.SHOW_TRACKPAD_RIGHT.key, true)
                .putBoolean(Flag.SHOW_RIGHT_CLICK_BTN.key, true).apply()
        }
        await("right click reattached") { views(lower.displayId).any { it.contentDescription == Control.RIGHT_CLICK.label } }
        ui {
            assertNotSame("Right click window recreated", rightClick, button(Control.RIGHT_CLICK))
            attachedOverlayState().check("settings recreation during pass-through", interactive = false,
                navigation = false, editing = true)
            assertTrue(eye.performClick())
            attachedOverlayState().check("fully hidden with edit and nav off", false, false, setOf(Control.HIDE),
                navigation = false, editing = true)
            prefs.edit().putBoolean(Flag.SHOW_HIDE_BTN.key, false)
                .putBoolean(Flag.SHOW_NAV_BUTTONS.key, false)
                .putBoolean(Flag.SHOW_DRAG_BTN.key, false).apply()
        }
        val removed = setOf(Control.HIDE, Control.NAVIGATION, Control.DRAG)
        await("recovery buttons removed and navigation restored") {
            val labels = views(lower.displayId).map { it.contentDescription }.toSet()
            removed.none { it.label in labels } && Control.STOP.label in labels
        }
        ui {
            attachedOverlayState().check("recovery controls removed", removed = removed)
            prefs.edit().putBoolean(Flag.SHOW_HIDE_BTN.key, true)
                .putBoolean(Flag.NAV_BUTTONS_ENABLED.key, true)
                .putBoolean(Flag.DRAG_MODE_ENABLED.key, false)
                .putBoolean(Flag.SHOW_NAV_BUTTONS.key, true)
                .putBoolean(Flag.SHOW_DRAG_BTN.key, true)
                .putBoolean(Flag.HIDE_FLOATING_DISABLE_COMPONENT.key, true).apply()
        }
        await("recovery buttons recreated") {
            val labels = views(lower.displayId).map { it.contentDescription }.toSet()
            removed.all { it.label in labels }
        }
        ui {
            val replacement = button(Control.HIDE)
            assertNotSame("Eye window recreated", eye, replacement)
            attachedOverlayState().check("recovery controls recreated")
            assertTrue(replacement.performClick())
            attachedOverlayState().check("replacement auto-disable tap", false, false, setOf(Control.HIDE))
            assertTrue(replacement.performLongClick())
            attachedOverlayState().check("replacement hold override", false, true, setOf(Control.HIDE))
        }
    }

    @Test fun blackoutTracksRecoveryWindowsAndPreservesCursorAndGhost() {
        configureAllOverlayControls()
        prefs.edit().putBoolean(Flag.LIGHT_OFF_KEEP_CONTROLS.key, true)
            .putBoolean(Flag.LIGHT_OFF_HIDE_BOTTOM_BUTTON.key, true)
            .putBoolean(Flag.LIGHT_OFF_PRIMARY_BUTTON.key, true).apply()
        start()
        val primary = Display.DEFAULT_DISPLAY
        val cursor = ui { views(primary).filterIsInstance<CursorDotView>().single() }
        ui {
            assertTrue(button(Control.LIGHT).performClick())
            val state = PointerBus.get()
            PointerBus.set(state.displayW / 3f, state.displayH / 3f)
            PointerBus.setGhostCursor(state.displayW / 4f, state.displayH / 4f)
        }
        try {
            await("cursor and ghost visible in blackout") {
                val cursors = views(primary).filterIsInstance<CursorDotView>().toList()
                cursors.size == 2 && cursor in cursors && cursors.all { it.isShown && it.alpha > 0f }
            }
            val firstRecovery = ui {
                attachedOverlayState().check("blackout blind input", false, true, emptySet(), blackout = true, upperRecovery = true)
                views(primary).filterIsInstance<ImageButton>().single { it === it.rootView }.also {
                    prefs.edit().putBoolean(Flag.LIGHT_OFF_HIDE_BOTTOM_BUTTON.key, false).apply()
                }
            }
            await("upper bulb fully detached") { firstRecovery.parent == null && !firstRecovery.isAttachedToWindow }
            ui {
                attachedOverlayState().check("blackout lower recovery", false, true, setOf(Control.LIGHT), blackout = true)
                prefs.edit().putBoolean(Flag.LIGHT_OFF_KEEP_CONTROLS.key, false).apply()
                attachedOverlayState().check("blackout with controls visible", blackout = true)
                assertTrue(button(Control.DRAG).performClick())
                attachedOverlayState().check("blackout retains pad gestures during editing", editing = true, blackout = true)
                assertTrue(button(Control.DRAG).performClick())
                assertTrue(button(Control.HIDE).performLongClick())
                prefs.edit().putBoolean(Flag.LIGHT_OFF_KEEP_CONTROLS.key, true)
                    .putBoolean(Flag.LIGHT_OFF_HIDE_BOTTOM_BUTTON.key, true).apply()
                // Showing the lower bulb clears the upper-bulb preference in the settings UI.
                prefs.edit().putBoolean(Flag.LIGHT_OFF_PRIMARY_BUTTON.key, true).apply()
            }
            await("upper bulb reattached") { views(primary).any { it is ImageButton && it === it.rootView } }
            val recovered = ui {
                attachedOverlayState().check("blackout with pass-through", false, false, emptySet(),
                    blackout = true, upperRecovery = true)
                views(primary).filterIsInstance<ImageButton>().single { it === it.rootView }.also {
                    assertTrue(it.performClick())
                }
            }
            await("upper bulb removed after recovery") { recovered.parent == null && !recovered.isAttachedToWindow }
            ui {
                attachedOverlayState().check("upper recovery preserves pass-through", interactive = false)
                assertTrue(button(Control.HIDE).performLongClick())
                attachedOverlayState().check("blackout input restored")
            }
        } finally {
            PointerBus.clearGhostCursor()
        }
        await("ghost removed while main cursor stays attached") {
            views(primary).filterIsInstance<CursorDotView>().singleOrNull() === cursor
        }
        ui {
            assertTrue(button(Control.STOP).performClick())
        }
        await("all overlay windows removed") {
            !PointerService.running.value && (views(primary) + views(lower.displayId)).none {
                (it.layoutParams as? LayoutParams)?.type == LayoutParams.TYPE_APPLICATION_OVERLAY
            }
        }
    }

    private fun View.dispatchButtonEvent(action: Int, downTime: Long): Boolean {
        val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, width / 2f, height / 2f, 0)
        return try {
            dispatchTouchEvent(event)
        } finally {
            event.recycle()
        }
    }

    private fun holdEyeThroughTouchEvents() {
        val eye = ui { button(Control.HIDE) }
        val down = SystemClock.uptimeMillis()
        ui {
            assertTrue("Eye window must accept input", eye.windowTouchable())
            assertTrue("Eye consumed DOWN", eye.dispatchButtonEvent(MotionEvent.ACTION_DOWN, down))
        }
        // The long-press callback needs the main looper while the finger stays down.
        SystemClock.sleep(ViewConfiguration.getLongPressTimeout().toLong() + 150)
        ui { assertTrue("Eye consumed UP", eye.dispatchButtonEvent(MotionEvent.ACTION_UP, down)) }
    }

    @Test fun floatingButtonDownUsesDragHandlerOnlyWhileEditing() {
        configureAllOverlayControls()
        start()
        fun verifyDownAndCancel(editing: Boolean) {
            ui {
                for (control in Control.entries.filter { it.available }) {
                    val view = button(control)
                    val down = SystemClock.uptimeMillis()
                    assertTrue("${control.name} window accepts input", view.windowTouchable())
                    try {
                        assertTrue("${control.name} consumed DOWN", view.dispatchButtonEvent(MotionEvent.ACTION_DOWN, down))
                        assertEquals("${control.name} pressed state with editing=$editing", !editing, view.isPressed)
                    } finally {
                        view.dispatchButtonEvent(MotionEvent.ACTION_CANCEL, down)
                    }
                    assertFalse("${control.name} cleared pressed on cancel", view.isPressed)
                }
            }
        }
        verifyDownAndCancel(editing = false)
        holdEyeThroughTouchEvents()
        ui { assertTrue("Normal eye hold enables pass-through", pads().none { it.windowTouchable() }) }
        holdEyeThroughTouchEvents()
        ui {
            assertTrue("Second eye hold restores input", pads().all { it.windowTouchable() })
            prefs.edit().putBoolean(Flag.DRAG_MODE_ENABLED.key, true).apply()
        }
        verifyDownAndCancel(editing = true)
        holdEyeThroughTouchEvents()
        ui { assertTrue("Stationary edit hold is consumed by drag handler", pads().all { it.windowTouchable() }) }
    }

    @Test fun eyeCanRecoverInputWhenShowingDragRestoresEditingDuringPassThrough() {
        configureAllOverlayControls()
        start()
        fun tapDrag() {
            val drag = button(Control.DRAG)
            val down = SystemClock.uptimeMillis()
            assertTrue("Drag consumed DOWN", drag.dispatchButtonEvent(MotionEvent.ACTION_DOWN, down))
            assertTrue("Drag consumed UP", drag.dispatchButtonEvent(MotionEvent.ACTION_UP, down))
        }
        val originalDrag = ui {
            val drag = button(Control.DRAG)
            assertTrue("Drag initially accepts touch", drag.windowTouchable())
            assertTrue("Pad surfaces initially visible", pads().all { it.isShown })
            tapDrag()
            drag
        }
        await("Drag tap enables editing and hides pad surfaces") {
            prefs[Flag.DRAG_MODE_ENABLED] && pads().none { it.isShown }
        }
        ui { prefs.edit().putBoolean(Flag.SHOW_DRAG_BTN.key, false).apply() }
        await("Drag button detached after hiding it in settings") {
            originalDrag.parent == null && !originalDrag.isAttachedToWindow
        }
        ui {
            assertTrue("Hiding Drag retains its stored editing flag", prefs[Flag.DRAG_MODE_ENABLED])
            assertTrue("Hiding Drag suspends editing and restores pad surfaces",
                pads().all { it.isShown && it.windowTouchable() })
        }
        holdEyeThroughTouchEvents()
        ui {
            assertTrue("Eye hold engaged pass-through while editing was suspended", pads().none { it.windowTouchable() })
            prefs.edit().putBoolean(Flag.SHOW_DRAG_BTN.key, true).apply()
        }
        await("Drag button recreated after restoring it in settings") {
            views(lower.displayId).any { it.contentDescription == Control.DRAG.label }
        }
        ui {
            assertTrue("Stored editing flag was retained", prefs[Flag.DRAG_MODE_ENABLED])
            assertTrue("Showing Drag resumes editing and hides pad surfaces", pads().none { it.isShown })
            assertTrue("Showing Drag preserves pass-through", pads().none { it.windowTouchable() })
            assertFalse("Drag cannot exit editing during pass-through", button(Control.DRAG).windowTouchable())
        }
        holdEyeThroughTouchEvents()
        ui {
            assertTrue("Eye hold must restore access to Drag while editing", button(Control.DRAG).windowTouchable())
            tapDrag()
        }
        await("Drag tap exits editing and restores visible, interactive pads") {
            !prefs[Flag.DRAG_MODE_ENABLED] && pads().all { it.isShown && it.windowTouchable() }
        }
    }

    @Test fun opacityChangesPresentationWithoutChangingTouchability() {
        configureAllOverlayControls()
        start()
        ui {
            val eye = button(Control.HIDE)
            val buttons = Control.entries.filter { it.available }.associateWith { button(it) }
            val maximum = context.getSystemService(android.hardware.input.InputManager::class.java)
                .maximumObscuringOpacityForTouch
            val passiveBounds = (buttons.filterKeys { it != Control.HIDE }.values + pads().map { it.rootView })
                .associateWith {
                    val lp = it.layoutParams as LayoutParams
                    android.graphics.Rect(lp.x, lp.y, lp.x + lp.width, lp.y + lp.height)
                }
            // Each overlap is represented at a point formed from a pair of rectangle edges.
            val points = passiveBounds.values.flatMap { x -> passiveBounds.values.map { y -> x.left to y.top } }
            val caps = passiveBounds.mapValues { (_, bounds) ->
                val depth = points.filter { (x, y) -> bounds.contains(x, y) }.maxOf { (x, y) ->
                    passiveBounds.values.count { it.contains(x, y) }
                }
                (1.0 - Math.pow(1.0 - maximum.toDouble(), 1.0 / depth)).toFloat()
            }
            fun verifyOpacity(view: View, requested: Float, interactive: Boolean, imageAlpha: Int? = null) {
                val windowAlpha = (view.layoutParams as LayoutParams).alpha
                val label = "Opacity $requested, interactive=$interactive, view=${view.contentDescription ?: "pad"}"
                val cap = if (interactive) 1f else checkNotNull(caps[view])
                val expected = minOf(requested, cap)
                assertEquals("$label window alpha", if (interactive) 1f else expected, windowAlpha, 0.00001f)
                assertEquals("$label window touchability", interactive, view.windowTouchable())
                val windowAndView = windowAlpha * view.alpha
                if (view is ImageButton) {
                    val backgroundAlpha = (view.background as GradientDrawable).alpha
                    if (interactive) {
                        assertEquals("$label icon drawable alpha", imageAlpha, view.imageAlpha)
                        assertEquals("$label background drawable alpha", imageAlpha, backgroundAlpha)
                    }
                    assertEquals("$label effective icon alpha", expected, windowAndView * view.imageAlpha / 255f, 0.00001f)
                    assertEquals("$label effective background alpha", expected, windowAndView * backgroundAlpha / 255f, 0.00001f)
                    if (expected > 0f) {
                        assertTrue("$label icon remains drawn", view.isShown && windowAndView * view.imageAlpha > 0f)
                    }
                } else {
                    assertEquals("$label effective card alpha", expected, windowAndView, 0.00001f)
                    if (expected > 0f) assertTrue("$label card remains drawn", view.isShown && windowAndView > 0f)
                }
            }

            for (interactive in listOf(true, false)) {
                for (percent in listOf(0, 25, 100)) {
                    prefs.edit().putInt(IntSetting.BUTTON_OPACITY.key, percent)
                        .putInt(IntSetting.TRACKPAD_OPACITY.key, percent).apply()
                    val drawableAlpha = percent * 255 / 100
                    for ((control, icon) in buttons) {
                        verifyOpacity(icon, drawableAlpha / 255f, interactive || control == Control.HIDE, drawableAlpha)
                    }
                    for (pad in pads()) {
                        verifyOpacity(pad.rootView, percent / 100f, interactive)
                        for (header in pad.rootView.allViews.filterIsInstance<ImageButton>()) {
                            assertEquals("Header icon opacity", drawableAlpha, header.imageAlpha)
                            assertEquals("Header background opacity", drawableAlpha, (header.background as GradientDrawable).alpha)
                        }
                    }
                }
                assertTrue(eye.performLongClick())
            }
            assertTrue(button(Control.NAVIGATION).performClick())
        }
        await("floating navigation removed for header opacity test") {
            views(lower.displayId).none { it.contentDescription == Control.STOP.label }
        }
        ui {
            prefs.edit().putInt(IntSetting.BUTTON_OPACITY.key, 0).apply()
            val headers = pads().flatMap { it.rootView.allViews.filterIsInstance<ImageButton>().toList() }
            assertEquals(8, headers.size)
            assertTrue("Visible header rows remain interactive at zero button opacity",
                headers.all { it.isShown && it.hasOnClickListeners() && it.windowTouchable() })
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
