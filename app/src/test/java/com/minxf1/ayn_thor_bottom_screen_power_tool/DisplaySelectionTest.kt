package com.minxf1.ayn_thor_bottom_screen_power_tool

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DisplaySelectionTest {
    private fun display(id: Int, name: String, valid: Boolean = true, private: Boolean = false) =
        DisplayCandidate(id, name, valid, private)

    @Test fun builtInPhysicalBeatsVirtualAndExternal() {
        val picked = pickSecondaryDisplay(listOf(
            display(0, "Built-in Screen"),
            display(2, "mirror_primary", private = true),
            display(3, "HDMI Screen"),
            display(4, "Overlay #1", private = true),
            display(5, "Built-in Screen 2")
        ))
        assertEquals(5, picked?.id)
    }

    @Test fun neverReturnsDefaultInvalidOrMirrorDisplay() {
        assertNull(pickSecondaryDisplay(listOf(
            display(0, "Built-in Screen"),
            display(1, "Built-in Screen 2", valid = false),
            display(2, "mirror_primary")
        )))
    }

    @Test fun fallbackIsDeterministicRegardlessOfEnumerationOrder() {
        val displays = listOf(display(9, "Overlay #2"), display(4, "Overlay #1"), display(7, "HDMI Screen"))
        assertEquals(7, pickSecondaryDisplay(displays)?.id)
        assertEquals(7, pickSecondaryDisplay(displays.reversed())?.id)
        val virtualOnly = displays - displays[2]
        assertEquals(4, pickSecondaryDisplay(virtualOnly)?.id)
        assertEquals(4, pickSecondaryDisplay(virtualOnly.reversed())?.id)
    }

    @Test fun unknownNamesRankBetweenBuiltInAndExternal() {
        assertEquals(3, pickSecondaryDisplay(listOf(display(2, "HDMI Screen"), display(3, "Display 3")))?.id)
    }
}
