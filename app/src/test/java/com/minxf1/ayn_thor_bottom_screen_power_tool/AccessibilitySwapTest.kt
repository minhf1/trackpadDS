package com.minxf1.ayn_thor_bottom_screen_power_tool

import org.junit.Assert.assertEquals
import org.junit.Test

class AccessibilitySwapTest {
    private class Fake : SwapHost {
        // Current top app per display. Index 0 upper, 1 lower.
        val top = mutableMapOf<Int, String?>(0 to "A", 1 to "B")
        var locked: Boolean? = false
        /** Fake time in ms, advanced only by the swap's sleep. */
        var now = 0L
        /** Every preflight and launch attempt, in order. */
        val checks = mutableListOf<Pair<String, Int>>()
        val launches = mutableListOf<Launch>()
        /** Scripted preflight answer. */
        var canLaunch: (String, Int) -> Boolean = { _, _ -> true }
        /** Scripted launch return value (accepted by the system). */
        var launchAccepts: (String, Int) -> Boolean = { _, _ -> true }
        /** Whether an accepted launch really changes the top app. False models a no-op launch. */
        var launchApplies: (String, Int) -> Boolean = { _, _ -> true }
        /** Runs after a launch is applied, to model a third party taking a display. */
        var onLaunch: (Fake, String, Int) -> Unit = { _, _, _ -> }
        var connected = true
        var requests = 0
        var requestOk = true
        /** Which side holds focus, evaluated per observation. */
        var focus: (Fake) -> InputFocusSide = { InputFocusSide.LOWER }
        /** Called on a foreground request. */
        var onRequest: (Fake) -> Unit = {}
        var observations = 0
        var lowerWindowMissing = false
        var lowerPkgNull = false

        override fun homePackages() = setOf("home")
        override fun topAppPackage(displayId: Int) = top[displayId]
        override fun canLaunchOnDisplay(pkg: String, displayId: Int): Boolean {
            checks += pkg to displayId
            return canLaunch(pkg, displayId)
        }
        override fun launchOnDisplay(pkg: String, displayId: Int): Boolean {
            launches += Launch(pkg, displayId, now)
            if (launchApplies(pkg, displayId)) { top[displayId] = pkg; lastLaunched = pkg }
            onLaunch(this, pkg, displayId)
            return launchAccepts(pkg, displayId)
        }
        /** Launch count when the current tap began. Observations before any new launch are pre-swap. */
        var tapStart = 0
        /** Pre-swap focus, distinct from [focus]. UNKNOWN is reported as both displays focused. */
        var preFocus: (Fake) -> InputFocusSide = { InputFocusSide.UNKNOWN }
        var preObservations = 0
        /** Package of the most recent applied launch, for focus models that follow it. */
        var lastLaunched: String? = null
        val requestLog = mutableListOf<Pair<String, Int>>()

        fun sideOf(pkg: String?) = when (pkg) {
            null -> InputFocusSide.UNKNOWN
            top[0] -> InputFocusSide.UPPER
            top[1] -> InputFocusSide.LOWER
            else -> InputFocusSide.UNKNOWN
        }

        override fun observeInputFocus(upperDisplayId: Int, lowerDisplayId: Int): InputFocusState {
            val isPre = launches.size == tapStart
            val side: InputFocusSide
            if (isPre) { preObservations++; side = preFocus(this) } else { observations++; side = focus(this) }
            val both = isPre && side == InputFocusSide.UNKNOWN
            return InputFocusResolver.resolve(
                InputFocusDisplay(top[0], both || side == InputFocusSide.UPPER),
                when {
                    lowerWindowMissing -> null
                    lowerPkgNull -> InputFocusDisplay(null, side == InputFocusSide.LOWER)
                    else -> InputFocusDisplay(top[1], both || side == InputFocusSide.LOWER)
                },
                locked
            )
        }
        override fun isConnected() = connected
        override fun requestForeground(pkg: String, displayId: Int): Boolean {
            requestLog += pkg to displayId
            requests++
            onRequest(this)
            return requestOk
        }
    }

