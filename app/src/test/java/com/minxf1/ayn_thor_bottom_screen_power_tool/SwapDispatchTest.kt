package com.minxf1.ayn_thor_bottom_screen_power_tool

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SwapDispatchTest {
    private class Fake : SwapBridgeCalls {
        val calls = mutableListOf<String>()
        var available = { _: Int -> false } // argument is the isAvailable call count
        var onWarm: () -> Unit = {}
        /** Runs inside the helper call, to model the apps moving. */
        var onRun: () -> Unit = {}
        var runOut: String? = "OK"
        private var probes = 0
        override fun isAvailable(): Boolean { calls += "isAvailable"; return available(++probes) }
        override fun warmUp() { calls += "warmUp"; onWarm() }
        override fun resolveHome(): String { calls += "home"; return "home.pkg" }
        var focusArg: String? = null
        override fun run(home: String, focus: String): String? {
            calls += "run"; focusArg = focus; onRun(); return runOut
        }
    }

    /**
     * Accessibility host after a root swap. [side] is the physical side holding focus. The helper
     * moves apps but never moves [side]; only a foreground request does.
     */
    private class HostFake(var upper: String?, var lower: String?, var side: InputFocusSide) : SwapHost {
        private val origUpper = upper
        private val origLower = lower
        var locked: Boolean? = false
        var connected = true
        var requestOk = true
        /** When false a successful request does not actually move focus. */
        var applies = true
        /** Runs at the moment of each foreground request, to observe elapsed virtual time. */
        var onRequest: () -> Unit = {}
        /** First N observations still show the original pair, as a late window snapshot would. */
        var staleReads = 0
        /** When set, both windows report isFocused and only this side reports active. */
        var dualActive: InputFocusSide? = null
        var reads = 0
        var launches = 0
        val requests = mutableListOf<Pair<String, Int>>()

        fun moveApps() { val t = upper; upper = lower; lower = t }

        override fun homePackages() = emptySet<String>()
        override fun topAppPackage(displayId: Int) = if (displayId == 0) upper else lower
        override fun canLaunchOnDisplay(pkg: String, displayId: Int) = false
        override fun launchOnDisplay(pkg: String, displayId: Int): Boolean { launches++; return false }
        override fun observeInputFocus(upperDisplayId: Int, lowerDisplayId: Int): InputFocusState {
            val stale = ++reads <= staleReads
            val dual = dualActive
            if (dual != null) {
                // Ambiguous focus: both windows isFocused, with a stale active hint on one side.
                return InputFocusResolver.resolve(
                    InputFocusDisplay(if (stale) origUpper else upper, true, dual == InputFocusSide.UPPER),
                    InputFocusDisplay(if (stale) origLower else lower, true, dual == InputFocusSide.LOWER),
                    locked
                )
            }
            return InputFocusResolver.resolve(
                InputFocusDisplay(if (stale) origUpper else upper, side == InputFocusSide.UPPER),
                InputFocusDisplay(if (stale) origLower else lower, side == InputFocusSide.LOWER),
                locked
            )
        }
        override fun isConnected() = connected
        override fun requestForeground(pkg: String, displayId: Int): Boolean {
            requests += pkg to displayId
            onRequest()
            if (requestOk && applies && (if (displayId == 0) upper else lower) == pkg) {
                side = if (displayId == 0) InputFocusSide.UPPER else InputFocusSide.LOWER
            }
            return requestOk
        }
    }

    private var lock: Boolean? = false
    private var onLockRead: () -> Unit = {}
    private var consent = true
    private var accessibility = SwapResult.MOVED
    private var accessibilityCalls = 0
    private var pauses = 0L
    private var host: HostFake? = null

    private fun dispatcher(fake: Fake, valid: Boolean = true) = SwapDispatch(
        primaryDisplayId = 0,
        consentNow = { consent },
        isDisplayValid = { valid },
        accessibilitySwap = { accessibilityCalls++; accessibility },
        bridge = fake,
        focusLocked = { calls.add("lock"); onLockRead(); lock },
        pause = { pauses += it },
        preFocus = { u, l -> preCalls += u to l; onPre(); pre },
        tracker = tracker,
        focusHost = { host },
        focusSleep = { pauses += it },
        focusNow = { pauses }
    )

    private val calls = mutableListOf<String>()

    // Pre-swap observation, separate from anything the swap does afterwards.
    private val preCalls = mutableListOf<Pair<Int, Int>>()
    private var pre: InputFocusState? = null
    private var onPre: () -> Unit = {}
    private var tracker = SwapFocusTracker()

    private fun state(upper: String?, lower: String?, side: InputFocusSide) = InputFocusResolver.resolve(
        InputFocusDisplay(upper, side != InputFocusSide.LOWER),
        InputFocusDisplay(lower, side != InputFocusSide.UPPER)
    )

    /** A root tap whose helper moves the apps and leaves focus on [stuck]. Pre focus is [preSide]. */
    private fun setup(
        upper: String, lower: String, preSide: InputFocusSide, stuck: InputFocusSide = preSide
    ): Fake {
        pre = state(upper, lower, preSide)
        val h = HostFake(upper, lower, stuck)
        host = h
        return rootFake().also { it.onRun = { h.moveApps() } }
    }

    /**
     * One consented root tap with a fresh dispatcher. Focus stays on the upper side after the
     * move, so the followed app is the one requested, or the app that moved up when none was.
     */
    private fun tap(fake: Fake, snapshot: InputFocusState?, out: String = "OK"): String? = runBlocking {
        pre = snapshot
        val h = HostFake(snapshot?.upper?.packageName, snapshot?.lower?.packageName, InputFocusSide.UPPER)
        host = h
        fake.onRun = { h.moveApps() }
        fake.runOut = out
        fake.focusArg = null
        dispatcher(fake).dispatch(1, true)
        h.requests.firstOrNull()?.first ?: h.upper
    }

    private fun rootFake() = Fake().also { it.available = { true } }

    @Test fun lowerFocusedAppGoesUpAndFocusIsRequestedAfterMove() = runBlocking {
        val fake = setup("A", "B", InputFocusSide.LOWER)
        assertEquals(SwapResult.MOVED, dispatcher(fake).dispatch(1, true))
        assertEquals("-1", fake.focusArg)
        assertEquals(listOf(0 to 1), preCalls)
        // The helper left focus on the lower side, which now holds A. B went up and must get focus.
        assertEquals(listOf("B" to 0), host!!.requests)
        assertEquals(InputFocusSide.UPPER, host!!.side)
        assertEquals(0, host!!.launches)
    }

    @Test fun preexistingWrongFocusIsCorrectedBeforeAnySleep() = runBlocking {
        val fake = setup("A", "B", InputFocusSide.LOWER)
        var pausesAtRequest = -1L
        host!!.onRequest = { pausesAtRequest = pauses }
        assertEquals(SwapResult.MOVED, dispatcher(fake).dispatch(1, true))
        assertEquals(0L, pausesAtRequest)
        assertEquals(0L, pauses)
        assertEquals(1, host!!.requests.size)
    }

    @Test fun correctionThatDoesNotTakeEffectPollsOnlyAfterRequestAndFails() = runBlocking {
        val fake = setup("A", "B", InputFocusSide.LOWER)
        host!!.applies = false
        var pausesAtRequest = -1L
        host!!.onRequest = { pausesAtRequest = pauses }
        assertEquals(SwapResult.FOCUS_FAILED, dispatcher(fake).dispatch(1, true))
        assertEquals(0L, pausesAtRequest)
        assertEquals(1, host!!.requests.size) // still only one correction
        assertEquals(PostSwapFocus.ROOT_FOCUS_WINDOW_MS, pauses)
    }

    @Test fun staleDualFocusAfterAcceptedRequestIsUnverifiedNotFailed() = runBlocking {
        val fake = setup("A", "B", InputFocusSide.LOWER)
        host!!.dualActive = InputFocusSide.LOWER // after the move the lower holds A, target is B upper
        assertEquals(SwapResult.FOCUS_UNVERIFIED, dispatcher(fake).dispatch(1, true))
        assertEquals(1, host!!.requests.size)
    }

    @Test fun acceptedRequestThatDoesNotMoveSingleFocusStillFails() = runBlocking {
        val fake = setup("A", "B", InputFocusSide.LOWER)
        host!!.applies = false
        assertEquals(SwapResult.FOCUS_FAILED, dispatcher(fake).dispatch(1, true))
    }

    @Test fun returnLegFollowsSameAppDespiteStaleActiveHint() = runBlocking {
        val fake = setup("A", "B", InputFocusSide.UPPER)
        host!!.dualActive = InputFocusSide.UPPER // stale: A moved down but the upper still reads active
        assertEquals(SwapResult.FOCUS_UNVERIFIED, dispatcher(fake).dispatch(1, true))
        // Return leg: B over A, both focused, stale active still says upper. A stays followed.
        val stale = InputFocusResolver.resolve(InputFocusDisplay("B", true, true), InputFocusDisplay("A", true, false))
        assertEquals("A", tracker.choose(SwapPlan("B", "A"), 0, 1, stale))
        // A unique isFocused still wins over the memo.
        assertEquals("B", tracker.choose(SwapPlan("B", "A"), 0, 1, state("B", "A", InputFocusSide.UPPER)))
    }

    @Test fun upperFocusedAppGoesDownAndFocusIsRequestedAfterMove() = runBlocking {
        val fake = setup("A", "B", InputFocusSide.UPPER)
        assertEquals(SwapResult.MOVED, dispatcher(fake).dispatch(1, true))
        assertEquals("-1", fake.focusArg)
        assertEquals(listOf("A" to 1), host!!.requests)
        assertEquals(InputFocusSide.LOWER, host!!.side)
        assertEquals(0, host!!.launches)
    }

    @Test fun alreadyFocusedTargetIsNotRequestedAgain() = runBlocking {
        val fake = setup("A", "B", InputFocusSide.LOWER, stuck = InputFocusSide.UPPER)
        assertEquals(SwapResult.MOVED, dispatcher(fake).dispatch(1, true))
        assertTrue(host!!.requests.isEmpty())
        assertEquals(0, host!!.launches)
    }

    @Test fun lockedBeforeLeavesFocusAndSurfacesLocked() = runBlocking {
        val fake = setup("A", "B", InputFocusSide.LOWER)
        lock = true
        assertEquals(SwapResult.FOCUS_LOCKED, dispatcher(fake).dispatch(1, true))
        assertEquals("-1", fake.focusArg)
        assertEquals(0, host!!.reads)
        assertTrue(host!!.requests.isEmpty())
    }

    @Test fun lockAppearingDuringRunWins() = runBlocking {
        val fake = setup("A", "B", InputFocusSide.LOWER)
        val move = fake.onRun
        fake.onRun = { move(); lock = true }
        assertEquals(SwapResult.FOCUS_LOCKED, dispatcher(fake).dispatch(1, true))
        assertEquals(0, host!!.reads)
        assertTrue(host!!.requests.isEmpty())
    }

    @Test fun hostSeeingExplicitLockWinsWithoutRequest() = runBlocking {
        val fake = setup("A", "B", InputFocusSide.LOWER)
        host!!.locked = true
        assertEquals(SwapResult.FOCUS_LOCKED, dispatcher(fake).dispatch(1, true))
        assertTrue(host!!.requests.isEmpty())
    }

    @Test fun helperReportedLockWinsWithoutFocus() = runBlocking {
        val fake = setup("A", "B", InputFocusSide.LOWER)
        fake.runOut = "OK FOCUS_LOCKED"
        assertEquals(SwapResult.FOCUS_LOCKED, dispatcher(fake).dispatch(1, true))
        assertEquals(0, host!!.reads)
    }

    @Test fun unknownLockIsTreatedAsUnlocked() = runBlocking {
        val fake = setup("A", "B", InputFocusSide.UPPER)
        lock = null
        host!!.locked = null
        assertEquals(SwapResult.MOVED, dispatcher(fake).dispatch(1, true))
        assertEquals(listOf("A" to 1), host!!.requests)
    }

    @Test fun helperFocusFailStillRunsSharedFocus() = runBlocking {
        val fake = setup("A", "B", InputFocusSide.UPPER)
        fake.runOut = "OK FOCUS_FAIL"
        assertEquals(SwapResult.MOVED, dispatcher(fake).dispatch(1, true))
        assertEquals(1, host!!.requests.size)
    }

    @Test fun failedForegroundRequestReportsFocusFailedAndClearsMemory() = runBlocking {
        val fake = setup("A", "B", InputFocusSide.UPPER)
        host!!.requestOk = false
        assertEquals(SwapResult.FOCUS_FAILED, dispatcher(fake).dispatch(1, true))
        assertEquals(1, host!!.requests.size) // one bounded correction only
        assertEquals(0, host!!.launches)
        // Memory cleared: with an ambiguous pre snapshot the former upper app is followed again.
        assertEquals("B", tap(rootFake(), state("B", "A", InputFocusSide.UNKNOWN)))
    }

    @Test fun failedBlockedRecoveredOrUnavailableNeverTouchFocus() = runBlocking {
        for (out in listOf("ERR RECOVERED", "boom", null)) {
            val fake = setup("A", "B", InputFocusSide.LOWER)
            fake.runOut = out
            val expected = if (out == "ERR RECOVERED") SwapResult.RECOVERED else SwapResult.FAILED
            assertEquals(expected, dispatcher(fake).dispatch(1, true))
            assertEquals(0, host!!.reads)
            assertTrue(host!!.requests.isEmpty())
        }
        val unavailable = setup("A", "B", InputFocusSide.LOWER).also { it.available = { false } }
        assertEquals(SwapResult.UNAVAILABLE, dispatcher(unavailable).dispatch(1, true))
        assertEquals(0, host!!.reads)
    }

    @Test fun changedAppsAfterMoveAreNotForegrounded() = runBlocking {
        val fake = setup("A", "B", InputFocusSide.LOWER)
        val move = fake.onRun
        fake.onRun = { move(); host!!.lower = "X" } // a third party took the lower display
        assertEquals(SwapResult.FAILED, dispatcher(fake).dispatch(1, true))
        assertTrue(host!!.requests.isEmpty())
        assertEquals(0, host!!.launches)
    }

    @Test fun lateSnapshotSettlesBeforeFocusIsChecked() = runBlocking {
        val fake = setup("A", "B", InputFocusSide.LOWER)
        host!!.staleReads = 3
        assertEquals(SwapResult.MOVED, dispatcher(fake).dispatch(1, true))
        assertEquals(listOf("B" to 0), host!!.requests)
        assertTrue(pauses >= 3 * PostSwapFocus.POLL_MS) // waited out the stale reads first
    }

    @Test fun neverUpdatingSnapshotIsBoundedAndUnverifiedWithoutForeground() = runBlocking {
        val fake = setup("A", "B", InputFocusSide.LOWER)
        host!!.staleReads = Int.MAX_VALUE
        assertEquals(SwapResult.FOCUS_UNVERIFIED, dispatcher(fake).dispatch(1, true))
        assertTrue(host!!.requests.isEmpty())
        assertEquals(PostSwapFocus.ROOT_FOCUS_WINDOW_MS, pauses)
    }

    @Test fun missingServiceOrSnapshotOrDisconnectedIsUnverified() = runBlocking {
        val noHost = setup("A", "B", InputFocusSide.LOWER)
        host = null
        assertEquals(SwapResult.FOCUS_UNVERIFIED, dispatcher(noHost).dispatch(1, true))

        val disconnected = setup("A", "B", InputFocusSide.LOWER)
        host!!.connected = false
        assertEquals(SwapResult.FOCUS_UNVERIFIED, dispatcher(disconnected).dispatch(1, true))
        assertEquals(0, host!!.reads)

        val noPre = setup("A", "B", InputFocusSide.LOWER)
        pre = null
        assertEquals(SwapResult.FOCUS_UNVERIFIED, dispatcher(noPre).dispatch(1, true))
        assertEquals(0, host!!.reads)
        assertEquals("-1", noPre.focusArg)
    }

    @Test fun consentRevokedAfterRunSkipsFocus() = runBlocking {
        val fake = setup("A", "B", InputFocusSide.LOWER)
        val move = fake.onRun
        fake.onRun = { move(); consent = false }
        assertEquals(SwapResult.FOCUS_UNVERIFIED, dispatcher(fake).dispatch(1, true))
        assertEquals(0, host!!.reads)
        assertTrue(host!!.requests.isEmpty())
    }

    @Test fun accessibilityModeNeverUsesRootFocusHostOrBridge() = runBlocking {
        val fake = setup("A", "B", InputFocusSide.LOWER)
        dispatcher(fake).dispatch(1, false)
        assertEquals(1, accessibilityCalls)
        assertEquals(0, host!!.reads)
        assertTrue(fake.calls.isEmpty())
    }

    @Test fun unreadablePreSnapshotIsUnverifiedAndClearsMemory() = runBlocking {
        val fake = rootFake()
        pre = null
        host = HostFake("A", "B", InputFocusSide.LOWER)
        assertEquals(SwapResult.FOCUS_UNVERIFIED, dispatcher(fake).dispatch(1, true))
        pre = state(null, "B", InputFocusSide.UNKNOWN)
        assertEquals(SwapResult.FOCUS_UNVERIFIED, dispatcher(fake).dispatch(1, true))
        assertEquals("-1", fake.focusArg)
        assertEquals(0, host!!.reads)
    }

    @Test fun ambiguousRoundTripUsesSameTrackerAcrossFreshDispatchers() {
        val fake = rootFake()
        // Both screens report focus. The first swap defaults to the former upper app A.
        assertEquals("A", tap(fake, state("A", "B", InputFocusSide.UNKNOWN)))
        // A is now lower and goes back up.
        assertEquals("A", tap(fake, state("B", "A", InputFocusSide.UNKNOWN)))
        // A is upper again and goes down.
        assertEquals("A", tap(fake, state("A", "B", InputFocusSide.UNKNOWN)))
    }

    @Test fun clearPreSnapshotBeatsRememberedApp() {
        val fake = rootFake()
        assertEquals("A", tap(fake, state("A", "B", InputFocusSide.UNKNOWN)))
        // The user moved focus to B (now upper) by hand: follow B down.
        assertEquals("B", tap(fake, state("B", "A", InputFocusSide.UPPER)))
    }

    @Test fun changedPairOrPositionsFallBackToFormerUpper() {
        val next = listOf(
            state("A", "B", InputFocusSide.UNKNOWN), // old pair, but not in the post-swap positions
            state("D", "B", InputFocusSide.UNKNOWN), // new upper app
            state("B", "D", InputFocusSide.UNKNOWN) // new lower app
        )
        for (snapshot in next) {
            tracker = SwapFocusTracker()
            val fake = rootFake()
            // B had focus on the lower display and went up. Memory now says B.
            assertEquals("B", tap(fake, state("A", "B", InputFocusSide.LOWER)))
            assertEquals(snapshot.upper!!.packageName, tap(fake, snapshot))
        }
    }

    @Test fun failureOrLockClearsMemory() {
        val fake = rootFake()
        for (bad in listOf("OK FOCUS_LOCKED", "ERR RECOVERED", "boom")) {
            tracker.reset() // each case is independent of the previous iteration's memory
            assertEquals("A", tap(fake, state("A", "B", InputFocusSide.UNKNOWN)))
            tap(fake, state("B", "A", InputFocusSide.UNKNOWN), bad)
            // Memory would say A (lower, going up). It was cleared, so the former upper B goes down.
            assertEquals("B", tap(fake, state("B", "A", InputFocusSide.UNKNOWN)))
        }
    }

    @Test fun lockedTapClearsMemory() {
        val fake = rootFake()
        assertEquals("A", tap(fake, state("A", "B", InputFocusSide.UNKNOWN)))
        lock = true
        tap(fake, state("B", "A", InputFocusSide.UNKNOWN))
        lock = false
        assertEquals("B", tap(fake, state("B", "A", InputFocusSide.UNKNOWN)))
    }

    @Test fun noPreSnapshotWithoutOptInOrWhenUnavailable() = runBlocking {
        dispatcher(Fake()).dispatch(1, false)
        dispatcher(Fake()).dispatch(1, true) // never available
        assertTrue(preCalls.isEmpty())
    }

    @Test fun consentRevokedDuringPreSnapshotSkipsRun() = runBlocking {
        val fake = rootFake()
        onPre = { consent = false }
        assertEquals(SwapResult.UNAVAILABLE, dispatcher(fake).dispatch(1, true))
        assertEquals(listOf(0 to 1), preCalls)
        assertTrue("run" !in fake.calls)
        assertNull(fake.focusArg)
    }

    @Test fun revokedConsentLeavesMemoryUntouched() = runBlocking {
        val fake = rootFake()
        assertEquals("A", tap(fake, state("A", "B", InputFocusSide.UNKNOWN)))
        onPre = { consent = false }
        pre = state("B", "A", InputFocusSide.UNKNOWN)
        dispatcher(fake).dispatch(1, true)
        onPre = {}
        consent = true
        assertEquals("A", tap(fake, state("B", "A", InputFocusSide.UNKNOWN)))
    }

    @Test fun lockStateKeepsOtherResults() = runBlocking {
        for (state in listOf(true, false, null)) {
            lock = state
            val fake = rootFake()
            fake.runOut = "ERR RECOVERED"
            assertEquals(SwapResult.RECOVERED, dispatcher(fake).dispatch(1, true))
            fake.runOut = null
            assertEquals(SwapResult.FAILED, dispatcher(fake).dispatch(1, true))
        }
    }

    @Test fun lockReadAfterHomeAndBeforeRun() = runBlocking {
        val fake = rootFake()
        dispatcher(fake).dispatch(1, true)
        assertEquals(listOf("lock"), calls)
        assertEquals(listOf("isAvailable", "home", "run"), fake.calls)
    }

    @Test fun lockReadAgainAfterRunWhenFocusIsPossible() = runBlocking {
        val fake = setup("A", "B", InputFocusSide.UPPER)
        dispatcher(fake).dispatch(1, true)
        assertEquals(listOf("lock", "lock"), calls)
    }

    @Test fun noLockReadWhenNotRootOrNotAvailable() = runBlocking {
        dispatcher(Fake()).dispatch(1, false)
        dispatcher(Fake()).dispatch(1, true)
        assertTrue(calls.isEmpty())
    }

    @Test fun revokedAfterLockReadSkipsRun() = runBlocking {
        val fake = rootFake()
        onLockRead = { consent = false }
        assertEquals(SwapResult.UNAVAILABLE, dispatcher(fake).dispatch(1, true))
        assertTrue("run" !in fake.calls)
        assertNull(fake.focusArg)
    }

    @Test fun constructionAndDisabledTapTouchNoBridge() = runBlocking {
        val fake = Fake()
        val d = dispatcher(fake)
        assertTrue(fake.calls.isEmpty())
        assertEquals(SwapResult.MOVED, d.dispatch(1, rootOptIn = false))
        assertTrue(fake.calls.isEmpty())
    }

    @Test fun failedAccessibilityDoesNotProbeBridge() = runBlocking {
        val fake = Fake()
        accessibility = SwapResult.UNAVAILABLE
        assertEquals(SwapResult.UNAVAILABLE, dispatcher(fake).dispatch(1, false))
        assertTrue(fake.calls.isEmpty())
    }

    @Test fun invalidOrPrimaryTargetStopsBeforeAnyMode() = runBlocking {
        val fake = Fake()
        assertEquals(SwapResult.UNAVAILABLE, dispatcher(fake).dispatch(0, true))
        assertEquals(SwapResult.UNAVAILABLE, dispatcher(fake, valid = false).dispatch(1, true))
        assertTrue(fake.calls.isEmpty())
        assertEquals(0, accessibilityCalls)
    }

    @Test fun consentEnabledAfterTapStaysAccessibility() = runBlocking {
        val fake = Fake()
        consent = false
        val optIn = consent // captured at tap
        consent = true // queued change before the coroutine runs
        dispatcher(fake).dispatch(1, optIn)
        assertEquals(1, accessibilityCalls)
        assertTrue(fake.calls.isEmpty())
    }

    @Test fun consentRevokedAfterTapNeitherProbesNorFallsBack() = runBlocking {
        val fake = Fake()
        val optIn = consent
        consent = false
        assertEquals(SwapResult.UNAVAILABLE, dispatcher(fake).dispatch(1, optIn))
        assertTrue(fake.calls.isEmpty())
        assertEquals(0, accessibilityCalls)
    }

    @Test fun revokedDuringWarmUpStopsWithoutRun() = runBlocking {
        val fake = Fake()
        fake.onWarm = { consent = false }
        assertEquals(SwapResult.UNAVAILABLE, dispatcher(fake).dispatch(1, true))
        assertEquals(listOf("isAvailable", "warmUp"), fake.calls)
        assertEquals(0, accessibilityCalls)
    }

    @Test fun revokedAfterHomeResolvedSkipsRun() = runBlocking {
        val fake = Fake()
        fake.available = { true }
        val d = SwapDispatch(0, { consent }, { true }, { SwapResult.MOVED },
            object : SwapBridgeCalls by fake {
                override fun resolveHome(): String { consent = false; return fake.resolveHome() }
            }, { lock }, { })
        assertEquals(SwapResult.UNAVAILABLE, d.dispatch(1, true))
        assertTrue("run" !in fake.calls)
    }

    @Test fun alreadyAvailableSkipsWarmUpAndRunsHelperWithoutFocus() = runBlocking {
        val fake = Fake()
        fake.available = { true }
        // No pre snapshot: the move is done but focus cannot be chosen.
        assertEquals(SwapResult.FOCUS_UNVERIFIED, dispatcher(fake).dispatch(1, true))
        assertEquals(listOf("isAvailable", "home", "run"), fake.calls)
        assertEquals("-1", fake.focusArg)
    }

    @Test fun warmUpThenAvailableSucceeds() = runBlocking {
        val fake = Fake()
        fake.available = { it >= 3 }
        fake.runOut = "OK FOCUS_LOCKED"
        assertEquals(SwapResult.FOCUS_LOCKED, dispatcher(fake).dispatch(1, true))
        assertEquals(1, fake.calls.count { it == "warmUp" })
        assertEquals(0, accessibilityCalls)
    }

    @Test fun neverAvailableTimesOutWithoutFallback() = runBlocking {
        val fake = Fake()
        assertEquals(SwapResult.UNAVAILABLE, dispatcher(fake).dispatch(1, true))
        assertEquals(SwapDispatch.WARM_WAIT_MS, pauses)
        assertTrue("run" !in fake.calls)
        assertEquals(0, accessibilityCalls)
    }

    @Test fun nullOutputFailsAndParsesResults() = runBlocking {
        val fake = Fake()
        fake.available = { true }
        fake.runOut = null
        assertEquals(SwapResult.FAILED, dispatcher(fake).dispatch(1, true))
        assertEquals(SwapResult.RECOVERED, SwapDispatch.parse("ERR RECOVERED"))
        assertEquals(SwapResult.FOCUS_FAILED, SwapDispatch.parse("OK FOCUS_FAIL"))
        assertEquals(SwapResult.FAILED, SwapDispatch.parse("boom"))
    }

    @Test fun parseIsStrictAboutProtocolTokens() {
        assertEquals(SwapResult.FAILED, SwapDispatch.parse("ERR UNRECOVERED"))
        assertEquals(SwapResult.FAILED, SwapDispatch.parse("ERR unrelated RECOVERED"))
        assertEquals(SwapResult.FAILED, SwapDispatch.parse("boom RECOVERED"))
        assertEquals(SwapResult.FAILED, SwapDispatch.parse("RECOVERED"))
        assertEquals(SwapResult.FAILED, SwapDispatch.parse("OKAY"))
        assertEquals(SwapResult.FAILED, SwapDispatch.parse("OKAY FOCUS_LOCKED"))
        assertEquals(SwapResult.FAILED, SwapDispatch.parse(""))
        assertEquals(SwapResult.MOVED, SwapDispatch.parse("OK"))
        assertEquals(SwapResult.MOVED, SwapDispatch.parse("OK legitimate"))
        assertEquals(SwapResult.MOVED, SwapDispatch.parse("OK NOT_FOCUS_FAIL_X"))
        assertEquals(SwapResult.RECOVERED, SwapDispatch.parse("ERR RECOVERED"))
        assertEquals(SwapResult.RECOVERED, SwapDispatch.parse("ERR RECOVERED extra"))
        assertEquals(SwapResult.FOCUS_LOCKED, SwapDispatch.parse("OK FOCUS_LOCKED"))
        assertEquals(SwapResult.FOCUS_FAILED, SwapDispatch.parse("OK FOCUS_FAIL"))
    }
}
