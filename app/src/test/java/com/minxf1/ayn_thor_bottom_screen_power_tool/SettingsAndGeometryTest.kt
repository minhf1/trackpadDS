package com.minxf1.ayn_thor_bottom_screen_power_tool

import org.junit.Assert.*
import org.junit.Test

class SettingsAndGeometryTest {
    @Test fun preferencesHaveUniqueKeysAndDefaultsWithinBounds() {
        val keys = Flag.entries.map { it.key } + IntSetting.entries.map { it.key } +
            FloatSetting.entries.map { it.key }
        assertEquals(keys.size, keys.distinct().size)
        IntSetting.entries.forEach { assertTrue(it.key, it.default in it.range) }
        FloatSetting.entries.forEach { assertEquals(it.default, it.parse(null)) }
        assertEquals(MirrorControl.entries.size, MirrorControl.entries.map { it.positionKey }.distinct().size)
        assertEquals(MirrorControl.entries.size, MirrorControl.entries.map { it.slot }.distinct().size)
    }

    @Test fun legacyBackupNumbersConvertToTheConsumerType() {
        assertEquals(3f, preferenceValue(Stores.UI, "cursor_sensitivity", 3))
        assertEquals(3f, preferenceValue(Stores.UI, "cursor_sensitivity", "3"))
        assertEquals(50, preferenceValue(Stores.UI, "button_opacity", 50.0))
        assertEquals(100, preferenceValue(Stores.UI, "button_opacity", 500))
        assertEquals(459, preferenceValue(Stores.LEGACY_SIZES, "pad_size_w", 459L))
        assertEquals(784, preferenceValue(Stores.POSITIONS, "nav_auto_click_x", 784))
    }

    @Test fun invalidBackupsAreRejectedBeforeStorage() {
        for ((store, key, raw) in listOf(
            Triple(Stores.UI, "show_drag_btn", 1),
            Triple(Stores.UI, "cursor_sensitivity", "NaN"),
            Triple(Stores.UI, "trackpad_left_width", 123.5),
            Triple(Stores.MIRROR, "drag_enabled", "false"),
            Triple(Stores.POSITIONS, "pad_a_y", Long.MAX_VALUE)
        )) {
            assertTrue(key, runCatching { preferenceValue(store, key, raw) }.isFailure)
        }
    }

    @Test fun padKeysAndResizeHandlesStayPaired() {
        assertEquals("pad_a", Pad.RIGHT.positionKey)
        assertEquals("trackpad_right_width", Pad.RIGHT.widthKey)
        assertEquals("pad_b", Pad.LEFT.positionKey)
        assertEquals("trackpad_left_height", Pad.LEFT.heightKey)
        assertEquals(listOf(Corner.TOP_LEFT, Corner.BOTTOM_RIGHT), Pad.RIGHT.corners)
        assertEquals(listOf(Corner.TOP_RIGHT, Corner.BOTTOM_LEFT), Pad.LEFT.corners)
    }

    @Test fun resizingAnchorsTheOppositeCornerAndClampsToScreen() {
        val box = Box(200, 100, 500, 500)
        for (corner in Corner.entries) {
            for (dx in listOf(-2000, -10, 0, 10, 2000)) {
                for (dy in listOf(-2000, -10, 0, 10, 2000)) {
                    val result = box.resize(corner, dx, dy, 277, 1240, 1080)
                    assertTrue(result.width >= 277 && result.height >= 277)
                    assertTrue(result.x >= 0 && result.y >= 0)
                    assertTrue(result.x + result.width <= 1240 && result.y + result.height <= 1080)
                    if (corner.left) assertEquals(700, result.x + result.width) else assertEquals(200, result.x)
                    if (corner.top) assertEquals(600, result.y + result.height) else assertEquals(100, result.y)
                }
            }
        }
    }

    @Test fun bothPadsUseOneBoundedCursor() {
        val original = PointerBus.get()
        try {
            PointerBus.setDisplaySize(1920, 1080)
            PointerBus.set(200f, 200f)
            PointerBus.moveBy(40f * FloatSetting.CURSOR_SENSITIVITY.default, 0f)
            assertEquals(380f, PointerBus.get().x)
            PointerBus.moveBy(5000f, -5000f)
            assertEquals(1919f, PointerBus.get().x)
            assertEquals(0f, PointerBus.get().y)
        } finally {
            PointerBus.setDisplaySize(original.displayW, original.displayH)
            PointerBus.set(original.x, original.y)
        }
    }
}