    private data class Launch(val pkg: String, val display: Int, val at: Long)

    private fun swap(f: Fake, tracker: SwapFocusTracker = SwapFocusTracker()): SwapResult {
        f.tapStart = f.launches.size
        return AccessibilitySwap(
            f, "self", 1, 0, sleep = { f.now += it }, now = { f.now }, tracker = tracker
        ).run()
    }

    private fun assertNoFocusActivity(f: Fake) {
        assertEquals(0, f.requests)
        assertEquals(0, f.observations)
    }

    private fun assertBlocked(upper: String?, lower: String?) {
        val f = Fake().apply { top[0] = upper; top[1] = lower }
        assertEquals(SwapResult.BLOCKED, swap(f))
        assertEquals(emptyList<Pair<String, Int>>(), f.checks)
        assertEquals(emptyList<Launch>(), f.launches)
        assertNoFocusActivity(f)
        assertEquals(upper, f.top[0])
        assertEquals(lower, f.top[1])
        assertEquals(0L, f.now)
    }

    @Test fun blockedWhenUpperMissing() = assertBlocked(null, "B")
    @Test fun blockedWhenLowerMissing() = assertBlocked("A", null)
    @Test fun blockedWhenUpperIsSelf() = assertBlocked("self", "B")
    @Test fun blockedWhenLowerIsSelf() = assertBlocked("A", "self")
    @Test fun blockedWhenUpperIsHome() = assertBlocked("home", "B")
    @Test fun blockedWhenLowerIsHome() = assertBlocked("A", "home")
    @Test fun blockedWhenSameApp() = assertBlocked("A", "A")

    @Test fun fullSwapPreflightsThenLaunchesInOrder() {
        val f = Fake()
        assertEquals(SwapResult.MOVED, swap(f))
        assertEquals(listOf("B" to 0, "A" to 1), f.checks)
        assertEquals(listOf(Launch("B", 0, 0L), Launch("A", 1, 0L)), f.launches)
        assertEquals("B", f.top[0])
        assertEquals("A", f.top[1])
        assertEquals(0, f.requests)
    }

    @Test fun preflightRefusalOnUpperBlocksBeforeAnyLaunch() {
        val f = Fake().apply { canLaunch = { pkg, d -> !(pkg == "B" && d == 0) } }
        assertEquals(SwapResult.BLOCKED, swap(f))
        assertEquals(emptyList<Launch>(), f.launches)
        assertNoFocusActivity(f)
        assertEquals("A", f.top[0])
        assertEquals("B", f.top[1])
    }

    @Test fun preflightRefusalOnLowerBlocksBeforeAnyLaunch() {
        val f = Fake().apply { canLaunch = { pkg, d -> !(pkg == "A" && d == 1) } }
        assertEquals(SwapResult.BLOCKED, swap(f))
        assertEquals(listOf("B" to 0, "A" to 1), f.checks)
        assertEquals(emptyList<Launch>(), f.launches)
        assertNoFocusActivity(f)
        assertEquals("A", f.top[0])
        assertEquals("B", f.top[1])
        assertEquals(0L, f.now)
    }

    @Test fun firstLaunchRejectedLeavesScreensUnchanged() {
        val f = Fake().apply {
            launchAccepts = { _, _ -> false }
            launchApplies = { _, _ -> false }
        }
        assertEquals(SwapResult.RECOVERED, swap(f))
        // Nothing moved, so recovery has nothing to relaunch.
        assertEquals(listOf(Launch("B", 0, 0L)), f.launches)
        assertEquals("A", f.top[0])
        assertEquals("B", f.top[1])
        assertNoFocusActivity(f)
    }

    @Test fun firstLaunchAcceptedButNoOpTimesOutThenRecoversWithoutRelaunch() {
        val f = Fake().apply { launchApplies = { _, _ -> false } }
        assertEquals(SwapResult.RECOVERED, swap(f))
        assertEquals(listOf(Launch("B", 0, 0L)), f.launches)
        assertEquals(3_000L, f.now) // bounded verify timeout
        assertEquals("A", f.top[0])
        assertEquals("B", f.top[1])
        assertNoFocusActivity(f)
    }

