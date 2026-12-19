package com.minxf1.ayn_thor_bottom_screen_power_tool

import org.junit.Assert.assertEquals
import org.junit.Test

class SwapFocusTrackerTest {
    private fun state(upper: String?, lower: String?, side: InputFocusSide) = InputFocusResolver.resolve(
        InputFocusDisplay(upper, side != InputFocusSide.LOWER),
        InputFocusDisplay(lower, side != InputFocusSide.UPPER)
    )

    private val ab = SwapPlan("A", "B")
    private val ba = SwapPlan("B", "A")
    private val ambiguous = state("A", "B", InputFocusSide.UNKNOWN)

    @Test fun defaultsToFormerUpperWithoutAnyInformation() {
        val t = SwapFocusTracker()
        assertEquals("A", t.choose(ab, 0, 1, null))
        assertEquals("A", t.choose(ab, 0, 1, ambiguous))
    }

    @Test fun uniqueMatchingFocusWins() {
        val t = SwapFocusTracker()
        assertEquals("A", t.choose(ab, 0, 1, state("A", "B", InputFocusSide.UPPER)))
        assertEquals("B", t.choose(ab, 0, 1, state("A", "B", InputFocusSide.LOWER)))
    }

    @Test fun focusFromOtherPackagesIsIgnored() {
        val t = SwapFocusTracker()
        assertEquals("A", t.choose(ab, 0, 1, state("A", "X", InputFocusSide.LOWER)))
        assertEquals("A", t.choose(ab, 0, 1, state("X", "B", InputFocusSide.LOWER)))
        assertEquals("A", t.choose(ab, 0, 1, state(null, "B", InputFocusSide.LOWER)))
    }

    @Test fun memoryReusedOnlyForSamePairPositionsAndDisplays() {
        val t = SwapFocusTracker()
        t.completed(ab, 0, 1, "A") // now B over A
        assertEquals("A", t.choose(ba, 0, 1, state("B", "A", InputFocusSide.UNKNOWN)))
        assertEquals("B", t.choose(ba, 0, 2, state("B", "A", InputFocusSide.UNKNOWN))) // other display
        assertEquals("B", t.choose(ba, 1, 0, state("B", "A", InputFocusSide.UNKNOWN)))
        assertEquals("A", t.choose(ab, 0, 1, ambiguous)) // not in the expected positions
        assertEquals("C", t.choose(SwapPlan("C", "A"), 0, 1, null))
    }

    private val staleDual = InputFocusResolver.resolve(
        InputFocusDisplay("B", true, true), InputFocusDisplay("A", true, false)
    )

    @Test fun unverifiedMemoBeatsStaleActiveHintWhenBothFocused() {
        val t = SwapFocusTracker()
        t.completed(ab, 0, 1, "A", unverified = true)
        assertEquals("A", t.choose(ba, 0, 1, staleDual)) // hint alone would pick B
    }

    @Test fun verifiedMemoDoesNotOverrideActiveHint() {
        val t = SwapFocusTracker()
        t.completed(ab, 0, 1, "A")
        assertEquals("B", t.choose(ba, 0, 1, staleDual))
    }

    @Test fun uniqueFocusBeatsUnverifiedMemo() {
        val t = SwapFocusTracker()
        t.completed(ab, 0, 1, "A", unverified = true)
        assertEquals("B", t.choose(ba, 0, 1, state("B", "A", InputFocusSide.UPPER)))
    }

    @Test fun unverifiedMemoScopedToExactPairAndDisplays() {
        val t = SwapFocusTracker()
        t.completed(ab, 0, 1, "A", unverified = true)
        assertEquals("B", t.choose(ba, 0, 2, staleDual))
        val other = InputFocusResolver.resolve(InputFocusDisplay("B", true, true), InputFocusDisplay("C", true, false))
        assertEquals("B", t.choose(SwapPlan("B", "C"), 0, 1, other))
    }

    @Test fun resetForgetsMemory() {
        val t = SwapFocusTracker()
        t.completed(ab, 0, 1, "A")
        t.reset()
        assertEquals("B", t.choose(ba, 0, 1, state("B", "A", InputFocusSide.UNKNOWN)))
    }

    @Test fun trackersDoNotShareState() {
        val first = SwapFocusTracker()
        first.completed(ab, 0, 1, "A")
        assertEquals("B", SwapFocusTracker().choose(ba, 0, 1, null))
    }
}
