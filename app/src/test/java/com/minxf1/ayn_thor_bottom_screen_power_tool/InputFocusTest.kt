package com.minxf1.ayn_thor_bottom_screen_power_tool

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class InputFocusTest {
    private fun d(focused: Boolean = false, pkg: String? = "p", active: Boolean = false) =
        InputFocusDisplay(pkg, focused, active)

    @Test fun bothFocusedActiveUpperWins() {
        assertEquals(InputFocusSide.UPPER, InputFocusResolver.resolve(d(true, active = true), d(true)).side)
    }

    @Test fun bothFocusedActiveLowerWins() {
        assertEquals(InputFocusSide.LOWER, InputFocusResolver.resolve(d(true), d(true, active = true)).side)
    }

    @Test fun bothFocusedBothActiveUnknown() {
        assertEquals(
            InputFocusSide.UNKNOWN,
            InputFocusResolver.resolve(d(true, active = true), d(true, active = true)).side
        )
    }

    private fun bothActive(root: String?, upperPkg: String? = "u", lowerPkg: String? = "l") =
        InputFocusResolver.resolve(
            d(true, upperPkg, true), d(true, lowerPkg, true), activeRootPackage = root
        ).side

    @Test fun rootPackageBreaksBothActiveTie() {
        assertEquals(InputFocusSide.UPPER, bothActive("u"))
        assertEquals(InputFocusSide.LOWER, bothActive("l"))
    }

    @Test fun rootPackageAmbiguousStaysUnknown() {
        assertEquals(InputFocusSide.UNKNOWN, bothActive(null))
        assertEquals(InputFocusSide.UNKNOWN, bothActive(""))
        assertEquals(InputFocusSide.UNKNOWN, bothActive("x"))
        assertEquals(InputFocusSide.UNKNOWN, bothActive("same", "same", "same"))
        assertEquals(InputFocusSide.UNKNOWN, bothActive("u", null, null))
    }

    @Test fun rootPackageNeverOverridesFocusOrUniqueActive() {
        assertEquals(
            InputFocusSide.LOWER,
            InputFocusResolver.resolve(d(false, "u", true), d(true, "l"), activeRootPackage = "u").side
        )
        assertEquals(
            InputFocusSide.UPPER,
            InputFocusResolver.resolve(d(true, "u", true), d(true, "l"), activeRootPackage = "l").side
        )
        // Not both active: root package is ignored.
        assertEquals(
            InputFocusSide.UNKNOWN,
            InputFocusResolver.resolve(d(true, "u"), d(true, "l"), activeRootPackage = "u").side
        )
        // Not both focused: root package is ignored.
        assertEquals(
            InputFocusSide.UNKNOWN,
            InputFocusResolver.resolve(d(false, "u", true), d(false, "l", true), activeRootPackage = "u").side
        )
    }

    @Test fun activeAloneNeverTrusted() {
        assertEquals(InputFocusSide.UNKNOWN, InputFocusResolver.resolve(d(active = true), d()).side)
        assertEquals(InputFocusSide.UNKNOWN, InputFocusResolver.resolve(d(), d(active = true)).side)
    }

    @Test fun uniqueFocusBeatsConflictingActive() {
        assertEquals(InputFocusSide.UPPER, InputFocusResolver.resolve(d(true), d(active = true)).side)
        assertEquals(InputFocusSide.LOWER, InputFocusResolver.resolve(d(active = true), d(true)).side)
    }

    @Test fun singleFocusedUpper() {
        assertEquals(InputFocusSide.UPPER, InputFocusResolver.resolve(d(true), d()).side)
    }

    @Test fun singleFocusedLower() {
        assertEquals(InputFocusSide.LOWER, InputFocusResolver.resolve(d(), d(true)).side)
    }

    @Test fun bothFocusedUnknown() {
        assertEquals(InputFocusSide.UNKNOWN, InputFocusResolver.resolve(d(true), d(true)).side)
    }

    @Test fun noneFocusedUnknown() {
        assertEquals(InputFocusSide.UNKNOWN, InputFocusResolver.resolve(d(), d()).side)
    }

    @Test fun missingDisplays() {
        assertEquals(InputFocusSide.UNKNOWN, InputFocusResolver.resolve(null, null).side)
        // One window alone never classifies a side.
        assertEquals(InputFocusSide.UNKNOWN, InputFocusResolver.resolve(null, d(true)).side)
        assertEquals(InputFocusSide.UNKNOWN, InputFocusResolver.resolve(d(true), null).side)
    }

    @Test fun lockParse() {
        assertEquals(true, ScreenFocusLock.parse(1))
        assertEquals(false, ScreenFocusLock.parse(0))
        assertNull(ScreenFocusLock.parse(2))
        assertNull(ScreenFocusLock.parse(-1))
        assertNull(ScreenFocusLock.parse(null))
    }

    @Test fun lockCarriedIndependentlyOfSide() {
        val locked = InputFocusResolver.resolve(d(), d(true), focusLocked = true)
        assertEquals(true, locked.focusLocked)
        assertEquals(InputFocusSide.LOWER, locked.side)
        assertNull(InputFocusResolver.resolve(d(), d()).focusLocked)
    }
}