    @Test fun secondLaunchRejectedAfterFirstSucceededRestoresUpper() {
        val f = Fake().apply { launchAccepts = { pkg, d -> !(pkg == "A" && d == 1) }
            launchApplies = { pkg, d -> !(pkg == "A" && d == 1) } }
        assertEquals(SwapResult.RECOVERED, swap(f))
        assertEquals(
            listOf(Launch("B", 0, 0L), Launch("A", 1, 0L), Launch("A", 0, 0L)),
            f.launches
        )
        assertEquals("A", f.top[0])
        assertEquals("B", f.top[1])
        assertEquals(0L, f.now)
        assertNoFocusActivity(f)
    }

    @Test fun secondLaunchAcceptedButNoOpTimesOutAndRecovers() {
        val f = Fake().apply { launchApplies = { pkg, d -> !(pkg == "A" && d == 1) } }
        assertEquals(SwapResult.RECOVERED, swap(f))
        assertEquals(
            listOf(Launch("B", 0, 0L), Launch("A", 1, 0L), Launch("A", 0, 3_000L)),
            f.launches
        )
        assertEquals("A", f.top[0])
        assertEquals("B", f.top[1])
        assertEquals(3_000L, f.now)
        assertNoFocusActivity(f)
    }

    @Test fun failedRecoveryIsBoundedAndReportsFailed() {
        // Only the first launch ever takes effect, so recovery cannot restore the upper app.
        val f = Fake().apply { launchApplies = { pkg, d -> pkg == "B" && d == 0 } }
        assertEquals(SwapResult.FAILED, swap(f))
        assertEquals(3, f.launches.size)
        assertEquals(Launch("A", 0, 3_000L), f.launches.last())
        assertEquals(6_000L, f.now) // one verify timeout plus one recovery timeout
        assertNoFocusActivity(f)
    }

    @Test fun thirdPartyOnUpperIsNotOverwrittenDuringRecovery() {
        val f = Fake().apply {
            onLaunch = { h, pkg, d -> if (pkg == "A" && d == 1) h.top[0] = "C" }
        }
        assertEquals(SwapResult.FAILED, swap(f))
        assertEquals("C", f.top[0])
        // Nothing is launched on the upper display after the swap's own first launch.
        assertEquals(listOf(0), f.launches.filter { it.display == 0 }.map { it.display })
        assertEquals(6_000L, f.now)
        assertNoFocusActivity(f)
    }

    @Test fun thirdPartyOnLowerIsNotOverwrittenDuringRecovery() {
        val f = Fake().apply {
            launchApplies = { pkg, d -> !(pkg == "A" && d == 1) }
            onLaunch = { h, pkg, d -> if (pkg == "A" && d == 1) h.top[1] = "D" }
        }
        assertEquals(SwapResult.FAILED, swap(f))
        assertEquals("D", f.top[1])
        assertEquals(listOf(1), f.launches.filter { it.display == 1 }.map { it.display })
        assertEquals("A", f.top[0]) // upper was still restored
        assertEquals(6_000L, f.now)
        assertNoFocusActivity(f)
    }

    @Test fun focusedLowerMoves() {
        val f = Fake()
        assertEquals(SwapResult.MOVED, swap(f))
        assertEquals(0, f.requests)
    }

    @Test fun lockedNeverRetries() {
        val f = Fake().apply { locked = true; focus = { InputFocusSide.UPPER } }
        assertEquals(SwapResult.FOCUS_LOCKED, swap(f))
        assertEquals(0, f.requests)
    }

    @Test fun delayedFocusMovesWithoutRetry() {
        val f = Fake().apply { focus = { if (it.observations < 4) InputFocusSide.UPPER else InputFocusSide.LOWER } }
        assertEquals(SwapResult.MOVED, swap(f))
        assertEquals(0, f.requests)
    }

    @Test fun retryOnceSucceeds() {
        val f = Fake().apply {
            focus = { if (it.requests == 0) InputFocusSide.UPPER else InputFocusSide.LOWER }
        }
        assertEquals(SwapResult.MOVED, swap(f))
        assertEquals(1, f.requests)
    }

