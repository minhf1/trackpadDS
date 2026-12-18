package com.minxf1.ayn_thor_bottom_screen_power_tool

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.KeyguardManager
import android.app.UiAutomation
import android.content.ComponentName
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class EmulatorTests : MirrorTests("emulator") {
    @Test fun thorProfile() {
        assertEquals(33, Build.VERSION.SDK_INT)
        val top = displays.getDisplay(0)
        for ((display, width) in listOf(top to 1920, lower to 1240)) {
            val metrics = android.util.DisplayMetrics()
            @Suppress("DEPRECATION")
            display.getRealMetrics(metrics)
            assertEquals(width, metrics.widthPixels)
            assertEquals(1080, metrics.heightPixels)
            assertEquals(369, metrics.densityDpi)
            assertEquals(android.view.Surface.ROTATION_90, display.rotation)
        }
    }

    @Test fun mirrorCancelRetryForwardAndExit() = verifyMirror()

    // ---- Real gesture delivery. A probe window on the upper display records what accessibility injects. ----

    private class TouchRecord(val action: Int, val xs: List<Float>, val ys: List<Float>, val time: Long) {
        val x get() = xs.first()
        val y get() = ys.first()
    }

    private val touches = CopyOnWriteArrayList<TouchRecord>()
    private var probe: View? = null

    private fun downs() = touches.count { it.action == MotionEvent.ACTION_DOWN }
    private fun ups() = touches.count { it.action == MotionEvent.ACTION_UP }

    private fun describeTouches() = touches.joinToString(prefix = "[", postfix = "]") {
        "${MotionEvent.actionToString(it.action)}@${it.xs.zip(it.ys).joinToString("/") { (x, y) -> "%.0f,%.0f".format(x, y) }}"
    }

    /** Like [await], but reports the probe's recorded touches and service state on timeout. */
    private fun awaitGesture(description: String, timeoutMs: Long = 5000, condition: () -> Boolean) {
        try {
            await(description, timeoutMs, condition)
        } catch (error: AssertionError) {
            throw AssertionError(
                "${error.message}; touches=${describeTouches()} downs=${downs()} ups=${ups()} " +
                    "accessibility=${PointerAccessibilityService.instance != null} " +
                    "cursor=${PointerBus.get().x},${PointerBus.get().y}", error
            )
        }
    }

    private fun addProbe() {
        ui {
            val displayContext = context.createDisplayContext(displays.getDisplay(Display.DEFAULT_DISPLAY))
        val view = View(displayContext)
        view.setOnTouchListener { _, event ->
            touches.add(
                TouchRecord(
                    event.actionMasked,
                    (0 until event.pointerCount).map { event.getRawX(it) },
                    (0 until event.pointerCount).map { event.getRawY(it) },
                    SystemClock.uptimeMillis()
                )
            )
            true
        }
        displayContext.getSystemService(WindowManager::class.java).addView(
            view,
            WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            )
        )
            probe = view
        }
        await("probe attached, laid out and shown on the upper display") {
            probe?.let { it.isAttachedToWindow && it.width > 0 && it.height > 0 && it.isShown } == true
        }
        syncInput()
    }

    @After fun removeProbe() {
        ui {
            probe?.let { it.context.getSystemService(WindowManager::class.java).removeViewImmediate(it) }
            probe = null
        }
    }

    private fun withGesturesObserved(block: () -> Unit) {
        val accessibility = enableAccessibility()
        try {
            start()
            await("accessibility and pointer service ready") {
                PointerAccessibilityService.instance != null && PointerService.instance != null
            }
            addProbe()
            touches.clear()
            block()
        } finally {
            removeProbe()
            runCatching { restoreAccessibility(accessibility) }
        }
    }

    @Test fun quickTapClicksAtCursorButSlowOrMovedTouchesDoNot() = withGesturesObserved {
        ui { PointerBus.set(700f, 400f) }
        val finger = Finger(0, 80f, 80f)
        ui {
            val time = SystemClock.uptimeMillis()
            pads().first().touch(MotionEvent.ACTION_DOWN, time, 0, listOf(finger))
            pads().first().touch(MotionEvent.ACTION_UP, time, 0, listOf(finger))
        }
        awaitGesture("tap delivered") { ups() == 1 }
        val down = touches.first { it.action == MotionEvent.ACTION_DOWN }
        assertEquals(700f, down.x, 2f)
        assertEquals(400f, down.y, 2f)
        SystemClock.sleep(600)
        assertEquals("A tap is exactly one click", 1, downs())

        touches.clear()
        var held = 0L
        ui {
            held = SystemClock.uptimeMillis()
            pads().first().touch(MotionEvent.ACTION_DOWN, held, 0, listOf(finger))
        }
        SystemClock.sleep(300)
        ui { pads().first().touch(MotionEvent.ACTION_UP, held, 0, listOf(finger)) }
        ui {
            val time = SystemClock.uptimeMillis()
            val mover = Finger(0, 80f, 80f)
            pads().first().touch(MotionEvent.ACTION_DOWN, time, 0, listOf(mover))
            mover.x += 60f
            pads().first().touch(MotionEvent.ACTION_MOVE, time, 0, listOf(mover))
            pads().first().touch(MotionEvent.ACTION_UP, time, 0, listOf(mover))
        }
        SystemClock.sleep(900)
        assertEquals("Slow or moved touches must not click", 0, downs())
    }

    private fun spread(record: TouchRecord) = abs(record.xs[1] - record.xs[0])

    @Test fun clickRightClickAndZoomButtonsDispatchGestures() = withGesturesObserved {
        ui { PointerBus.set(800f, 500f) }
        ui { button(Control.CLICK).performClick() }
        awaitGesture("left click") { ups() == 1 }
        assertEquals("one down; touches=${describeTouches()}", 1, downs())
        assertEquals(800f, touches.first().x, 2f)
        assertEquals(500f, touches.first().y, 2f)

        fun expectLongPress(description: String, action: () -> Unit) {
            touches.clear()
            ui { action() }
            awaitGesture(description) { ups() == 1 }
            val down = touches.first { it.action == MotionEvent.ACTION_DOWN }
            val up = touches.first { it.action == MotionEvent.ACTION_UP }
            assertTrue("$description lasted ${up.time - down.time} ms", up.time - down.time >= 400)
            assertEquals(800f, down.x, 2f)
        }
        expectLongPress("right-click button") { button(Control.RIGHT_CLICK).performClick() }
        expectLongPress("hold on click button") { assertTrue(button(Control.CLICK).performLongClick()) }

        check(prefs.edit().putBoolean(Flag.CLICK_HOLD_RIGHT_CLICK.key, false).commit())
        touches.clear()
        ui { button(Control.CLICK).performLongClick() }
        SystemClock.sleep(900)
        assertEquals("Hold-for-right-click disabled", 0, downs())

        for ((control, grows) in listOf(Control.ZOOM_IN to true, Control.ZOOM_OUT to false)) {
            awaitIdle("before ${control.name}")
            touches.clear()
            val cursor = ui { PointerBus.get() }
            val bounds = ui { displays.getDisplay(Display.DEFAULT_DISPLAY).let { d ->
                android.util.DisplayMetrics().also { @Suppress("DEPRECATION") d.getRealMetrics(it) }
            } }
            val plan = checkNotNull(
                GestureGeometry.pinchPlan(
                    cursor.x, cursor.y, bounds.widthPixels, bounds.heightPixels, grows,
                    prefs.getInt(IntSetting.ZOOM_GESTURE_STRENGTH_PCT.key, IntSetting.ZOOM_GESTURE_STRENGTH_PCT.default)
                )
            ) { "No pinch plan for the probe display" }
            ui { button(control).performClick() }
            awaitGesture("${control.name} gesture") { ups() >= 1 }
            awaitIdle("after ${control.name}")

            val expectedStart = plan.rightStartX - plan.leftStartX
            val expectedEnd = plan.rightEndX - plan.leftEndX
            val delta = expectedEnd - expectedStart
            val diagnostics = "${control.name} expected spread $expectedStart->$expectedEnd; ${describeSpreads()}"
            assertEquals("$diagnostics: one gesture, no leaked touches", 1, downs())
            // Pointer down/up transition samples are excluded; only delivered two-pointer MOVEs describe the motion.
            val moves = touches.filter { it.action == MotionEvent.ACTION_MOVE && it.xs.size == 2 }
            assertTrue("$diagnostics: needs multiple two-pointer moves", moves.size >= 2)
            val spreads = moves.map(::spread)
            val tolerance = 0.25f * abs(delta)
            assertEquals("$diagnostics: first move near start", expectedStart, spreads.first(), tolerance)
            assertEquals("$diagnostics: last move near destination", expectedEnd, spreads.last(), tolerance)
            assertTrue("$diagnostics: wrong direction", if (grows) spreads.last() > spreads.first() else spreads.last() < spreads.first())
            val direction = if (grows) 1f else -1f
            assertTrue("$diagnostics: spread must progress monotonically",
                spreads.zipWithNext().all { (a, b) -> (b - a) * direction >= -3f })
            assertTrue("$diagnostics: fingers share the plan's y",
                moves.all { m -> m.ys.all { abs(it - plan.y) < 3f } })
        }
    }

    private fun describeSpreads() = touches.joinToString(prefix = "captured=[", postfix = "]") {
        "${MotionEvent.actionToString(it.action)}:" +
            (if (it.xs.size == 2) "%.0f".format(spread(it)) else "n=${it.xs.size}")
    }

    /** Waits until no probe touch has arrived for a quiet period, so one gesture cannot leak into the next. */
    private fun awaitIdle(description: String) {
        var count = -1
        var stableSince = SystemClock.elapsedRealtime()
        val deadline = stableSince + 6000
        while (SystemClock.elapsedRealtime() < deadline) {
            if (touches.size != count) {
                count = touches.size
                stableSince = SystemClock.elapsedRealtime()
            } else if (SystemClock.elapsedRealtime() - stableSince >= 500) return
            SystemClock.sleep(50)
        }
        fail("Gesture input did not go idle $description; ${describeSpreads()}")
    }

    @Test fun autoClickRepeatsAtTheCursorAndStopsInClickThrough() = withGesturesObserved {
        ui { PointerBus.set(640f, 360f) }
        ui { button(Control.AUTO_CLICK).performClick() }
        awaitGesture("repeated auto-clicks", 8000) { downs() >= 3 }
        assertTrue(touches.filter { it.action == MotionEvent.ACTION_DOWN }.all {
            abs(it.x - 640f) < 2f && abs(it.y - 360f) < 2f
        })
        ui { assertTrue(button(Control.HIDE).performLongClick()) }
        SystemClock.sleep(500)
        val settled = downs()
        SystemClock.sleep(900)
        assertEquals("No click may arrive during click-through", settled, downs())
        ui { button(Control.HIDE).performLongClick() }
        SystemClock.sleep(900)
        assertEquals("Auto-click must not resume after click-through", settled, downs())
    }

    private fun heldDrag(alwaysSwipe: Boolean, keepPosition: Boolean, primaryLiftsFirst: Boolean) {
        val label = "alwaysSwipe=$alwaysSwipe keep=$keepPosition primaryFirst=$primaryLiftsFirst"
        check(
            prefs.edit().putBoolean(Flag.ALWAYS_SWIPE_ENABLED.key, alwaysSwipe)
                .putBoolean(Flag.NO_RETURN_CURSOR_AFTER_DRAG.key, keepPosition).commit()
        )
        touches.clear()
        ui { PointerBus.set(700f, 400f) }
        val a = Finger(0, 100f, 100f)
        val b = Finger(1, 200f, 200f)
        var time = 0L
        ui {
            time = SystemClock.uptimeMillis()
            pads().first().touch(MotionEvent.ACTION_DOWN, time, 0, listOf(a))
            pads().first().touch(MotionEvent.ACTION_POINTER_DOWN, time, 1, listOf(a, b))
        }
        repeat(8) {
            SystemClock.sleep(40)
            ui {
                a.x += 5f; a.y += 3f; b.x += 5f; b.y += 3f
                pads().first().touch(MotionEvent.ACTION_MOVE, time, 0, listOf(a, b))
            }
        }
        val (dx, dy) = expectedCursorDelta(80f, 48f)
        ui {
            pads().first().touch(MotionEvent.ACTION_POINTER_UP, time, if (primaryLiftsFirst) 0 else 1, listOf(a, b))
            pads().first().touch(MotionEvent.ACTION_UP, time, 0, listOf(if (primaryLiftsFirst) b else a))
        }
        awaitGesture("$label hold released", 6000) { ups() >= 1 }
        SystemClock.sleep(300)
        val down = touches.first { it.action == MotionEvent.ACTION_DOWN }
        val up = touches.last { it.action == MotionEvent.ACTION_UP }
        assertEquals("$label one held touch", 1, downs())
        assertEquals(label, 700f, down.x, 3f)
        assertEquals(label, 400f, down.y, 3f)
        assertEquals("$label release x", 700f + dx, up.x, 8f)
        assertEquals("$label release y", 400f + dy, up.y, 8f)
        val end = ui { PointerBus.get() }
        val stays = alwaysSwipe || keepPosition
        assertEquals(label, if (stays) 700f + dx else 700f, end.x, 0.5f)
        assertEquals(label, if (stays) 400f + dy else 400f, end.y, 0.5f)
        assertFalse(label, PointerBus.getGhostCursor().active)
    }

    @Test fun twoFingerAndAlwaysSwipeDragsDeliverOneHeldGestureForEveryLiftOrder() = withGesturesObserved {
        for (alwaysSwipe in listOf(false, true)) {
            for (keep in listOf(false, true)) {
                if (alwaysSwipe && keep) continue
                for (primaryFirst in listOf(false, true)) {
                    heldDrag(alwaysSwipe, keep, primaryFirst)
                    SystemClock.sleep(300)
                }
            }
        }
    }

    // ---- Permission, lifecycle and interruption coverage (dedicated emulator only). ----

    @Test fun accessibilityRevocationKeepsOverlaysAndDropsGesturesWithoutCrashing() {
        val first = enableAccessibility()
        try {
            start()
            disableAccessibility()
            ui {
                assertTrue(PointerService.running.value)
                val finger = Finger(0, 80f, 80f)
                val time = SystemClock.uptimeMillis()
                PointerBus.set(300f, 300f)
                pads().first().touch(MotionEvent.ACTION_DOWN, time, 0, listOf(finger))
                pads().first().touch(MotionEvent.ACTION_UP, time, 0, listOf(finger))
                button(Control.CLICK).performClick()
                button(Control.AUTO_CLICK).performClick()
                button(Control.AUTO_CLICK).performClick()
                assertEquals(2, pads().size)
            }
            enableAccessibility()
            assertNotNull(PointerAccessibilityService.instance)
        } finally {
            runCatching { restoreAccessibility(first) }
        }
    }

    @Test fun mirrorSessionCloseReentryAndServiceStopRestoreOverlaysEachTime() {
        val accessibility = enableAccessibility()
        try {
            start()
            val mirrorDisplayGone = { displays.displays.none { it.name == "mirror_primary" } }
            repeat(2) { round ->
                ui { button(Control.MIRROR).performClick() }
                consent(true)
                await("round $round mirror ready") {
                    PointerService.instance?.mirrorSession?.ready == true && pads().isEmpty() &&
                        displays.displays.any { it.name == "mirror_primary" }
                }
                if (round == 0) {
                    // A real close that also stops the projection, so no capture token leaks into round 1.
                    ui { PointerService.instance!!.mirrorSession!!.close(stopProjection = true) }
                    await("session close tears down capture and restores both pads") {
                        mirrorDisplayGone() && PointerService.instance?.mirrorSession == null && pads().size == 2 &&
                            views(lower.displayId).none { it is SurfaceView }
                    }
                }
            }
            context.stopService(Intent(context, PointerService::class.java))
            await("service stop during capture removes everything") {
                !PointerService.running.value && mirrorDisplayGone() && pads().isEmpty() &&
                    views(lower.displayId).none { it is SurfaceView }
            }
        } finally {
            runCatching { restoreAccessibility(accessibility) }
        }
    }

    @Test fun hiddenLegacyExitSettingWithDragEnabledStillExitsOnRealTouchTap() {
        check(prefs.edit().putBoolean(Flag.MIRROR_SHOW_TOGGLE.key, false)
            .putBoolean(Flag.MIRROR_SHOW_DRAG.key, true).commit())
        check(context.getSharedPreferences(Stores.MIRROR, android.content.Context.MODE_PRIVATE).edit()
            .putBoolean(MirrorConstants.Prefs.DRAG_ENABLED, true).commit())
        val accessibility = enableAccessibility()
        try {
            start()
            ui { button(Control.MIRROR).performClick() }
            consent(true)
            await("mirror ready with drag editing enabled") {
                PointerService.instance?.mirrorSession?.ready == true && pads().isEmpty()
            }
            val exit = ui { button(Control.MIRROR) }
            await("exit button laid out") { exit.isAttachedToWindow && exit.isShown && exit.width > 0 }
            val down = SystemClock.uptimeMillis()
            ui { exit.dispatchTouchEvent(MotionEvent.obtain(down, down, MotionEvent.ACTION_DOWN, exit.width / 2f, exit.height / 2f, 0)) }
            SystemClock.sleep(60)
            ui {
                exit.dispatchTouchEvent(MotionEvent.obtain(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, exit.width / 2f, exit.height / 2f, 0))
            }
            await("real tap on exit leaves mirror and restores both pads") {
                displays.displays.none { it.name == "mirror_primary" } &&
                    PointerService.instance?.mirrorSession == null && pads().size == 2
            }
        } finally {
            runCatching { restoreAccessibility(accessibility) }
        }
    }

    @Test fun lockAndUnlockDetachAndRestoreOverlaysWithoutDuplicates() {
        start()
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        val power = context.getSystemService(PowerManager::class.java)
        fun labels() = views(lower.displayId).filterIsInstance<ImageButton>()
            .mapNotNull { it.contentDescription?.toString() }.sorted().toList()
        val padsBefore = ui { pads().size }
        val labelsBefore = ui { labels() }
        val cursorsBefore = ui { views(Display.DEFAULT_DISPLAY).count { it is CursorDotView } }
        try {
            mirrorShell("input keyevent KEYCODE_SLEEP")
            await("screen off", 10000) { !power.isInteractive }
            SystemClock.sleep(1500)
            if (ui { keyguard.isKeyguardLocked }) await("overlays detached while locked", 10000) { pads().isEmpty() }
        } finally {
            mirrorShell("input keyevent KEYCODE_WAKEUP")
            mirrorShell("wm dismiss-keyguard")
        }
        await("interactive and unlocked", 15000) { power.isInteractive && !keyguard.isKeyguardLocked }
        await("overlays restored", 10000) { pads().size == padsBefore && pads().all { it.width > 0 } }
        await("service ready after unlock") { PointerService.running.value && PointerService.instance != null }
        SystemClock.sleep(500)
        ui {
            assertEquals("No duplicate pads after unlock", padsBefore, pads().size)
            assertEquals("No duplicate or missing controls after unlock", labelsBefore, labels())
            assertEquals("No duplicate cursors after unlock", cursorsBefore,
                views(Display.DEFAULT_DISPLAY).count { it is CursorDotView })
        }
    }
}

