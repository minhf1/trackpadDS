package com.minxf1.ayn_thor_bottom_screen_power_tool

import org.junit.Assert.assertEquals
import org.junit.Test

class CursorEditorMathTest {
    @Test
    fun normalizeMapsPointInsideImageRectAndClamps() {
        val rect = CursorRect(left = 10f, top = 20f, width = 100f, height = 50f)
        assertEquals(0.5f, CursorEditorMath.normalize(60f, 10f, rect.width), 0.0001f)
        assertEquals(0f, CursorEditorMath.normalize(-30f, 10f, rect.width), 0f)
        assertEquals(1f, CursorEditorMath.normalize(500f, 10f, rect.width), 0f)
        assertEquals(0f, CursorEditorMath.normalize(5f, 0f, 0f), 0f)
    }

    @Test
    fun nudgeMovesOnePixelAndStaysInRange() {
        assertEquals(0.51f, CursorEditorMath.nudge(0.5f, 1, 100), 0.0001f)
        assertEquals(0f, CursorEditorMath.nudge(0f, -1, 100), 0f)
        assertEquals(1f, CursorEditorMath.nudge(1f, 1, 100), 0f)
        assertEquals(0.5f, CursorEditorMath.nudge(0.5f, 1, 0), 0.0001f)
    }

    @Test
    fun percentRoundsForReadout() {
        assertEquals(50, CursorEditorMath.percent(0.5f))
        assertEquals(0, CursorEditorMath.percent(-1f))
        assertEquals(100, CursorEditorMath.percent(2f))
    }

    @Test
    fun displayNameDropsExtensionAndFallsBack() {
        assertEquals("arrow", CursorEditorMath.cleanName("arrow.png", "Cursor"))
        assertEquals("my.cursor", CursorEditorMath.cleanName("my.cursor.svg", "Cursor"))
        assertEquals("Cursor", CursorEditorMath.cleanName("  ", "Cursor"))
        assertEquals("Cursor", CursorEditorMath.cleanName(null, "Cursor"))
        assertEquals(".png", CursorEditorMath.cleanName(".png", "Cursor"))
    }
}