    @Test fun retryOnceFailsStaysWrong() {
        val f = Fake().apply { focus = { InputFocusSide.UPPER } }
        assertEquals(SwapResult.FOCUS_FAILED, swap(f))
        assertEquals(1, f.requests)
    }

    @Test fun requestRejectedIsFocusFailed() {
        val f = Fake().apply { focus = { InputFocusSide.UPPER }; requestOk = false }
        assertEquals(SwapResult.FOCUS_FAILED, swap(f))
        assertEquals(1, f.requests)
    }

    @Test fun disconnectedServiceSkipsRetry() {
        val f = Fake().apply { focus = { InputFocusSide.UPPER }; connected = false }
        assertEquals(SwapResult.FOCUS_FAILED, swap(f))
        assertEquals(0, f.requests)
    }

    @Test fun unknownFocusIsUnverifiedWithoutRetry() {
        val f = Fake().apply { focus = { InputFocusSide.UNKNOWN } }
        assertEquals(SwapResult.FOCUS_UNVERIFIED, swap(f))
        assertEquals(0, f.requests)
    }

    @Test fun unknownAfterRetryIsUnverified() {
        val f = Fake().apply {
            focus = { if (it.requests == 0) InputFocusSide.UPPER else InputFocusSide.UNKNOWN }
        }
        assertEquals(SwapResult.FOCUS_UNVERIFIED, swap(f))
        assertEquals(1, f.requests)
    }

    // The first settle polls 8 times (0..1050 ms in 150 ms steps), so observation 9 is the recheck.
    private val recheckObservation = 9

    @Test fun appsChangedDuringFocusIsFailedWithoutRecovery() {
        val f = Fake().apply {
            focus = { it.top[1] = "other"; InputFocusSide.LOWER }
        }
        assertEquals(SwapResult.FAILED, swap(f))
        assertEquals(0, f.requests)
        assertEquals("other", f.top[1]) // not relaunched over the third party
    }

    @Test fun appsChangedAfterRetryIsFailed() {
        val f = Fake().apply {
            focus = { InputFocusSide.UPPER }
            onRequest = { it.top[0] = "other" }
        }
        assertEquals(SwapResult.FAILED, swap(f))
        assertEquals(1, f.requests)
        assertEquals("other", f.top[0])
    }

    @Test fun changedBeatsLock() {
        val f = Fake().apply {
            locked = true
            focus = { it.top[1] = "other"; InputFocusSide.UPPER }
        }
        assertEquals(SwapResult.FAILED, swap(f))
        assertEquals(0, f.requests)
    }

    @Test fun missingLowerWindowIsUnverified() {
        val f = Fake().apply { lowerWindowMissing = true; focus = { InputFocusSide.LOWER } }
        assertEquals(SwapResult.FOCUS_UNVERIFIED, swap(f))
        assertEquals(0, f.requests)
    }

    @Test fun nullPackageIsUnverifiedNotChanged() {
        val f = Fake().apply { lowerPkgNull = true; focus = { InputFocusSide.UPPER } }
        assertEquals(SwapResult.FOCUS_UNVERIFIED, swap(f))
        assertEquals(0, f.requests)
    }

    @Test fun unknownLockRetriesLikeUnlocked() {
        val f = Fake().apply {
            locked = null
            focus = { if (it.requests == 0) InputFocusSide.UPPER else InputFocusSide.LOWER }
        }
        assertEquals(SwapResult.MOVED, swap(f))
        assertEquals(1, f.requests)
    }

    @Test fun unknownLockStillWrongIsFocusFailed() {
        val f = Fake().apply { locked = null; focus = { InputFocusSide.UPPER } }
        assertEquals(SwapResult.FOCUS_FAILED, swap(f))
        assertEquals(1, f.requests)
    }

    @Test fun unknownLockAlreadyFocusedMovesWithoutRequest() {
        val f = Fake().apply { locked = null; focus = { InputFocusSide.LOWER } }
        assertEquals(SwapResult.MOVED, swap(f))
        assertEquals(0, f.requests)
    }