class PhysicalThorMirrorTests : MirrorTests("device") {
    @Test fun mirrorCancelRetryForwardAndExit() = verifyMirror()
}

abstract class MirrorTests(private val mirrorProfile: String) : OverlayTests(mirrorProfile) {
    private val physical get() = mirrorProfile == "device"
    private val automation get() =
        instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)

    /**
     * Public-API sync so a freshly added window is the dispatch target for injected gestures:
     * wait for two rendered frames on the main thread, then for the instrumentation to go idle.
     */
    protected fun syncInput() {
        val frames = java.util.concurrent.CountDownLatch(2)
        Handler(Looper.getMainLooper()).post {
            val choreographer = android.view.Choreographer.getInstance()
            choreographer.postFrameCallback {
                frames.countDown()
                choreographer.postFrameCallback { frames.countDown() }
            }
        }
        assertTrue("No frames rendered while syncing input", frames.await(3, TimeUnit.SECONDS))
        instrumentation.waitForIdleSync()
    }

    protected fun mirrorShell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command))
            .bufferedReader().use { it.readText().trim() }

    private fun settings(command: String) = mirrorShell("settings --user current $command")

    // ---- Isolated accessibility service control, always restored by the caller. ----

    protected class AccessibilitySnapshot(val services: String, val enabled: String, val hadComponent: Boolean)

    private val servicesKey = "enabled_accessibility_services"
    private val component get() = ComponentName(context, PointerAccessibilityService::class.java).flattenToString()

    private fun currentServices() = settings("get secure $servicesKey").takeUnless { it == "null" }.orEmpty()
        .split(':').filter { it.isNotEmpty() }

    protected fun enableAccessibility(): AccessibilitySnapshot {
        val services = currentServices()
        val snapshot = AccessibilitySnapshot(
            settings("get secure $servicesKey"), settings("get secure accessibility_enabled"), component in services
        )
        val enabled = (services + component).distinct().joinToString(":")
        check(enabled.none { it.isWhitespace() })
        if (!snapshot.hadComponent) settings("put secure $servicesKey $enabled")
        settings("put secure accessibility_enabled 1")
        check(enabled == settings("get secure $servicesKey")) { "Could not enable the isolated accessibility service" }
        assertEquals("1", settings("get secure accessibility_enabled"))
        await("test accessibility service") { PointerAccessibilityService.instance != null }
        return snapshot
    }

    protected fun disableAccessibility() {
        val remaining = currentServices().filter { it != component }
        if (remaining.isEmpty()) settings("delete secure $servicesKey")
        else settings("put secure $servicesKey ${remaining.joinToString(":")}")
        await("accessibility service disconnected", 10000) { PointerAccessibilityService.instance == null }
    }

    protected fun restoreAccessibility(snapshot: AccessibilitySnapshot) {
        fun write(key: String, value: String) =
            if (value == "null") settings("delete secure $key") else settings("put secure $key $value")
        write(servicesKey, snapshot.services)
        write("accessibility_enabled", snapshot.enabled)
        if (!snapshot.hadComponent) {
            await("test accessibility service disconnected", 10000) { PointerAccessibilityService.instance == null }
        }
    }

    protected fun consent(accept: Boolean) {
        check(!accept || !physical)
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
                AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        val label = context.applicationInfo.loadLabel(context.packageManager).toString()
        val text = if (accept) "Start now" else "Cancel"
        val deadline = SystemClock.elapsedRealtime() + 8000
        val seen = linkedSetOf<String>()
        while (SystemClock.elapsedRealtime() < deadline) {
            val windows = automation.getWindowsOnAllDisplays()
            val roots = (0 until windows.size()).flatMap { index ->
                windows.valueAt(index).mapNotNull { it.root }
            } + listOfNotNull(automation.rootInActiveWindow)
            for (root in roots) {
                val packageName = root.packageName?.toString() ?: continue
                if (packageName != "com.android.systemui") continue
                val buttons = sequenceOf("android:id/button1", "android:id/button2", "android:id/button3")
                    .flatMap { root.findAccessibilityNodeInfosByViewId(it).asSequence() }
                    .plus(sequenceOf("Start now", "Cancel").flatMap { candidate ->
                        root.findAccessibilityNodeInfosByText(candidate).asSequence().filter {
                            it.className == "android.widget.Button" && it.text?.toString() == candidate
                        }
                    }).filter { it.isVisibleToUser && it.isClickable }.toList()
                val hasLabel = root.findAccessibilityNodeInfosByText(label).isNotEmpty()
                if (!hasLabel) continue
                seen.add("$packageName buttons=${buttons.map { it.viewIdResourceName }.distinct()}")
                val positive = buttons.firstOrNull {
                    it.viewIdResourceName == "android:id/button1" &&
                        (!physical || it.text?.toString().equals("Start now", ignoreCase = true))
                }
                val action = if (accept) positive?.takeIf {
                    it.text?.toString().equals("Start now", ignoreCase = true)
                } else buttons.firstOrNull {
                    it.viewIdResourceName == "android:id/button2" ||
                        it.text?.toString().equals("Cancel", ignoreCase = true)
                }
                if (physical && positive == null) continue
                if (action?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) return
                if (!accept && positive != null &&
                    (!physical || root.window?.isFocused == true) &&
                    automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)) return
            }
            SystemClock.sleep(150)
        }
        fail("Could not select $text in capture permission dialog. Observed System UI: ${seen.take(12)}")
    }

    protected fun verifyMirror() {
        val arguments = InstrumentationRegistry.getArguments()
        check(arguments.getString("profile") == mirrorProfile)
        val emulatorHardware = Build.HARDWARE.startsWith("ranchu") || Build.HARDWARE.startsWith("goldfish")
        if (physical) {
            check(arguments.getString("mirror") == "true")
            check(!emulatorHardware && Build.MODEL.contains("Thor", ignoreCase = true))
            val projection = mirrorShell("dumpsys media_projection")
            check(projection.lineSequence().any { it.trim() == "null" }) {
                "End any active screen capture before running the Thor mirror test"
            }
        } else {
            check(Build.VERSION.SDK_INT == 33 && emulatorHardware)
        }
        val enduranceSeconds = arguments.getString("enduranceSeconds")?.toIntOrNull() ?: 0
        val accessibility = enableAccessibility()
        try {
            verifyMirrorSteps(enduranceSeconds)
        } finally {
            // Leave the target's accessibility settings as found, even after a failure.
            runCatching { restoreAccessibility(accessibility) }
        }
    }

    private fun verifyMirrorSteps(enduranceSeconds: Int) {
        if (!physical) {
            val settings = prefs.edit().putBoolean(Flag.MIRROR_RENDER_CLICK.key, true)
            for (control in MirrorControl.entries) {
                settings.putBoolean(control.setting.key, control != MirrorControl.EXIT)
            }
            assertTrue(settings.commit())
        }
        start()
        ui {
            button(Control.LIGHT).performClick()
            button(Control.MIRROR).performClick()
        }
        consent(false)
        await("return after denial") {
            views(0).any { it is TextView && it.text == "Buttons" && it.isShown && it.hasWindowFocus() }
        }
        ui {
            assertTrue(prefs[Flag.LIGHT_OVERLAY_ENABLED])
            assertNull(PointerService.instance?.mirrorSession)
            button(Control.LIGHT).performClick()
            button(Control.MIRROR).performClick()
        }
        if (!physical) consent(true)
        await("mirror surface and virtual display after capture consent", if (physical) 120000 else 8000) {
            PointerService.instance?.mirrorSession?.ready == true && pads().isEmpty() &&
                displays.displays.any { it.name == "mirror_primary" }
        }
        if (!physical) {
            ui { verifyMirrorControls() }
            await("mirror edit mode enabled") { mirrorEditing() }
            ui { verifyMirrorControlsWhileEditing() }
            await("mirror edit mode disabled") { !mirrorEditing() }
        }
        verifyLiveFrames(enduranceSeconds)
        verifyMirrorCrop()
        if (!physical) {
            // Window roots enter WindowInspector after a layout pass. Create the passive windows
            // before the tap so we can inspect the indicator during its short visible interval.
            ui { checkNotNull(PointerService.instance).updateMirrorTouch(0f, 0f, active = false) }
            await("mirror feedback windows attached and idle") {
                val feedback = applicationOverlays(Display.DEFAULT_DISPLAY)
                feedback.size == 2 && feedback.all { it.alpha == 0f }
            }
        }
        activity!!.onActivity { currentActivity ->
            val surface = views(lower.displayId).filterIsInstance<SurfaceView>().single()
            val header = views(0).filterIsInstance<TextView>().single { it.text == "Buttons" && it.isShown }
            assertFalse("Buttons must start collapsed", buttonsExpanded())
            if (physical) {
                check(header.rootView === currentActivity.window.decorView &&
                    header.windowVisibility == View.VISIBLE && header.getGlobalVisibleRect(Rect()) &&
                    currentActivity.lifecycle.currentState == Lifecycle.State.RESUMED)
            }
            val location = IntArray(2)
            header.getLocationOnScreen(location)
            val bounds = header.context.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
            val y = (location[1] + header.height / 2f) * surface.height / bounds.height()
            surface.getLocationOnScreen(location)
            val time = SystemClock.uptimeMillis()
            // Dispatch locally but preserve screen-space raw coordinates for cast mapping.
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(time, SystemClock.uptimeMillis(), action,
                    location[0] + surface.width / 2f, location[1] + y, 0)
                event.offsetLocation(-location[0].toFloat(), -location[1].toFloat())
                try {
                    val consumed = surface.dispatchTouchEvent(event)
                    if (!physical) assertTrue("Mirror surface consumed action $action", consumed)
                    if (!physical && action == MotionEvent.ACTION_DOWN) verifyMirrorFeedback()
                } finally {
                    event.recycle()
                }
            }
        }
        await("mirrored tap expands Buttons") {
            buttonsExpanded()
        }
        ui {
            if (physical) button(Control.MIRROR).performClick()
            else tapMirrorButton(MirrorControl.DRAG)
        }
        if (!physical) {
            await("mirror edit mode re-enabled") { mirrorEditing() }
            ui { tapMirrorButton(MirrorControl.EXIT) }
        }
        await("exit removes virtual display and restores both pads") {
            displays.displays.none { it.name == "mirror_primary" } &&
                PointerService.instance?.mirrorSession == null && pads().size == 2
        }
    }

    private fun verifyMirrorCrop() {
        val scenario = checkNotNull(activity)
        lateinit var target: View
        val taps = java.util.concurrent.CopyOnWriteArrayList<Pair<Float, Float>>()
        val moves = java.util.concurrent.CopyOnWriteArrayList<Pair<Float, Float>>()
        scenario.onActivity { owner ->
            target = object : View(owner) {
                override fun onDraw(canvas: android.graphics.Canvas) {
                    canvas.drawColor(Color.RED)
                    canvas.drawRect(width * .55f, 0f, width.toFloat(), height * .5f,
                        android.graphics.Paint().apply { color = Color.GREEN })
                }
            }.apply {
                setOnTouchListener { _, e ->
                    if (e.actionMasked == MotionEvent.ACTION_DOWN) taps.add(e.rawX to e.rawY)
                    if (e.actionMasked == MotionEvent.ACTION_MOVE) moves.add(e.rawX to e.rawY)
                    true
                }
            }
            owner.findViewById<FrameLayout>(android.R.id.content).addView(target)
        }
        fun surface() = views(lower.displayId).filterIsInstance<SurfaceView>().single { it.isShown }
        fun cropButton() = views(lower.displayId).filterIsInstance<android.widget.ImageButton>()
            .single { it.contentDescription == MirrorControl.CROP.control.label }
        fun panel() = views(lower.displayId).filterIsInstance<MirrorCropEditor>().singleOrNull()
        val input = "input -d ${lower.displayId}"
        fun send(command: String) {
            if (physical) ui {
                check(surface().isShown && surface().display.displayId == lower.displayId &&
                    surface().windowVisibility == View.VISIBLE && target.isShown &&
                    target.windowVisibility == View.VISIBLE && PointerService.instance?.mirrorSession?.ready == true) {
                    "The isolated mirror and test target must remain visible"
                }
            }
            mirrorShell("$input $command")
        }
        fun arrangePanel() = views(lower.displayId).filterIsInstance<MirrorArrangement>().singleOrNull()
        fun settled() = PointerService.instance?.mirrorSession?.ready == true &&
            !surface().isLayoutRequested && surface().width > 0
        fun open() {
            val center = ui {
                val button = cropButton()
                val pos = IntArray(2)
                button.getLocationOnScreen(pos)
                "${pos[0] + button.width / 2} ${pos[1] + button.height / 2}"
            }
            send("tap $center")
            await("crop editor or placement") {
                ((panel()?.width ?: 0) > 0 || (arrangePanel()?.width ?: 0) > 0) && settled()
            }
        }
        fun action(text: String) {
            ui {
                val button = views(lower.displayId).filterIsInstance<android.widget.Button>().single { it.text == text }
                assertTrue(button.performClick())
            }
            await("capture after $text") { settled() }
        }
        fun point(x: Float, y: Float): String = ui {
            val viewport = surface().parent as View
            val pos = IntArray(2)
            viewport.getLocationOnScreen(pos)
            "${(pos[0]+viewport.width*x).toInt()} ${(pos[1]+viewport.height*y).toInt()}"
        }
        try {
            open()
            send("swipe ${point(.1f,.2f)} ${point(.6f,.8f)} 350")
            assertTrue("Selecting a crop must not touch the source app", taps.isEmpty())
            action("Place")
            action("Lock")
            await("off-center crop locked") { panel() == null && cropButton().isSelected &&
                surface().scaleX > 1.4f && !surface().isLayoutRequested }
            send("tap ${point(.5f,.5f)}")
            await("crop center delivered") { taps.isNotEmpty() }
            val bounds = target.context.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
            assertEquals(bounds.width() * .35f, taps.single().first, 8f)
            assertEquals(bounds.height() * .5f, taps.single().second, 8f)
            send("swipe ${point(.3f,.4f)} ${point(.7f,.6f)} 550")
            await("cropped swipe reaches upper display") {
                taps.size >= 2 && moves.any { it.first > bounds.width() * .41f }
            }
            assertEquals(bounds.width() * .25f, taps[1].first, 8f)
            assertEquals(bounds.height() * .44f, taps[1].second, 8f)
            assertTrue(moves.all { it.first in bounds.width() * .24f..bounds.width() * .46f })
            open()
            action("Cancel")
            await("cancel restores crop") { cropButton().isSelected && surface().scaleX > 1.4f }
            open()
            action("Edit")
            ui { views(lower.displayId).filterIsInstance<android.widget.CheckBox>().single().performClick() }
            action("Place")
            action("Lock")
            await("fit fills both dimensions") {
                val viewport = surface().parent as View
                val root = viewport.parent as View
                viewport.width == root.width && viewport.height == root.height
            }
            open()
            action("+ Add")
            send("swipe ${point(.55f,.15f)} ${point(.9f,.55f)} 350")
            action("Place")
            await("two live regions") { arrangePanel()?.draft?.size == 2 && surface() is MirrorMosaic }
            send("swipe ${point(.5f,.5f)} ${point(.69f,.5f)} 300")
            await("second region moved") { (arrangePanel()?.draft?.last()?.cx ?: 0f) > .65f }
            action("Lock")
            await("locked arrangement") { arrangePanel() == null && surface() is MirrorMosaic }
            val mosaic = ui { surface() }
            val handler = Handler(Looper.getMainLooper())
            var colors = emptyList<Int>()
            fun correctColors() = colors.size == 2 &&
                Color.red(colors[0]) > 200 && Color.green(colors[1]) > 200 &&
                Color.green(colors[0]) < 50 && Color.red(colors[1]) < 50
            val deadline = SystemClock.elapsedRealtime() + 7000
            do {
                val pixels = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
                val done = java.util.concurrent.CountDownLatch(1)
                PixelCopy.request(mosaic, pixels, { result ->
                    if (result == PixelCopy.SUCCESS) colors = listOf(pixels.getPixel(20, 50), pixels.getPixel(69, 50))
                    done.countDown()
                }, handler)
                check(done.await(2, TimeUnit.SECONDS))
                pixels.recycle()
                if (correctColors()) break
                SystemClock.sleep(100)
            } while (SystemClock.elapsedRealtime() < deadline)
            assertTrue("Composed regions must show red and green, got $colors", correctColors())
            val before = taps.size
            send("tap ${point(.69f,.5f)}")
            await("top region receives tap") { taps.size > before }
            assertEquals(bounds.width() * .725f, taps.last().first, 14f)
            assertEquals(bounds.height() * .35f, taps.last().second, 14f)
            send("tap ${point(.2f,.5f)}")
            await("back region receives separate tap") { taps.size > before + 1 }
            assertTrue(taps.last().first < bounds.width() * .3f)
            open()
            val corner = ui {
                val draft = arrangePanel()!!.draft
                val view = surface()
                val tile = MirrorBoard(view.width, view.height, bounds.width(), bounds.height()).place(draft.last())
                val r = tile.frame
                (r.left + r.width - 8) / view.width to (r.top + r.height - 8) / view.height
            }
            val grip = point(corner.first, corner.second)
            send("swipe $grip ${point(.8f, .59f)} 300")
            await("corner resize from $grip") { (arrangePanel()?.draft?.last()?.scale ?: 1f) < .45f }
            action("Next")
            action("Next")
            action("Remove")
            action("Reset")
            action("Lock")
            await("original mirror restored") { !cropButton().isSelected && surface().scaleX == 1f &&
                !surface().isLayoutRequested && !context.getSharedPreferences(Stores.MIRROR, android.content.Context.MODE_PRIVATE)
                    .contains(MirrorConstants.Prefs.REGION) }
        } finally {
            scenario.onActivity { (target.parent as? android.view.ViewGroup)?.removeView(target) }
        }
    }

    private fun mirrorEditing(): Boolean =
        context.getSharedPreferences(Stores.MIRROR, android.content.Context.MODE_PRIVATE)
            .getBoolean(MirrorConstants.Prefs.DRAG_ENABLED, false)

    private fun applicationOverlays(displayId: Int) = views(displayId).filter {
        it.rootView === it &&
            (it.layoutParams as? WindowManager.LayoutParams)?.type ==
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
    }.toList()

    private fun verifyMirrorControls() {
        assertTrue("Lower floating windows detached", applicationOverlays(lower.displayId).isEmpty())
        assertTrue("Upper cursor windows detached", applicationOverlays(Display.DEFAULT_DISPLAY).isEmpty())
        val surface = views(lower.displayId).filterIsInstance<SurfaceView>().single()
        assertTrue("Mirror surface attached to a valid cast", surface.holder.surface.isValid)
        assertMirrorInputView("Mirror surface", surface)
        assertFalse(surface.isClickable)
        assertFalse(surface.hasOnClickListeners())
        val buttons = views(lower.displayId).filterIsInstance<ImageButton>()
            .filter { it.rootView === surface.rootView }.toList()
        assertEquals(MirrorControl.entries.map { it.control.label }.sorted(),
            buttons.map { it.contentDescription.toString() }.sorted())
        for (control in MirrorControl.entries) {
            val view = button(control.control)
            assertMirrorInputView(control.name, view)
            assertTrue("${control.name} clickable", view.isClickable)
            assertTrue("${control.name} has a click listener", view.hasOnClickListeners())
        }
        tapMirrorButton(MirrorControl.DRAG)
    }

    private fun verifyMirrorControlsWhileEditing() {
        for (control in listOf(MirrorControl.BACK, MirrorControl.HOME, MirrorControl.RECENTS, MirrorControl.CROP)) {
            val view = button(control.control)
            assertMirrorInputView(control.name, view)
            assertTrue("${control.name} keeps its click listener", view.isClickable && view.hasOnClickListeners())
            tapMirrorButton(control)
            assertFalse("${control.name} edit press consumed by drag handler", view.isPressed)
        }
        tapMirrorButton(MirrorControl.DRAG)
        assertFalse("Editing toggle remains tappable", mirrorEditing())
    }

    private fun assertMirrorInputView(label: String, view: View) {
        assertTrue("$label visible", view.isShown && view.alpha > 0f && view.getGlobalVisibleRect(Rect()))
        assertTrue("$label enabled", view.isEnabled)
        val params = view.rootView.layoutParams as WindowManager.LayoutParams
        assertEquals("$label window receives touch", 0,
            params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
    }

    private fun tapMirrorButton(control: MirrorControl) {
        val view = button(control.control)
        val downTime = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action,
                view.width / 2f, view.height / 2f, 0)
            try {
                assertTrue("${control.name} consumes action $action", view.dispatchTouchEvent(event))
                if (action == MotionEvent.ACTION_DOWN && mirrorEditing()) {
                    assertFalse("${control.name} press goes through edit drag listener", view.isPressed)
                }
            } finally {
                event.recycle()
            }
        }
    }

    private fun verifyMirrorFeedback() {
        val overlays = applicationOverlays(Display.DEFAULT_DISPLAY)
        assertEquals("Touch indicator and click ring windows", 2, overlays.size)
        assertEquals("Only the touch indicator is visible on down", 1,
            overlays.count { it.isShown && it.alpha > 0f })
        for (view in overlays) {
            val params = view.layoutParams as WindowManager.LayoutParams
            assertTrue("Feedback window is non-touchable",
                params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE != 0)
            assertFalse(view.isClickable)
            assertFalse(view.hasOnClickListeners())
        }
        assertTrue("Lower floating windows stay detached", applicationOverlays(lower.displayId).isEmpty())
    }

    private fun buttonsExpanded() =
        views(0).any { it is TextView && it.text == "Trackpad mode" && it.isShown }

    /** First cycles RGB once; with [enduranceSeconds] > 0 keeps cycling colors while the session must stay ready. */
    private fun verifyLiveFrames(enduranceSeconds: Int) {
        lateinit var patch: View
        activity!!.onActivity { activity ->
            val content = activity.findViewById<FrameLayout>(android.R.id.content)
            val size = (minOf(content.width, content.height) / 3).coerceAtLeast(1)
            patch = View(activity)
            content.addView(patch, FrameLayout.LayoutParams(size, size, Gravity.CENTER))
        }
        val handler = Handler(Looper.getMainLooper())
        try {
            val surface = ui { views(lower.displayId).filterIsInstance<SurfaceView>().single() }
            val sample = ui {
                val middleX = surface.width / 2
                val middleY = surface.height / 2
                Rect(middleX - 2, middleY - 2, middleX + 2, middleY + 2)
            }
            fun expectFrame(color: Int): Long {
                val started = SystemClock.elapsedRealtime()
                ui { patch.setBackgroundColor(color) }
                val deadline = started + 8000
                var matched = false
                var observed = "no frame"
                do {
                    val bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
                    val result = FutureTask { bitmap.getPixel(0, 0) }
                    PixelCopy.request(surface, sample, bitmap, { status ->
                        if (status == PixelCopy.SUCCESS) result.run() else result.cancel(false)
                    }, handler)
                    try {
                        val pixel = result.get(2, TimeUnit.SECONDS)
                        observed = Integer.toHexString(pixel)
                        matched = abs(Color.red(pixel) - Color.red(color)) <= 45 &&
                            abs(Color.green(pixel) - Color.green(color)) <= 45 &&
                            abs(Color.blue(pixel) - Color.blue(color)) <= 45
                    } catch (_: java.util.concurrent.CancellationException) {
                        observed = "PixelCopy did not return a frame"
                    }
                    if (!matched) SystemClock.sleep(100)
                } while (!matched && SystemClock.elapsedRealtime() < deadline)
                assertTrue("Mirror did not refresh to ${Integer.toHexString(color)} (observed $observed)", matched)
                return SystemClock.elapsedRealtime() - started
            }
            for (color in listOf(Color.RED, Color.GREEN, Color.BLUE)) expectFrame(color)
            if (enduranceSeconds > 0) {
                val colors = listOf(Color.RED, Color.GREEN, Color.BLUE, Color.rgb(255, 255, 0))
                val end = SystemClock.elapsedRealtime() + enduranceSeconds * 1000L
                var frames = 0
                var worst = 0L
                while (SystemClock.elapsedRealtime() < end) {
                    worst = maxOf(worst, expectFrame(colors[frames % colors.size]))
                    frames++
                    assertTrue(
                        "Mirror session ended after $frames refreshes of the $enduranceSeconds s endurance run",
                        ui { PointerService.instance?.mirrorSession?.ready == true }
                    )
                }
                Log.i("TrackpadDSEndurance", "PixelCopy endurance ${enduranceSeconds}s: $frames refreshes, worst $worst ms")
            }
        } finally {
            ui { (patch.parent as? FrameLayout)?.removeView(patch) }
        }
    }
}
