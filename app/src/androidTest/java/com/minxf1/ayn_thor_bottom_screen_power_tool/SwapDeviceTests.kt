package com.minxf1.ayn_thor_bottom_screen_power_tool

import android.app.UiAutomation
import android.content.ComponentName
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import android.view.Display
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Swap check against the production [AccessibilitySwap] with two disposable launcher fixtures
 * installed by tools/device_tests.py --swap-only. It never starts capture or the overlay service,
 * and the host wrapper refuses to launch or foreground anything except the two fixtures.
 */
class SwapDeviceTests {
    private companion object {
        const val FIXTURE_A = "com.trackpadds.swapfixture.alpha"
        const val FIXTURE_B = "com.trackpadds.swapfixture.beta"
        const val FIXTURE_C = "com.trackpadds.swapfixture.background"
        const val TAG = "TrackpadDSSwap"
        val MOVED_FAMILY = setOf(
            SwapResult.MOVED, SwapResult.FOCUS_FAILED, SwapResult.FOCUS_UNVERIFIED, SwapResult.FOCUS_LOCKED
        )
    }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val arguments = InstrumentationRegistry.getArguments()
    private val servicesKey = "enabled_accessibility_services"
    private val component get() = ComponentName(context, PointerAccessibilityService::class.java).flattenToString()
    private val automation get() =
        instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)

    /**
     * Delegates to the real host but can only ever launch or foreground the two fixtures. The check
     * runs at call time, so a package that appears after planning (a race) is refused too.
     * [rejectPreflight] and [failLaunchNumber] inject failures without touching the device.
     */
    private class GuardHost(
        private val real: SwapHost,
        private val allowed: Set<String>,
        private val rejectPreflight: (String, Int) -> Boolean = { _, _ -> false },
        private val failLaunchNumber: Int = -1,
        private val extraHomes: Set<String> = emptySet(),
        private val beforeInjectedFailure: () -> Unit = {}
    ) : SwapHost by real {
        val launches = mutableListOf<Pair<String, Int>>()
        val foregrounds = mutableListOf<Pair<String, Int>>()
        val rejectedLaunches = mutableListOf<Pair<String, Int>>()
        var blocked = 0
        var preflights = 0
        private var launchAttempts = 0

        override fun canLaunchOnDisplay(pkg: String, displayId: Int): Boolean {
            preflights++
            return !rejectPreflight(pkg, displayId) && real.canLaunchOnDisplay(pkg, displayId)
        }

        override fun homePackages(): Set<String> = real.homePackages() + extraHomes

        override fun launchOnDisplay(pkg: String, displayId: Int): Boolean {
            if (pkg !in allowed) {
                blocked++
                return false
            }
            launchAttempts++
            if (launchAttempts == failLaunchNumber) {
                beforeInjectedFailure()
                rejectedLaunches += pkg to displayId
                return false
            }
            launches += pkg to displayId
            return real.launchOnDisplay(pkg, displayId)
        }

        override fun requestForeground(pkg: String, displayId: Int): Boolean {
            if (pkg !in allowed) {
                blocked++
                return false
            }
            foregrounds += pkg to displayId
            return real.requestForeground(pkg, displayId)
        }
    }

    private inner class Session(val upper: Int, val lower: Int, val real: SwapHost, val fixtures: Set<String>) {
        fun guard(
            reject: (String, Int) -> Boolean = { _, _ -> false },
            failLaunch: Int = -1,
            extraHomes: Set<String> = emptySet(),
            beforeFailure: () -> Unit = {}
        ) = GuardHost(real, fixtures, reject, failLaunch, extraHomes, beforeFailure)

        /**
         * A on upper, C (plain background launcher) then B on lower so C sits behind B, then A is
         * brought forward again. C is confirmed on top of lower before B launches, and A/B must be
         * stable and upper focused afterwards. The guard still only permits A and B.
         */
        fun placeWithBackground() {
            launch(FIXTURE_A, upper)
            launch(FIXTURE_C, lower)
            awaitCOnLower(lower)
            awaitOnly(real, lower, FIXTURE_C)
            launch(FIXTURE_B, lower)
            awaitOnly(real, lower, FIXTURE_B)
            awaitCOnLower(lower)
            launch(FIXTURE_A, upper)
            awaitOnly(real, upper, FIXTURE_A)
            awaitOnly(real, lower, FIXTURE_B)
            check(awaitFocus(upper, timeoutMs = 5000, stableMs = 500)) { "Upper display is not focused" }
            awaitPlacement(upper, lower)
            awaitCOnLower(lower)
        }

        /** Bounded; fails strictly if the background fixture is not present on [display]. */
        fun awaitCOnLower(display: Int) {
            await(lazyText { "fixtureC on display $display" }) { snapshot().displays(FIXTURE_C) == setOf(display) }
        }

        /** One tracker per service, shared by every swap in the session like the real service. */
        val tracker = SwapFocusTracker()

        fun swap(host: GuardHost) =
            AccessibilitySwap(host, context.packageName, lower, upper, tracker = tracker).run()

        /**
         * A on upper, B on lower, always launched A first then B (the reliable order). Both are
         * awaited and placed independently. B's launch leaves focus on the lower display, which is
         * the [focusUpper] = false start. For [focusUpper], A is brought forward by a second plain
         * launch once both have settled, then focus is awaited. The wait is best effort here
         * (an explicit focus lock may keep it elsewhere); the focus test asserts it afterwards.
         */
        fun placeInitial(focusUpper: Boolean = true): Snapshot {
            launch(FIXTURE_A, upper)
            launch(FIXTURE_B, lower)
            awaitOnly(real, upper, FIXTURE_A)
            awaitOnly(real, lower, FIXTURE_B)
            awaitPlacement(upper, lower)
            if (focusUpper) {
                launch(FIXTURE_A, upper)
                awaitOnly(real, upper, FIXTURE_A)
                awaitOnly(real, lower, FIXTURE_B)
            }
            awaitFocus(if (focusUpper) upper else lower, timeoutMs = 5000, stableMs = 500)
            return awaitPlacement(upper, lower)
        }
    }

    /** Validates the fixture-only setup, enables the isolated accessibility service and always restores it. */
    private fun session(block: Session.() -> Unit) {
        assertTrue("Run through tools/device_tests.py --swap-only",
            arguments.getString("profile") in setOf("emulator", "device"))
        val a = checkNotNull(arguments.getString("fixtureA")) { "Missing fixtureA" }
        val b = checkNotNull(arguments.getString("fixtureB")) { "Missing fixtureB" }
        val c = checkNotNull(arguments.getString("fixtureC")) { "Missing fixtureC" }
        check(a == FIXTURE_A && b == FIXTURE_B && c == FIXTURE_C) {
            "Fixtures must be the exact disposable fixture set"
        }
        check(context.packageName == "com.example.ayn_thor_bottom_screen_power_tool.automation")
        check(!PointerService.running.value)
        val upper = Display.DEFAULT_DISPLAY
        val lower = checkNotNull(context.secondaryDisplay()) { "A second display is required" }.displayId
        check(lower != upper)

        val snapshot = enableAccessibility()
        try {
            val service = checkNotNull(PointerAccessibilityService.instance)
            Session(upper, lower, service, setOf(a, b)).block()
        } finally {
            setOf(a, b, c).forEach { shell("am force-stop --user current $it") }
            restoreAccessibility(snapshot)
        }
    }

    @Test fun fixturesSwapAndBack() = session {
        val initial = placeInitial()
        val originalIds = initial.ids()

        val first = guard()
        val firstResult = swap(first)
        assertTrue("Swap result $firstResult", firstResult in MOVED_FAMILY)
        awaitOnly(real, upper, FIXTURE_B)
        awaitOnly(real, lower, FIXTURE_A)
        val swapped = awaitPlacement(lower, upper)

        val second = guard()
        val secondResult = swap(second)
        assertTrue("Swap back result $secondResult", secondResult in MOVED_FAMILY)
        awaitOnly(real, upper, FIXTURE_A)
        awaitOnly(real, lower, FIXTURE_B)
        val restored = awaitPlacement(upper, lower)

        // Placement only; focus is asserted by the separate focus regression tests.
        Log.i(TAG, "results swap=$firstResult back=$secondResult " +
            "foregroundRequests=${first.foregrounds.size + second.foregrounds.size}")
        Log.i(TAG, "retainedIdsSwap=${originalIds != null && originalIds == swapped.ids()} " +
            "retainedIdsBack=${originalIds != null && originalIds == restored.ids()}")
        Log.i(TAG, "activityRecords initial[${initial.counts()}] swap[${swapped.counts()}] back[${restored.counts()}]")

        for (host in listOf(first, second)) {
            assertEquals("Launched or foregrounded a non-fixture", 0, host.blocked)
            assertEquals("Each swap launches exactly two fixtures", 2, host.launches.size)
            assertTrue(host.launches.all { it.first in fixtures })
            assertTrue(host.foregrounds.all { it.first in fixtures })
        }
    }

    @Test fun preflightRejectionLaunchesNothing() = session {
        val initial = placeInitial()
        val rejections = listOf<(String, Int) -> Boolean>(
            { _, _ -> true },
            { _, display -> display == lower },
            { _, display -> display == upper },
        )
        val expectedPreflights = listOf(1, 2, 1)
        for ((index, reject) in rejections.withIndex()) {
            val host = guard(reject)
            assertEquals("Rejection case $index", SwapResult.BLOCKED, swap(host))
            assertEquals("Preflight call count in case $index", expectedPreflights[index], host.preflights)
            assertTrue("Case $index launched ${host.launches}", host.launches.isEmpty())
            assertTrue("Case $index requested foreground", host.foregrounds.isEmpty())
            assertEquals(0, host.blocked)
        }
        val after = awaitPlacement(upper, lower)
        assertEquals("Rejection moved a task", initial.ids(), after.ids())
        awaitOnly(real, upper, FIXTURE_A)
        awaitOnly(real, lower, FIXTURE_B)
    }

    @Test fun secondLaunchFailureRestoresPlacement() = session {
        placeWithBackground()
        // C is a simulated replaceable launcher here, so it must not protect the lower display.
        val host = guard(failLaunch = 2, extraHomes = setOf(FIXTURE_C),
            beforeFailure = { awaitOnly(real, lower, FIXTURE_C) })
        val result = swap(host)
        // The first fixture was really moved, the second launch was refused, so recovery must run.
        assertEquals(SwapResult.RECOVERED, result)
        assertEquals(0, host.blocked)
        assertEquals("Injected failure must hit fixture A to lower",
            listOf(FIXTURE_A to lower), host.rejectedLaunches)
        assertEquals("First launch must be fixture B to upper", FIXTURE_B to upper, host.launches.firstOrNull())
        assertTrue("Recovery launch did not occur: ${host.launches}", host.launches.size > 1)
        assertTrue(host.launches.all { it.first in fixtures })
        assertTrue("Foreground requested: ${host.foregrounds}", host.foregrounds.isEmpty())
        awaitOnly(real, upper, FIXTURE_A)
        awaitOnly(real, lower, FIXTURE_B)
        awaitPlacement(upper, lower)
    }

    @Test fun secondLaunchFailureKeepsProtectedBackground() = session {
        placeWithBackground()
        // C is NOT reported as home, so it is a protected app on the lower display.
        val host = guard(failLaunch = 2, beforeFailure = { awaitOnly(real, lower, FIXTURE_C) })
        val result = swap(host)
        assertEquals(SwapResult.FAILED, result)
        assertEquals(0, host.blocked)
        assertEquals(listOf(FIXTURE_A to lower), host.rejectedLaunches)
        assertEquals("First launch must be fixture B to upper", FIXTURE_B to upper, host.launches.firstOrNull())
        assertTrue("Recovery launched on lower: ${host.launches}", host.launches.none { it.second == lower })
        assertTrue(host.launches.all { it.first in fixtures })
        assertTrue("Foreground requested: ${host.foregrounds}", host.foregrounds.isEmpty())
        awaitOnly(real, lower, FIXTURE_C)
        awaitOnly(real, upper, FIXTURE_A)
    }

    @Test fun focusFollowsFromUpperAndBack() = session { focusRegression(startUpper = true) }

    @Test fun focusFollowsFromLowerAndBack() = session { focusRegression(startUpper = false) }

    /**
     * Focus regression, separate from the placement checks of the other tests. Two moves, each
     * checked against an independent `FocusedDisplayId`: the start display, then the other one, then
     * back. The lock setting is never written. An explicit lock shows up as FOCUS_LOCKED, which
     * ends the check after the placement is verified. FOCUS_FAILED is never accepted, and
     * FOCUS_UNVERIFIED only counts because the independent display read must match as well.
     */
    private fun Session.focusRegression(startUpper: Boolean) {
        val start = if (startUpper) upper else lower
        val other = if (startUpper) lower else upper
        placeInitial(focusUpper = startUpper)
        awaitOnly(real, upper, FIXTURE_A)
        awaitOnly(real, lower, FIXTURE_B)
        awaitPlacement(upper, lower)
        val initialFocus = awaitFocus(start)

        val steps = listOf(other to (lower to upper), start to (upper to lower))
        for ((index, step) in steps.withIndex()) {
            val (expectedFocus, aAndBDisplays) = step
            val host = guard()
            val result = swap(host)
            // Moving A and B each to the other display; placement is verified before focus.
            awaitOnly(real, aAndBDisplays.first, FIXTURE_A)
            awaitOnly(real, aAndBDisplays.second, FIXTURE_B)
            awaitPlacement(aAndBDisplays.first, aAndBDisplays.second)
            assertEquals(0, host.blocked)
            assertTrue(host.launches.all { it.first in fixtures })
            assertTrue(host.foregrounds.all { it.first in fixtures })
            if (result == SwapResult.FOCUS_LOCKED) {
                Log.i(TAG, "focus move ${index + 1} skipped: explicit focus lock reported by the swap")
                return
            }
            assertTrue("Initial focus was not on the expected display", initialFocus)
            assertTrue("Move ${index + 1} result $result", result == SwapResult.MOVED || result == SwapResult.FOCUS_UNVERIFIED)
            val focusStable = awaitFocus(expectedFocus)
            // Read after the wait so the message reports the state at timeout, not before it.
            assertTrue("Move ${index + 1} ($result): independent focus not stable on the expected display, last saw ${focusedDisplay()} AFTER timeout",
                focusStable)
            Log.i(TAG, "focus move ${index + 1} result=$result verifiedDisplay=$expectedFocus")
        }
    }

    @Test fun rootDispatchRepairsWrongFocusBothWays() = session {
        if (ScreenFocusLock.read(context) == true) {
            Log.i(TAG, "root dispatch focus repair skipped: explicit focus lock is set")
            return@session
        }
        placeInitial(focusUpper = true)
        awaitPlacement(upper, lower)
        check(awaitFocus(upper, timeoutMs = 5000, stableMs = 500)) { "Upper display is not focused at start" }

        // Leg 1: A (focused, upper) goes down first, B goes up last, so input ends on upper (wrong).
        if (!forcedRootLeg(1, aTo = lower, bTo = upper)) return@session
        // Leg 2: A returns up first, B goes down last, so input ends on lower (wrong).
        forcedRootLeg(2, aTo = upper, bTo = lower)
    }

    /**
     * Production [SwapDispatch] in root opt-in mode with a strictly fake bridge: its run moves the
     * fixtures so input lands on the wrong display, proves that independently, and only then
     * returns "OK". Production code must then foreground A once on its display. The real bridge,
     * settings writes, capture and the overlay service are never involved. Returns false if skipped
     * because of an explicit focus lock.
     */
    private fun Session.forcedRootLeg(leg: Int, aTo: Int, bTo: Int): Boolean {
        val host = guard()
        var runs = 0
        var wrongFocus = -1
        val bridge = object : SwapBridgeCalls {
            override fun isAvailable() = true
            override fun warmUp() = error("Fake bridge must not be warmed up")
            override fun resolveHome() = "none"
            override fun run(home: String, focus: String): String {
                assertEquals("Leg $leg focus option", "-1", focus)
                runs++
                launch(FIXTURE_A, aTo)
                launch(FIXTURE_B, bTo)
                awaitOnly(real, aTo, FIXTURE_A)
                awaitOnly(real, bTo, FIXTURE_B)
                awaitPlacement(aTo, bTo)
                // The last launch took input to B's display: not where A (the followed app) is.
                check(awaitFocus(bTo, timeoutMs = 5000, stableMs = 500)) {
                    "Leg $leg could not establish the wrong focus, last saw ${focusedDisplay()}"
                }
                wrongFocus = bTo
                return "OK"
            }
        }
        val dispatch = SwapDispatch(
            primaryDisplayId = upper,
            consentNow = { true },
            isDisplayValid = { it == lower },
            accessibilitySwap = { error("Accessibility path must not run in root mode") },
            bridge = bridge,
            focusLocked = { ScreenFocusLock.read(context) },
            preFocus = { u, l -> real.observeInputFocus(u, l) },
            tracker = tracker,
            focusHost = { host }
        )
        val result = kotlinx.coroutines.runBlocking { dispatch.dispatch(lower, rootOptIn = true) }
        awaitOnly(real, aTo, FIXTURE_A)
        awaitOnly(real, bTo, FIXTURE_B)
        awaitPlacement(aTo, bTo)
        assertEquals("Leg $leg bridge runs", 1, runs)
        assertEquals(0, host.blocked)
        assertTrue("Leg $leg launched ${host.launches}", host.launches.isEmpty())
        if (result == SwapResult.FOCUS_LOCKED) {
            Log.i(TAG, "root leg $leg skipped: explicit focus lock reported")
            return false
        }
        assertEquals("Leg $leg wrong focus was not proven", bTo, wrongFocus)
        assertTrue("Leg $leg result $result",result == SwapResult.MOVED || result == SwapResult.FOCUS_UNVERIFIED)
        assertEquals("Leg $leg guarded foreground requests", listOf(FIXTURE_A to aTo), host.foregrounds)
        val stable = awaitFocus(aTo, timeoutMs = 8000, stableMs = 1500)
        assertTrue("Leg $leg: focus not stable on display $aTo, last saw ${focusedDisplay()}", stable)
        Log.i(TAG, "root leg $leg result=$result wrongFocus=$wrongFocus verifiedDisplay=$aTo " +
            "foregrounds=${host.foregrounds.size}")
        return true
    }

    /** Independent of the app: parses `  FocusedDisplayId: 4` from the input dump. */
    private fun focusedDisplay(): Int? =
        Regex("^\\s*FocusedDisplayId:\\s*(\\d+)\\s*$", RegexOption.MULTILINE)
            .find(shellRaw("dumpsys input | grep FocusedDisplayId"))?.groupValues?.get(1)?.toInt()

    /** Bounded poll until [display] is focused, then it has to stay focused for a short window. */
    private fun awaitFocus(display: Int, timeoutMs: Long = 8000, stableMs: Long = 1000): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (focusedDisplay() != display) {
            if (SystemClock.elapsedRealtime() >= deadline) return false
            SystemClock.sleep(150)
        }
        val stableUntil = SystemClock.elapsedRealtime() + stableMs
        while (SystemClock.elapsedRealtime() < stableUntil) {
            if (focusedDisplay() != display) return false
            SystemClock.sleep(200)
        }
        return true
    }

    private fun launch(pkg: String, display: Int) {
        check(pkg == FIXTURE_A || pkg == FIXTURE_B || pkg == FIXTURE_C)
        val out = shell(
            "am start -W --user current --display $display -a android.intent.action.MAIN " +
                "-c android.intent.category.LAUNCHER -f 0x10200000 -n $pkg/android.app.Activity"
        )
        check("Status: ok" in out) { "Fixture launch failed on display $display" }
    }

    /** Wait until the real host reports [pkg] as the top app on [display]. */
    private fun awaitOnly(host: SwapHost, display: Int, pkg: String) {
        var seen = ""
        await(lazyText { "${label(pkg)} on display $display, last saw $seen" }) {
            val top = host.topAppPackage(display)
            seen = label(top)
            if (top == null) {
                // Isolated stale window snapshot: refresh so the next poll sees current windows.
                PointerAccessibilityService.instance?.clearCache()
            }
            top == pkg
        }
    }

    /** Names fixtures only, so other package names never reach test output. */
    private fun label(pkg: String?) = when (pkg) {
        null -> "none"
        FIXTURE_A -> "fixtureA"
        FIXTURE_B -> "fixtureB"
        FIXTURE_C -> "fixtureC"
        else -> "other"
    }

    /** One fixture activity record from a per-display Hist line. */
    private class Rec(val display: Int, val pkg: String, val task: Int)

    /** Fixture-only view of the activity dump, shared by placement and task-id checks. */
    private class Snapshot(val records: List<Rec>) {
        fun of(pkg: String) = records.filter { it.pkg == pkg }
        fun displays(pkg: String) = of(pkg).map { it.display }.toSet()
        fun tasks(pkg: String) = of(pkg).map { it.task }.toSet()
        fun count(pkg: String) = of(pkg).size
        fun placedOnce(pkg: String, display: Int) = displays(pkg) == setOf(display) && tasks(pkg).size == 1

        /** Task id per fixture, or null unless each fixture has exactly one distinct task. */
        fun ids(): Map<String, Int>? {
            val a = tasks(FIXTURE_A)
            val b = tasks(FIXTURE_B)
            if (a.size != 1 || b.size != 1) return null
            return mapOf(FIXTURE_A to a.single(), FIXTURE_B to b.single())
        }

        fun counts() = "fixtureA=${count(FIXTURE_A)} fixtureB=${count(FIXTURE_B)}"
    }

    /** Independent of accessibility: each fixture has exactly one task, on its expected display. */
    private fun awaitPlacement(aDisplay: Int, bDisplay: Int): Snapshot {
        var last = Snapshot(emptyList())
        await(lazyText {
            "fixtureA one task on display $aDisplay and fixtureB one task on display $bDisplay, last saw " +
                "A displays=${last.displays(FIXTURE_A)} tasks=${last.tasks(FIXTURE_A).size}, " +
                "B displays=${last.displays(FIXTURE_B)} tasks=${last.tasks(FIXTURE_B).size}"
        }) {
            last = snapshot()
            last.placedOnce(FIXTURE_A, aDisplay) && last.placedOnce(FIXTURE_B, bDisplay)
        }
        return last
    }

    /**
     * The single fixture-only dump parser. Hist lines look like
     * `* Hist  #0: ActivityRecord{da0b6d3 u0 <pkg>/android.app.Activity} t21}`.
     */
    private fun snapshot(): Snapshot {
        val header = Regex("^Display #(\\d+)\\b")
        val record = Regex("^\\s+\\* Hist\\s+#\\d+: ActivityRecord\\{\\S+ u\\d+ ([^/\\s]+)/\\S+ t(\\d+)\\}")
        val a = FIXTURE_A.replace(".", "\\.")
        val b = FIXTURE_B.replace(".", "\\.")
        val c = FIXTURE_C.replace(".", "\\.")
        // Filtered on the device so non-fixture activity lines never reach test output.
        val filter = "grep -E '^Display #|Hist +#[0-9]+: ActivityRecord\\{[^ ]+ u[0-9]+ ($a|$b|$c)/'"
        var current: Int? = null
        var sawDisplay = false
        val records = mutableListOf<Rec>()
        for (line in java.io.StringReader(shellRaw("dumpsys activity activities | $filter")).buffered().readLines()) {
            val h = header.find(line)
            if (h != null) {
                current = h.groupValues[1].toInt()
                sawDisplay = true
                continue
            }
            val display = current ?: continue
            val m = record.find(line) ?: continue
            val pkg = m.groupValues[1]
            if (pkg == FIXTURE_A || pkg == FIXTURE_B || pkg == FIXTURE_C) records += Rec(display, pkg, m.groupValues[2].toInt())
        }
        check(sawDisplay) { "Could not parse per-display activities from dumpsys" }
        return Snapshot(records)
    }

    private fun lazyText(block: () -> String) = object { override fun toString() = block() }

    private fun await(description: Any, timeoutMs: Long = 15000, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        do {
            if (condition()) return
            SystemClock.sleep(150)
        } while (SystemClock.elapsedRealtime() < deadline)
        error("Timed out waiting for $description")
    }

    private fun shellRaw(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command))
            .bufferedReader().use { it.readText() }

    private fun shell(command: String): String = shellRaw(command).trim()

    private fun settings(command: String) = shell("settings --user current $command")

    // ---- Temporary isolated accessibility service, always restored in finally. ----

    private class AccessibilitySnapshot(val services: String, val enabled: String, val hadComponent: Boolean)

    private fun currentServices() = settings("get secure $servicesKey").takeUnless { it == "null" }.orEmpty()
        .split(':').filter { it.isNotEmpty() }

    private fun enableAccessibility(): AccessibilitySnapshot {
        val services = currentServices()
        val snapshot = AccessibilitySnapshot(
            settings("get secure $servicesKey"), settings("get secure accessibility_enabled"), component in services
        )
        val enabled = (services + component).distinct().joinToString(":")
        check(enabled.none { it.isWhitespace() })
        if (!snapshot.hadComponent) settings("put secure $servicesKey $enabled")
        settings("put secure accessibility_enabled 1")
        check(enabled == settings("get secure $servicesKey")) { "Could not enable the isolated accessibility service" }
        await("test accessibility service", 8000) { PointerAccessibilityService.instance != null }
        return snapshot
    }

    private fun restoreAccessibility(snapshot: AccessibilitySnapshot) {
        fun write(key: String, value: String) =
            if (value == "null") settings("delete secure $key") else settings("put secure $key $value")
        write(servicesKey, snapshot.services)
        write("accessibility_enabled", snapshot.enabled)
        if (!snapshot.hadComponent) {
            await("test accessibility service disconnected", 10000) { PointerAccessibilityService.instance == null }
        }
    }
}