    @Test fun unknownLockWithUnknownSideIsUnverified() {
        val f = Fake().apply { locked = null; focus = { InputFocusSide.UNKNOWN } }
        assertEquals(SwapResult.FOCUS_UNVERIFIED, swap(f))
        assertEquals(0, f.requests)
    }

    @Test fun lockTurnsOnBeforeRetryUsesRecheck() {
        val f = Fake().apply {
            focus = { if (it.observations >= recheckObservation) it.locked = true; InputFocusSide.UPPER }
        }
        assertEquals(SwapResult.FOCUS_LOCKED, swap(f))
        assertEquals(0, f.requests)
    }

    @Test fun lockBecomesUnknownBeforeRetryStillRetries() {
        val f = Fake().apply {
            focus = {
                if (it.observations >= recheckObservation) it.locked = null
                if (it.requests == 0) InputFocusSide.UPPER else InputFocusSide.LOWER
            }
        }
        assertEquals(SwapResult.MOVED, swap(f))
        assertEquals(1, f.requests)
    }

    @Test fun lowerGainsFocusBeforeRetryMovesWithoutRequest() {
        val f = Fake().apply {
            focus = { if (it.observations >= recheckObservation) InputFocusSide.LOWER else InputFocusSide.UPPER }
        }
        assertEquals(SwapResult.MOVED, swap(f))
        assertEquals(0, f.requests)
    }

    @Test fun appsChangeBeforeRetryIsFailedWithoutRequest() {
        val f = Fake().apply {
            focus = {
                if (it.observations >= recheckObservation) it.top[0] = "other"
                InputFocusSide.UPPER
            }
        }
        assertEquals(SwapResult.FAILED, swap(f))
        assertEquals(0, f.requests)
    }

    // Bidirectional controller following. Fake keeps A over B at the start; focus follows the last launch.

    private fun Fake.followsLastLaunch() { focus = { it.sideOf(it.lastLaunched) } }

    private fun Fake.launched() = launches.map { it.pkg to it.display }

    @Test fun preSnapshotIsTakenOnceBeforeAnyLaunchAndIsDistinctFromPost() {
        val f = Fake().apply { preFocus = { InputFocusSide.LOWER }; focus = { InputFocusSide.UPPER } }
        assertEquals(SwapResult.MOVED, swap(f))
        assertEquals(1, f.preObservations)
        assertEquals(listOf("A" to 1, "B" to 0), f.launched())
        assertEquals(1, f.observations) // post focus is UPPER, the target for a lower-app follow
        assertEquals(0, f.requests)
    }

    @Test fun upperLowerUpperSameTrackerFreshSwapEachTap() {
        val f = Fake().apply { followsLastLaunch() } // pre-swap focus is ambiguous every time
        val tracker = SwapFocusTracker()
        assertEquals(SwapResult.MOVED, swap(f, tracker))
        assertEquals(listOf("B" to 0, "A" to 1), f.launched()) // A goes down last
        assertEquals("B" to "A", f.top[0] to f.top[1])
        f.launches.clear()
        assertEquals(SwapResult.MOVED, swap(f, tracker))
        assertEquals(listOf("B" to 1, "A" to 0), f.launched()) // A comes back up, launched last
        assertEquals("A" to "B", f.top[0] to f.top[1])
        f.launches.clear()
        assertEquals(SwapResult.MOVED, swap(f, tracker))
        assertEquals(listOf("B" to 0, "A" to 1), f.launched())
        assertEquals(0, f.requests)
    }

    @Test fun initiallyLowerFocusedFollowsLowerThenReturnsWhenAmbiguous() {
        val f = Fake().apply {
            followsLastLaunch()
            preFocus = { InputFocusSide.LOWER }
        }
        val tracker = SwapFocusTracker()
        assertEquals(SwapResult.MOVED, swap(f, tracker))
        assertEquals(listOf(f.checks[0], f.checks[1]), listOf("A" to 1, "B" to 0)) // preflight in launch order
        assertEquals(listOf("A" to 1, "B" to 0), f.launched()) // B launched last, goes up
        assertEquals("B" to "A", f.top[0] to f.top[1])
        f.launches.clear()
        f.preFocus = { InputFocusSide.UNKNOWN }
        assertEquals(SwapResult.MOVED, swap(f, tracker))
        assertEquals(listOf("A" to 0, "B" to 1), f.launched()) // B goes back down
        assertEquals(0, f.requests)
    }

