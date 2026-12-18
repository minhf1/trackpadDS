package com.minxf1.ayn_thor_bottom_screen_power_tool

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.graphics.Point
import android.graphics.Rect
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.view.Display
import android.view.View
import android.view.WindowManager
import android.view.inspector.WindowInspector
import android.widget.ImageButton
import androidx.core.view.allViews
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.math.abs

class CrossAppTouchTests {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val token = UUID.randomUUID().toString()

    @Test fun passThroughDeliversTapsToAnotherUid() {
        check(context.packageName == "com.example.ayn_thor_bottom_screen_power_tool.automation")
        check(InstrumentationRegistry.getArguments().getString("profile") == "emulator")
        val receiverPackage = instrumentation.context.packageName
        check(receiverPackage == "${context.packageName}.test")
        check(Settings.canDrawOverlays(context))
        check(!PointerService.running.value)
        val lower = checkNotNull(context.secondaryDisplay())
        val displayId = lower.displayId
        check(displayId != Display.DEFAULT_DISPLAY)
        val size = Point().also(lower::getRealSize)
        val bounds = Rect(0, 0, size.x, size.y)
        val controls = Control.entries.filter { it.available }
        configure(controls, bounds, overlap = false)
        val options = ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY)
        val service = Intent(context, PointerService::class.java)
        val scenario = ActivityScenario.launch(MainActivity::class.java, options.toBundle())
        try {
            scenario.onActivity { it.startForegroundService(service) }
            await("overlay startup") { ui { PointerService.running.value } }
            val launch = shell("am start -W --user current --display $displayId " +
                "-n $receiverPackage/${TouchReceiverActivity::class.java.name} --es token $token")
            check("Status: ok" in launch) { "Receiver launch failed: $launch" }
            var ready: List<String>? = null
            await("receiver focus on the lower display") {
                ready = records().firstOrNull { it.firstOrNull() == "ready" }
                ready != null
            }
            check(ready!![1].toInt() != Process.myUid()) { "Receiver shares the overlay UID" }
            check(ready!![2].toInt() == displayId) { "Receiver launched on the wrong display" }

            val failures = mutableListOf<String>()
            exerciseLayout(displayId, controls, bounds, service, failures, overlap = false)
            configure(controls, bounds, overlap = true)
            scenario.onActivity { it.startForegroundService(service) }
            await("overlay restart and layout") {
                ui {
                    val views = lowerViews(displayId).filter { it.width > 0 && it.height > 0 }
                    val labels = views.filterIsInstance<ImageButton>().map { it.contentDescription }.toSet()
                    PointerService.running.value && views.count { it is TrackpadView } == 2 &&
                        controls.all { it.label in labels }
                }
            }
            exerciseLayout(displayId, controls, bounds, service, failures, overlap = true)
            check(failures.isEmpty()) {
                val dropped = failures.filter { ": receiver completed 0 taps" in it }
                    .map { it.substringBefore(" at Point").substringAfterLast(", ") }.distinct()
                val summary = if (dropped.isEmpty()) "" else " Dropped taps at ${dropped.joinToString()}."
                failures.joinToString("\n", "Cross-app touch verification failed.$summary\n")
            }
        } finally {
            context.stopService(service)
            scenario.close()
        }
    }

    @Test fun overlappingButtonKeepsPriorityOverActivePad() {
        check(context.packageName == "com.example.ayn_thor_bottom_screen_power_tool.automation")
        check(InstrumentationRegistry.getArguments().getString("profile") == "emulator")
        check(Settings.canDrawOverlays(context))
        check(!PointerService.running.value)
        val lower = checkNotNull(context.secondaryDisplay())
        val displayId = lower.displayId
        check(displayId != Display.DEFAULT_DISPLAY)
        val size = Point().also(lower::getRealSize)
        val bounds = Rect(0, 0, size.x, size.y)
        configure(Control.entries.filter { it.available }, bounds, overlap = false)
        val prefs = context.getSharedPreferences(Stores.UI, Context.MODE_PRIVATE)
        val positions = context.getSharedPreferences(Stores.POSITIONS, Context.MODE_PRIVATE)
        val buttonSize = prefs.getInt(BUTTON_SIZE_KEY, 0)
        val buttonKey = Control.ALWAYS_SWIPE.positionKey
        val pad = Pad.LEFT
        check(positions.edit()
            .putInt("${buttonKey}_x", positions.getInt("${pad.positionKey}_x", 0) +
                (prefs.getInt(pad.widthKey, 0) - buttonSize) / 2)
            .putInt("${buttonKey}_y", positions.getInt("${pad.positionKey}_y", 0) +
                (prefs.getInt(pad.heightKey, 0) - buttonSize) / 2)
            .commit())
        val service = Intent(context, PointerService::class.java)
        val options = ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY)
        val scenario = ActivityScenario.launch(MainActivity::class.java, options.toBundle())
        fun button(control: Control) = lowerViews(displayId).filterIsInstance<ImageButton>()
            .singleOrNull { it.contentDescription == control.label }
        val trace = OverlapTrace(prefs)
        fun inject(label: String, point: Point, gesture: String) {
            val command = "input -d $displayId $gesture"
            ui { trace.snapshot("$label | $command", point, lowerViews(displayId)) }
            val output = shell(command)
            check(output.isBlank()) { "$label: $command returned $output" }
        }
        try {
            ui { trace.start() }
            scenario.onActivity { it.startForegroundService(service) }
            await("laid-out pad and overlapping button") {
                ui {
                    PointerService.running.value && lowerViews(displayId)
                        .count { it is TrackpadView && it.width > 0 && it.height > 0 } == 2 &&
                        (button(Control.ALWAYS_SWIPE)?.width ?: 0) > 0 &&
                        (button(Control.HIDE)?.width ?: 0) > 0
                }
            }
            val eye = ui { checkNotNull(button(Control.HIDE)) }
            val (overlapPoint, exposedPoint, travel) = ui {
                val leftPad = lowerViews(displayId).filterIsInstance<TrackpadView>()
                    .map { it.screenBounds() }.minBy { it.left }
                val overlap = checkNotNull(button(Control.ALWAYS_SWIPE)).screenBounds()
                val delta = minOf(overlap.width() / 4, leftPad.width() / 12)
                check(delta > 8 && leftPad.contains(overlap)) { "Button is outside pad touch area" }
                val exposed = Point(leftPad.left + leftPad.width() / 8, overlap.centerY())
                check(exposed.x + delta < overlap.left && leftPad.contains(exposed.x + delta, exposed.y))
                check(lowerViews(displayId).filterIsInstance<ImageButton>().none {
                    val rect = it.screenBounds()
                    rect.contains(exposed.x, exposed.y) || rect.contains(exposed.x + delta, exposed.y)
                }) { "Exposed pad probe is covered by a floating button" }
                Triple(overlap.center(), exposed, delta)
            }

            fun swipe(point: Point, label: String, expectedMove: Boolean) {
                val origin = ui {
                    val cursor = PointerBus.get()
                    check(cursor.displayW > 0 && cursor.displayH > 0)
                    PointerBus.set(cursor.displayW / 2f, cursor.displayH / 2f)
                    PointerBus.get()
                }
                inject(label, point, "swipe ${point.x} ${point.y} ${point.x + travel} ${point.y} 250")
                instrumentation.waitForIdleSync()
                val cursor = PointerBus.get()
                check((cursor.x != origin.x || cursor.y != origin.y) == expectedMove) {
                    "$label: unexpected cursor position (${cursor.x}, ${cursor.y}) from (${origin.x}, ${origin.y})"
                }
            }

            fun verifyPriority(label: String) {
                check(!prefs[Flag.ALWAYS_SWIPE_ENABLED])
                inject("$label, tap on", overlapPoint, "tap ${overlapPoint.x} ${overlapPoint.y}")
                await("$label: overlapping button toggles on") { prefs[Flag.ALWAYS_SWIPE_ENABLED] }
                inject("$label, tap off", overlapPoint, "tap ${overlapPoint.x} ${overlapPoint.y}")
                await("$label: overlapping button toggles off") { !prefs[Flag.ALWAYS_SWIPE_ENABLED] }
                swipe(overlapPoint, "$label, swipe over button", expectedMove = false)
                // A swipe ending inside the button can also count as its click.
                ui { trace.resetPreference() }
                check(prefs.edit().putBoolean(Flag.ALWAYS_SWIPE_ENABLED.key, false).commit())
                swipe(exposedPoint, "$label, swipe on exposed pad", expectedMove = true)
            }

            awaitInputFrames(eye, "initial input")
            verifyPriority("initial input")
            check(ui { eye.performLongClick() })
            awaitInputFrames(eye, "pass-through")
            swipe(overlapPoint, "pass-through, swipe over overlap", expectedMove = false)
            inject("pass-through, tap", overlapPoint, "tap ${overlapPoint.x} ${overlapPoint.y}")
            instrumentation.waitForIdleSync()
            check(!prefs[Flag.ALWAYS_SWIPE_ENABLED]) { "Button responded during pass-through" }
            check(ui { eye.performLongClick() })
            awaitInputFrames(eye, "after pass-through")
            verifyPriority("after pass-through")

            val beforeRemoval = ui { checkNotNull(button(Control.ALWAYS_SWIPE)) }
            check(prefs.edit().putBoolean(Flag.SHOW_ALWAYS_SWIPE_BTN.key, false).commit())
            await("overlapping button removal") { ui { button(Control.ALWAYS_SWIPE) == null } }
            awaitInputFrames(eye, "button removed")
            swipe(overlapPoint, "pad exposed by button removal", expectedMove = true)
            check(prefs.edit().putBoolean(Flag.SHOW_ALWAYS_SWIPE_BTN.key, true).commit())
            await("laid-out replacement button") {
                ui {
                    val replacement = button(Control.ALWAYS_SWIPE)
                    replacement != null && replacement !== beforeRemoval &&
                        replacement.screenBounds().contains(overlapPoint.x, overlapPoint.y)
                }
            }
            awaitInputFrames(eye, "button recreated")
            verifyPriority("button recreated")

            ui { check(eye.performClick() && eye.performLongClick()) }
            awaitInputFrames(eye, "hidden interactive")
            verifyPriority("hidden interactive")
        } catch (failure: Throwable) {
            val report = ui {
                trace.snapshot("failure", null, lowerViews(displayId))
                trace.report()
            }
            throw AssertionError("${failure.message}\n$report", failure)
        } finally {
            ui { trace.stop() }
            context.stopService(service)
            try {
                await("overlay shutdown") { ui { !PointerService.running.value } }
            } finally {
                scenario.close()
            }
        }
    }

    private fun exerciseLayout(
        displayId: Int, controls: List<Control>, bounds: Rect, service: Intent,
        failures: MutableList<String>, overlap: Boolean
    ) {
        val layout = if (overlap) "overlapping layout" else "spaced layout"
        val (eye, targets) = ui {
            val eye = lowerViews(displayId).filterIsInstance<ImageButton>()
                .singleOrNull { it.contentDescription == Control.HIDE.label }
            eye to collectTargets(displayId, controls, bounds, failures, overlap)
        }
        if (eye != null) {
            check(ui { eye.performLongClick() }) { "$layout: eye hold did not change pass-through" }
            awaitInputFrames(eye, layout)
            checkState(displayId, controls, true, layout)
            verifyTaps(displayId, "$layout, visible pass-through", targets, failures)
            if (overlap) {
                setOpacity(0)
                awaitInputFrames(eye, layout)
                verifyTaps(displayId, "$layout, zero-opacity pass-through",
                    targets.filterKeys { it != "blank reference" }, failures)
                setOpacity(100)
                awaitInputFrames(eye, layout)
            }
            check(ui { eye.performClick() }) { "$layout: eye click did not change visibility" }
            awaitInputFrames(eye, layout)
            checkState(displayId, controls, false, layout)
            verifyTaps(displayId, "$layout, hidden pass-through", targets, failures)
        }
        context.stopService(service)
        await("overlay removal before unobscured baseline") {
            ui { !PointerService.running.value && lowerViews(displayId).none { it is TrackpadView } }
        }
        verifyTaps(displayId, "$layout, unobscured baseline", targets, failures)
    }

    private fun awaitInputFrames(eye: View, layout: String) {
        val frames = CountDownLatch(1)
        ui { eye.postOnAnimation { eye.postOnAnimation { frames.countDown() } } }
        check(frames.await(3, TimeUnit.SECONDS)) { "$layout: eye did not render after the state change" }
        instrumentation.waitForIdleSync()
    }

    private fun setOpacity(percent: Int) {
        ui {
            val prefs = context.getSharedPreferences(Stores.UI, Context.MODE_PRIVATE)
            check(prefs.edit().putInt(IntSetting.BUTTON_OPACITY.key, percent)
                .putInt(IntSetting.TRACKPAD_OPACITY.key, percent).commit())
        }
    }

    private fun configure(controls: List<Control>, bounds: Rect, overlap: Boolean) {
        for (name in listOf(Stores.UI, Stores.POSITIONS, Stores.MIRROR, Stores.LEGACY_SIZES)) {
            check(context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit())
        }
        if (overlap) SettingsBackup(context).seedLayout()
        val ui = context.getSharedPreferences(Stores.UI, Context.MODE_PRIVATE)
        val prefs = ui.edit()
            .putBoolean(Flag.NAV_BUTTONS_ENABLED.key, true)
            .putBoolean(Flag.HIDE_FLOATING_DISABLE_COMPONENT.key, true)
        val store = context.getSharedPreferences(Stores.POSITIONS, Context.MODE_PRIVATE)
        val positions = store.edit()
        if (overlap) {
            controls.forEach { prefs.putBoolean(it.setting.key, true) }
            // Auto-click has no seeded position. Place it partly over Drag without moving seeded controls.
            val dragX = store.getInt("${Control.DRAG.positionKey}_x", -1)
            val dragY = store.getInt("${Control.DRAG.positionKey}_y", -1)
            val buttonSize = ui.getInt(BUTTON_SIZE_KEY, -1)
            check(dragX >= 0 && dragY >= 0 && buttonSize > 0) { "Default overlay layout did not seed" }
            positions.putInt("${Control.AUTO_CLICK.positionKey}_x", dragX - buttonSize / 2)
                .putInt("${Control.AUTO_CLICK.positionKey}_y", dragY)
                .putInt("${Control.HIDE.positionKey}_x", bounds.width() * 2 / 5)
                .putInt("${Control.HIDE.positionKey}_y", bounds.height() / 4)
            check(prefs.commit())
            check(positions.commit())
            return
        }
        prefs.putInt(BUTTON_SIZE_KEY, minOf(bounds.width(), bounds.height()) / 16)
        controls.forEachIndexed { index, control ->
            prefs.putBoolean(control.setting.key, true)
            positions.putInt("${control.positionKey}_x", bounds.width() * (1 + index % 4 * 2) / 10)
            positions.putInt("${control.positionKey}_y", bounds.height() * (1 + index / 4) / 10)
        }
        for (pad in Pad.entries) {
            prefs.putBoolean(pad.setting.key, true)
                .putInt(pad.widthKey, bounds.width() / 4)
                .putInt(pad.heightKey, bounds.height() / 4)
            positions.putInt("${pad.positionKey}_x", bounds.width() * (if (pad == Pad.LEFT) 1 else 6) / 10)
            positions.putInt("${pad.positionKey}_y", bounds.height() * 6 / 10)
        }
        check(prefs.commit())
        check(positions.commit())
    }

    private fun collectTargets(
        display: Int, controls: List<Control>, bounds: Rect, failures: MutableList<String>, overlap: Boolean
    ): Map<String, Point> {
        val views = lowerViews(display)
        val targets = linkedMapOf<String, Point>()
        val buttons = views.filterIsInstance<ImageButton>()
        val byControl = controls.associateWith { control ->
            val view = buttons.singleOrNull { it.contentDescription == control.label }
            if (view == null || view.width <= 0 || view.height <= 0) {
                failures += "${control.label}: expected one laid-out control"
                null
            } else view.screenBounds()
        }
        val eye = byControl[Control.HIDE]
        val pads = views.filterIsInstance<TrackpadView>().filter { it.width > 0 && it.height > 0 }
            .map { it.rootView.screenBounds() }.sortedBy { it.left }
        if (pads.size != 2) failures += "Expected exactly two laid-out trackpads, found ${pads.size}"
        val safe = Rect(bounds).apply { inset(bounds.width() / 20, bounds.height() / 20) }
        if (overlap) {
            fun addIntersection(label: String, intersection: Rect) {
                if (intersection.intersect(safe)) {
                    targets[label] = intersection.center()
                } else {
                    failures += "$label: overlap outside safe touch area ($intersection)"
                }
            }
            for ((control, rect) in byControl) {
                if (control == Control.HIDE || control == Control.AUTO_CLICK || rect == null) continue
                for ((index, pad) in pads.withIndex()) {
                    val intersection = Rect(rect)
                    if (intersection.intersect(pad)) {
                        val side = if (index == 0) "left" else "right"
                        addIntersection("seeded ${control.name} / $side pad", intersection)
                    }
                }
            }
            if ("seeded CLICK / right pad" !in targets) failures += "Seeded Click / right pad overlap is missing"
            val drag = byControl[Control.DRAG]?.let { Rect(it) }
            val autoClick = byControl[Control.AUTO_CLICK]
            if (drag != null && autoClick != null && drag.intersect(autoClick)) {
                addIntersection("deliberate Drag / Auto-click overlap", drag)
            } else {
                failures += "Deliberate Drag / Auto-click overlap is missing"
            }
        } else {
            for ((control, rect) in byControl) {
                if (control != Control.HIDE && rect != null) targets[control.label] = rect.center()
            }
            for ((index, label) in listOf("left pad", "right pad").withIndex()) {
                pads.getOrNull(index)?.let { targets[label] = it.center() }
            }
        }
        val overlays = pads + byControl.values.filterNotNull()
        val blank = (3..7).asSequence().flatMap { y ->
            (1..9).asSequence().map { x -> Point(bounds.width() * x / 10, bounds.height() * y / 10) }
        }.firstOrNull { p -> overlays.none { it.contains(p.x, p.y) } }
        if (blank == null) failures += "blank reference: no uncovered point" else targets["blank reference"] = blank

        for ((label, point) in targets.toMap()) {
            if (!safe.contains(point.x, point.y) || eye?.contains(point.x, point.y) == true ||
                targets.count { it.value == point } != 1) {
                failures += "$label: unusable tap coordinate $point"
                targets.remove(label)
            }
        }
        return targets
    }

    private fun checkState(display: Int, controls: List<Control>, visible: Boolean, layout: String) {
        val problems = ui {
            val views = lowerViews(display)
            fun shown(view: View) = view.isShown && view.alpha > 0f && view.rootView.alpha > 0f
            fun touchable(view: View) = (view.rootView.layoutParams as WindowManager.LayoutParams).flags and
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE == 0
            val buttons = views.filterIsInstance<ImageButton>()
            val problems = mutableListOf<String>()
            for (control in controls) {
                val button = buttons.singleOrNull { it.contentDescription == control.label }
                val isEye = control == Control.HIDE
                if (button == null || shown(button) != (visible || isEye) || touchable(button) != isEye) {
                    problems += control.label
                }
            }
            val pads = views.filterIsInstance<TrackpadView>()
            if (pads.size != 2 || pads.any { shown(it) != visible || touchable(it) }) problems += "trackpads"
            problems
        }
        val state = if (visible) "visible pass-through" else "hidden pass-through"
        check(problems.isEmpty()) { "$layout, $state state mismatch: ${problems.joinToString()}" }
    }

    private fun verifyTaps(
        display: Int, state: String, targets: Map<String, Point>, failures: MutableList<String>
    ) {
        val before = records().count { it.firstOrNull() == "tap" }
        for (point in targets.values) shell("input -d $display tap ${point.x} ${point.y}")
        val deadline = SystemClock.elapsedRealtime() + 1000
        var taps: List<List<String>>
        do {
            taps = records().filter { it.firstOrNull() == "tap" }.drop(before)
            if (taps.size >= targets.size) break
            SystemClock.sleep(60)
        } while (SystemClock.elapsedRealtime() < deadline)

        for ((label, point) in targets) {
            val count = taps.count { abs(it[2].toFloat() - point.x) < 1 && abs(it[3].toFloat() - point.y) < 1 }
            if (count != 1) failures += "$state, $label at $point: receiver completed $count taps, expected 1"
        }
        if (taps.size > targets.size) failures += "$state: unexpected extra receiver taps $taps"
    }

    private fun records() = shell("logcat -d -s TrackpadTouchReceiver:I").lineSequence()
        .filter { it.contains("$token ") }.map { it.substringAfter("$token ").trim().split(' ') }.toList()

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
            .bufferedReader().use { it.readText() }

    private fun await(description: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 8000
        do {
            if (condition()) return
            SystemClock.sleep(60)
        } while (SystemClock.elapsedRealtime() < deadline)
        error("Timed out waiting for $description")
    }

    private fun <T> ui(block: () -> T): T {
        val task = FutureTask { block() }
        instrumentation.runOnMainSync(task)
        return task.get()
    }

    private fun lowerViews(display: Int) = WindowInspector.getGlobalWindowViews()
        .asSequence().filter { it.isAttachedToWindow && it.display.displayId == display }
        .flatMap { it.allViews }.toList()

    private fun Rect.center() = Point(centerX(), centerY())
}

internal fun View.screenBounds(): Rect {
    val position = IntArray(2).also(::getLocationOnScreen)
    return Rect(position[0], position[1], position[0] + width, position[1] + height)
}
