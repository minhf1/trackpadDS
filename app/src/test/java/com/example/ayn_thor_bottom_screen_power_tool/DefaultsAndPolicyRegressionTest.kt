package com.example.ayn_thor_bottom_screen_power_tool

import android.view.Surface
import com.minxf1.ayn_thor_bottom_screen_power_tool.Control
import com.minxf1.ayn_thor_bottom_screen_power_tool.Flag
import com.minxf1.ayn_thor_bottom_screen_power_tool.MirrorControl
import com.minxf1.ayn_thor_bottom_screen_power_tool.OverlayPolicy
import com.minxf1.ayn_thor_bottom_screen_power_tool.PointerBus
import com.minxf1.ayn_thor_bottom_screen_power_tool.RotationUtil
import com.minxf1.ayn_thor_bottom_screen_power_tool.Stores
import com.minxf1.ayn_thor_bottom_screen_power_tool.preferenceValue
import com.minxf1.ayn_thor_bottom_screen_power_tool.SeedConfig
import org.junit.Assert.*
import org.junit.Test

/**
 * Host regression tests covering the bundled seed, default controls, overlay policy combinations
 * and rotation mapping.
 */
class DefaultsAndPolicyRegressionTest {
    private fun sections(): Map<String, Map<String, Any>> = SeedConfig.sections

    @Test fun seedDeclaresVersionAndKnownSectionsOnly() {
        assertTrue(SeedConfig.version >= 1)
        val found = sections()
        assertEquals(setOf(Stores.UI, Stores.POSITIONS, Stores.MIRROR), found.keys)
        found.forEach { (store, values) -> assertTrue(store, values.isNotEmpty()) }
    }

    @Test fun everySeedValueIsAcceptedByBackupValidation() {
        for ((store, values) in sections()) {
            for ((key, raw) in values) {
                val result = runCatching { preferenceValue(store, key, raw) }
                assertTrue("$store/$key=$raw rejected: ${result.exceptionOrNull()}", result.isSuccess)
            }
        }
    }

    @Test fun seedPositionsNameRealControlsAndFitThorScreens() {
        val positions = sections().getValue(Stores.POSITIONS)
        val known = (Control.entries.map { it.positionKey } + listOf("pad_a", "pad_b", "light_primary"))
            .flatMap { listOf("${it}_x", "${it}_y") }.toSet()
        for ((key, value) in positions) {
            assertTrue("Unknown seeded position $key", key in known)
            // Largest Thor display edge is the 1920x1080 upper panel (light_primary lives there).
            val limit = if (key.endsWith("_x")) 1919 else 1079
            assertTrue("$key=$value", value is Int && value in 0..limit)
            val partner = if (key.endsWith("_x")) key.dropLast(2) + "_y" else key.dropLast(2) + "_x"
            assertTrue("$key has no matching axis", partner in positions)
        }
        val mirror = sections().getValue(Stores.MIRROR)
        val mirrorKeys = MirrorControl.entries.flatMap { listOf("${it.positionKey}_x", "${it.positionKey}_y") }
        for (key in mirror.keys) assertTrue("Unknown mirror key $key", key in mirrorKeys + "drag_enabled")
        assertEquals(false, mirror["drag_enabled"])
    }

    @Test fun freshInstallHidesOnlyNavigationSwapAndTaskView() {
        val hiddenByDefault = Control.entries.filterNot { it.setting.default }.toSet()
        assertEquals(setOf(Control.NAVIGATION, Control.SWAP, Control.TASK_VIEW), hiddenByDefault)
        assertFalse(Flag.SHOW_NAV_BUTTONS.default)
        assertTrue(Flag.SHOW_TRACKPAD_LEFT.default && Flag.SHOW_TRACKPAD_RIGHT.default)
        val fresh = OverlayPolicy().refresh { it.default }
        assertTrue("Navigation group visible without the toggle", fresh.navigation)
        assertTrue(fresh.showPads)
        assertFalse(fresh.showHeaders)
        val visible = Control.entries.filter { fresh.includes(it, it.setting.default) }
        assertTrue(Control.NAVIGATION !in visible && Control.SWAP !in visible && Control.TASK_VIEW !in visible)
        assertTrue(Control.BACK in visible && Control.STOP in visible && Control.AUTO_CLICK in visible)
        assertFalse(fresh.padTouchable(false))
        assertTrue(fresh.padTouchable(true))
    }