    @Test fun clearPreSnapshotBeatsMemory() {
        val f = Fake().apply { followsLastLaunch() }
        val tracker = SwapFocusTracker()
        swap(f, tracker) // A followed down, now B over A
        f.launches.clear()
        f.preFocus = { InputFocusSide.UPPER } // user moved focus to B
        assertEquals(SwapResult.MOVED, swap(f, tracker))
        assertEquals(listOf("A" to 0, "B" to 1), f.launched())
    }

    @Test fun ambiguousRoundTripSurvivesUnverifiedFocus() {
        val f = Fake().apply { focus = { InputFocusSide.UNKNOWN } }
        val tracker = SwapFocusTracker()
        assertEquals(SwapResult.FOCUS_UNVERIFIED, swap(f, tracker))
        assertEquals(listOf("B" to 0, "A" to 1), f.launched())
        f.launches.clear()
        assertEquals(SwapResult.FOCUS_UNVERIFIED, swap(f, tracker))
        assertEquals(listOf("B" to 1, "A" to 0), f.launched()) // A is reused, not blindly flipped
        f.launches.clear()
        assertEquals(SwapResult.FOCUS_UNVERIFIED, swap(f, tracker))
        assertEquals(listOf("B" to 0, "A" to 1), f.launched())
        assertEquals(0, f.requests)
    }

    @Test fun changedPairOrPositionsFallBackToFormerUpper() {
        for ((upper, lower) in listOf("A" to "B", "C" to "D", "D" to "B", "B" to "D")) {
            val f = Fake().apply { followsLastLaunch(); preFocus = { InputFocusSide.LOWER } }
            val tracker = SwapFocusTracker()
            assertEquals(SwapResult.MOVED, swap(f, tracker)) // B followed up, expected B over A
            f.launches.clear()
            f.preFocus = { InputFocusSide.UNKNOWN }
            f.top[0] = upper
            f.top[1] = lower
            f.lastLaunched = null
            swap(f, tracker)
            // Memory would follow B. Anything but B over A uses the former upper app.
            assertEquals("$upper over $lower", listOf(lower to 0, upper to 1), f.launched())
        }
    }

    private fun assertFailureClearsMemory(expected: SwapResult, breakIt: (Fake) -> Unit) {
        val f = Fake().apply { followsLastLaunch() }
        val tracker = SwapFocusTracker()
        assertEquals(SwapResult.MOVED, swap(f, tracker)) // A followed down: B over A, memory says A
        f.launches.clear()
        breakIt(f)
        assertEquals(expected, swap(f, tracker)) // follows A back up and fails
        // Restore a healthy device in the same expected positions with ambiguous focus.
        f.top[0] = "B"
        f.top[1] = "A"
        f.locked = false
        f.requestOk = true
        f.launchAccepts = { _, _ -> true }
        f.launchApplies = { _, _ -> true }
        f.onLaunch = { _, _, _ -> }
        f.onRequest = {}
        f.followsLastLaunch()
        f.launches.clear()
        assertEquals(SwapResult.MOVED, swap(f, tracker))
        // The stale guess (A) is gone: the former upper app B goes down last.
        assertEquals(listOf("A" to 0, "B" to 1), f.launched())
    }

    @Test fun lockClearsMemory() = assertFailureClearsMemory(SwapResult.FOCUS_LOCKED) { it.locked = true }

    @Test fun focusFailureClearsMemory() = assertFailureClearsMemory(SwapResult.FOCUS_FAILED) {
        it.focus = { InputFocusSide.LOWER }
        it.requestOk = false
    }

