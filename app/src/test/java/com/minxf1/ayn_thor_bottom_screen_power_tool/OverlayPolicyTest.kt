package com.minxf1.ayn_thor_bottom_screen_power_tool

import org.junit.Assert.*
import org.junit.Test

class OverlayPolicyTest {
    @Test fun removingRecoveryControlsClearsInaccessibleModes() {
        val enabled = setOf(Flag.DRAG_MODE_ENABLED, Flag.HIDE_FLOATING_DISABLE_COMPONENT)
        val current = OverlayPolicy(hidden = true, manualPassThrough = true, editing = true)
        val refreshed = current.refresh { it in enabled }
        assertTrue(refreshed.navigation)
        assertFalse(refreshed.editing)
        assertFalse(refreshed.hidden)
        assertTrue(refreshed.padTouchable(true))
    }

    @Test fun everySettingsRefreshRespectsManualPassThrough() {
        val current = OverlayPolicy(manualPassThrough = true)
        for (changed in Flag.entries.filterNot { it == Flag.SHOW_HIDE_BTN }) {
            val result = current.refresh { if (it == changed) !it.default else it.default }
            assertFalse(changed.key, result.padTouchable(true))
            for (control in Control.entries) {
                assertEquals(control.name, control == Control.HIDE, result.buttonTouchable(control))
            }
        }
    }

    @Test fun settingsRefreshCannotRestoreTouchDuringPassThrough() {
        for (nav in listOf(false, true)) {
            val policy = OverlayPolicy(navigation = nav, manualPassThrough = true)
            assertFalse(policy.padTouchable(enabled = true))
            assertFalse(policy.buttonTouchable(Control.STOP))
            assertTrue(policy.buttonTouchable(Control.HIDE))
        }
        assertFalse(OverlayPolicy().padTouchable(enabled = false))
    }

    @Test fun hideCanDisableInputWithoutInvertingManualPassThrough() {
        val hidden = OverlayPolicy(hidden = true, disableWhenHidden = true)
        assertFalse(hidden.padTouchable(true))
        assertTrue(hidden.buttonTouchable(Control.HIDE))
        assertTrue(hidden.copy(hidden = false).padTouchable(true))
        assertFalse(hidden.copy(manualPassThrough = true).padTouchable(true))
        assertFalse(hidden.copy(manualPassThrough = true, hidden = false).padTouchable(true))
    }

    @Test fun blackoutRetainsBlindInputAndRecovery() {
        val dark = OverlayPolicy(blackout = true, keepControls = true, hideLowerBulb = true, upperBulb = true)
        assertTrue(dark.showUpperBulb)
        assertFalse(dark.buttonVisible(Control.MIRROR))
        assertTrue(dark.buttonTouchable(Control.MIRROR))
        assertTrue(dark.padTouchable(true))
        assertFalse(dark.buttonTouchable(Control.STOP))
        assertTrue(dark.copy(hideLowerBulb = false).buttonVisible(Control.LIGHT))
        assertFalse(dark.copy(hideLowerBulb = false).showUpperBulb)
    }

    @Test fun navigationGroupAndHeadersAreComplementary() {
        val collapsed = OverlayPolicy(navigation = false)
        assertTrue(collapsed.showHeaders)
        assertFalse(collapsed.copy(hidden = true).showHeaders)
        assertFalse(collapsed.includes(Control.BACK, true))
        assertTrue(collapsed.includes(Control.CLICK, true))
        assertFalse(collapsed.includes(Control.CLICK, false))
    }

    @Test fun controlsHaveUniqueStableKeysAndFitThorByDefault() {
        val controls = Control.entries
        assertEquals(17, controls.size)
        assertEquals(controls.size, controls.map { it.positionKey }.distinct().size)
        assertEquals(controls.size, controls.map { it.setting }.distinct().size)
        for (control in controls) {
            val (x, y) = control.fallbackPosition(1240, 1080, 101, 37, 18)
            assertTrue(x in 0..1139 && y in 0..979)
        }
    }

    @Test fun freshInstallValuesAndLegacyNumbers() {
        assertEquals(100, IntSetting.TRACKPAD_CLICK_TIMEOUT_MS.default)
        assertEquals(10, IntSetting.TRACKPAD_CLICK_DISTANCE_PX.default)
        assertEquals(200, IntSetting.ZOOM_GESTURE_STRENGTH_PCT.default)
        assertEquals(200, IntSetting.ZOOM_GESTURE_DURATION_MS.default)
        assertFalse(Flag.SHOW_NAV_BUTTONS.default)
        assertFalse(Flag.SHOW_SWAP_BTN.default)
        assertTrue(Flag.CURSOR_USE_POINTER_SHAPE.default)
        assertEquals(100, IntSetting.CURSOR_EDGE_OPACITY.clamp(200))
        val sensitivity = FloatSetting.CURSOR_SENSITIVITY
        assertEquals(3f, sensitivity.parse(3L))
        assertEquals(2.5f, sensitivity.parse("2.5"))
        assertEquals(6f, sensitivity.parse(100))
        assertEquals(4.5f, sensitivity.parse("NaN"))
    }
}
