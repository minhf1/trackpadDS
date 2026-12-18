package com.minxf1.ayn_thor_bottom_screen_power_tool

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Settings hidden from the UI must keep their keys, defaults and backup handling. */
class LegacyBackupTest {
    @Test fun hiddenSettingsKeepTheirKeysAndDefaults() {
        assertEquals("auto_focus_primary_on_touch", Flag.AUTO_FOCUS_PRIMARY_ON_TOUCH.key)
        assertEquals("trackpad_click_multitouch", Flag.TRACKPAD_CLICK_MULTITOUCH.key)
        assertEquals("scroll_sensitivity", FloatSetting.SCROLL_SENSITIVITY.key)
        assertEquals("show_swap_btn", Flag.SHOW_SWAP_BTN.key)
        assertEquals("nav_swap", Control.SWAP.positionKey)
        assertEquals("mirror_toggle", MirrorControl.EXIT.positionKey)
    }

    @Test fun legacyBackupValuesOfHiddenSettingsStillRestore() {
        assertEquals(true, preferenceValue(Stores.UI, "auto_focus_primary_on_touch", true))
        assertEquals(false, preferenceValue(Stores.UI, "trackpad_click_multitouch", false))
        assertEquals(3f, preferenceValue(Stores.UI, "scroll_sensitivity", 3))
        assertEquals(2.5f, preferenceValue(Stores.UI, "scroll_sensitivity", "2.5"))
        assertEquals(4f, preferenceValue(Stores.UI, "scroll_sensitivity", 40))
        assertEquals(true, preferenceValue(Stores.UI, "show_swap_btn", true))
        assertEquals(false, preferenceValue(Stores.MIRROR, "drag_enabled", false))
        assertEquals(1139, preferenceValue(Stores.POSITIONS, "nav_zoom_out_x", 1139L))
        assertEquals(516, preferenceValue(Stores.POSITIONS, "nav_zoom_out_y", 516.0))
    }

    @Test fun legacyBackupsWithOriginalConflictingPositionsKeepStoredValues() {
        // Value parsing never rewrites positions; migration is a separate step that needs the seed target.
        assertEquals(516, preferenceValue(Stores.POSITIONS, "nav_zoom_in_y", 516))
        val target = SeedConfig.ints("floating_positions")
        assertTrue(LayoutMigration.fixes(mapOf("nav_zoom_in_x" to 0, "nav_zoom_in_y" to 516), target).isNotEmpty())
    }

    @Test fun unknownLegacyKeysAreStillPreserved() {
        assertEquals("x", preferenceValue(Stores.UI, "some_old_key", "x"))
        assertEquals(7, preferenceValue(Stores.LEGACY_SIZES, "pad_size_w", 7))
    }

    @Test fun mirrorExitControlStaysFirstAndOnlyExitIsHidden() {
        assertEquals(MirrorControl.EXIT, MirrorControl.entries.first { it.slot == 0 })
        assertEquals(4, MirrorControl.entries.filter { it != MirrorControl.EXIT }.size)
    }
}