    @Test fun changedAppsClearMemory() = assertFailureClearsMemory(SwapResult.FAILED) {
        it.focus = { f -> f.top[1] = "other"; InputFocusSide.UPPER }
    }

    @Test fun recoveredSwapClearsMemory() = assertFailureClearsMemory(SwapResult.RECOVERED) {
        it.launchAccepts = { _, _ -> false }
        it.launchApplies = { _, _ -> false }
    }

    @Test fun blockedSwapKeepsMemory() {
        val f = Fake().apply { followsLastLaunch() }
        val tracker = SwapFocusTracker()
        swap(f, tracker) // memory: A over B expected as B over A, followed A
        f.launches.clear()
        f.canLaunch = { _, _ -> false }
        assertEquals(SwapResult.BLOCKED, swap(f, tracker))
        f.canLaunch = { _, _ -> true }
        assertEquals(SwapResult.MOVED, swap(f, tracker))
        assertEquals(listOf("B" to 1, "A" to 0), f.launched())
    }

    @Test fun retryTargetsFormerUpperOnLowerDisplay() {
        val f = Fake().apply { focus = { if (it.requests == 0) InputFocusSide.UPPER else InputFocusSide.LOWER } }
        assertEquals(SwapResult.MOVED, swap(f))
        assertEquals(listOf("A" to 1), f.requestLog)
    }

    @Test fun retryTargetsFormerLowerOnUpperDisplay() {
        val f = Fake().apply {
            preFocus = { InputFocusSide.LOWER }
            focus = { if (it.requests == 0) InputFocusSide.LOWER else InputFocusSide.UPPER }
        }
        assertEquals(SwapResult.MOVED, swap(f))
        assertEquals(listOf("B" to 0), f.requestLog)
        assertEquals(listOf("A" to 1, "B" to 0), f.launched())
    }

    @Test fun reverseDirectionWrongFocusStaysFailedAfterOneRetry() {
        val f = Fake().apply { preFocus = { InputFocusSide.LOWER }; focus = { InputFocusSide.LOWER } }
        assertEquals(SwapResult.FOCUS_FAILED, swap(f))
        assertEquals(listOf("B" to 0), f.requestLog)
    }

    @Test fun reverseDirectionUnknownFocusIsNotRetried() {
        val f = Fake().apply { preFocus = { InputFocusSide.LOWER }; focus = { InputFocusSide.UNKNOWN } }
        assertEquals(SwapResult.FOCUS_UNVERIFIED, swap(f))
        assertEquals(0, f.requests)
    }

    @Test fun reverseDirectionLockWinsAndNeverRetries() {
        val f = Fake().apply {
            preFocus = { InputFocusSide.LOWER }
            locked = true
            focus = { InputFocusSide.LOWER }
        }
        assertEquals(SwapResult.FOCUS_LOCKED, swap(f))
        assertEquals(0, f.requests)
    }

    @Test fun reverseDirectionUnknownLockBehavesUnlocked() {
        val f = Fake().apply {
            preFocus = { InputFocusSide.LOWER }
            locked = null
            focus = { if (it.requests == 0) InputFocusSide.LOWER else InputFocusSide.UPPER }
        }
        assertEquals(SwapResult.MOVED, swap(f))
        assertEquals(listOf("B" to 0), f.requestLog)
    }

    @Test fun lockAppearingAfterRetryIsReportedInBothDirections() {
        for (reverse in listOf(false, true)) {
            val f = Fake().apply {
                if (reverse) preFocus = { InputFocusSide.LOWER }
                val wrong = if (reverse) InputFocusSide.LOWER else InputFocusSide.UPPER
                focus = { wrong }
                onRequest = { it.locked = true }
            }
            assertEquals(SwapResult.FOCUS_LOCKED, swap(f))
            assertEquals(1, f.requests)
        }
    }

    @Test fun rejectedRequestStillChecksFinalLock() {
        val f = Fake().apply {
            preFocus = { InputFocusSide.LOWER }
            focus = { InputFocusSide.LOWER }
            requestOk = false
            onRequest = { it.locked = true }
        }
        assertEquals(SwapResult.FOCUS_LOCKED, swap(f))
    }
}