    @Test fun overlayPolicyInvariantsHoldForEveryBlackoutAndClickThroughCombination() {
        for (bits in 0 until 128) {
            fun bit(n: Int) = bits shr n and 1 == 1
            val p = OverlayPolicy(
                hidden = bit(0), manualPassThrough = bit(1), disableWhenHidden = bit(2),
                blackout = bit(3), keepControls = bit(4), hideLowerBulb = bit(5), upperBulb = bit(6)
            )
            val passThrough = p.manualPassThrough || (p.hidden && p.disableWhenHidden)
            val blind = p.blackout && p.keepControls
            val label = p.toString()
            assertEquals(label, !passThrough, p.padTouchable(true))
            assertFalse(label, p.padTouchable(false))
            assertEquals(label, !p.hidden && !blind, p.showPads)
            assertEquals(label, p.blackout && p.hideLowerBulb && p.upperBulb, p.showUpperBulb)
            // The hide control is always the escape hatch from click-through.
            assertTrue(label, p.buttonTouchable(Control.HIDE))
            for (control in Control.entries) {
                val visible = p.buttonVisible(control)
                val expected = when {
                    passThrough -> control == Control.HIDE
                    !visible && control in setOf(Control.DRAG, Control.NAVIGATION, Control.STOP) -> false
                    else -> true
                }
                assertEquals("$label $control", expected, p.buttonTouchable(control))
            }
            // Blackout without keepControls never leaves the lower bulb as the only visible control.
            if (!blind && !p.hidden) assertTrue(label, Control.entries.all { p.buttonVisible(it) })
            if (blind) assertEquals(label, !p.hideLowerBulb, p.buttonVisible(Control.LIGHT))
        }
    }

    @Test fun refreshDropsPassThroughAndHiddenWhenTheHideControlIsDisabled() {
        val stuck = OverlayPolicy(hidden = true, manualPassThrough = true)
        val refreshed = stuck.refresh { it != Flag.SHOW_HIDE_BTN && it.default }
        assertFalse(refreshed.hidden)
        assertFalse(refreshed.manualPassThrough)
        assertTrue(refreshed.padTouchable(true))
    }

    @Test fun trackpadDeltasMapForEveryPrimaryRotation() {
        assertEquals(10f to 20f, RotationUtil.mapDeltaForRotation(Surface.ROTATION_90, 10f, 20f))
        assertEquals(-20f to 10f, RotationUtil.mapDeltaForRotation(Surface.ROTATION_0, 10f, 20f))
        assertEquals(20f to -10f, RotationUtil.mapDeltaForRotation(Surface.ROTATION_180, 10f, 20f))
        assertEquals(-10f to -20f, RotationUtil.mapDeltaForRotation(Surface.ROTATION_270, 10f, 20f))
        assertEquals(10f to 20f, RotationUtil.mapDeltaForRotation(99, 10f, 20f))
        for (rotation in listOf(Surface.ROTATION_0, Surface.ROTATION_90, Surface.ROTATION_180, Surface.ROTATION_270)) {
            val (x, y) = RotationUtil.mapDeltaForRotation(rotation, 3f, 4f)
            assertEquals(25f, x * x + y * y, 0.001f)
        }
    }

    @Test fun cursorMovementClampsAtEveryEdgeWithoutMovingOnPreview() {
        val original = PointerBus.get()
        try {
            PointerBus.setDisplaySize(1920, 1080)
            PointerBus.set(5f, 5f)
            assertEquals(0f to 0f, PointerBus.computeMoveBy(-50f, -50f))
            assertEquals(5f, PointerBus.get().x, 0f)
            PointerBus.moveBy(-50f, -50f)
            assertEquals(0f, PointerBus.get().x, 0f)
            assertEquals(0f, PointerBus.get().y, 0f)
            PointerBus.moveBy(99999f, 99999f)
            assertEquals(1919f, PointerBus.get().x, 0f)
            assertEquals(1079f, PointerBus.get().y, 0f)
            PointerBus.setDisplaySize(800, 600)
            assertEquals(799f, PointerBus.get().x, 0f)
            assertEquals(599f, PointerBus.get().y, 0f)
        } finally {
            PointerBus.setDisplaySize(original.displayW, original.displayH)
            PointerBus.set(original.x, original.y)
        }
    }

    @Test fun ghostCursorTracksAndClearsDragOrigin() {
        try {
            PointerBus.setGhostCursor(12f, 34f)
            assertEquals(com.minxf1.ayn_thor_bottom_screen_power_tool.GhostCursorState(12f, 34f, true), PointerBus.getGhostCursor())
        } finally {
            PointerBus.clearGhostCursor()
        }
        assertFalse(PointerBus.getGhostCursor().active)
    }
}
