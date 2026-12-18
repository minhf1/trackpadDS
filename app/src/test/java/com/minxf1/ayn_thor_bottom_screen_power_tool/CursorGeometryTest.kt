package com.minxf1.ayn_thor_bottom_screen_power_tool

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CursorGeometryTest {
    private fun assertRect(r: CursorRect, l: Float, t: Float, w: Float, h: Float) {
        assertEquals(l, r.left, 0.001f)
        assertEquals(t, r.top, 0.001f)
        assertEquals(w, r.width, 0.001f)
        assertEquals(h, r.height, 0.001f)
    }

    @Test
    fun squareImageFillsSquareBox() = assertRect(CursorGeometry.fit(40, 40, 512, 512), 0f, 0f, 40f, 40f)

    @Test
    fun wideImageIsLetterboxedVertically() =
        assertRect(CursorGeometry.fit(40, 40, 200, 100), 0f, 10f, 40f, 20f)

    @Test
    fun tallImageIsPillarboxedHorizontally() =
        assertRect(CursorGeometry.fit(40, 40, 100, 200), 10f, 0f, 20f, 40f)

    @Test
    fun smallImageScalesUp() = assertRect(CursorGeometry.fit(48, 48, 16, 8), 0f, 12f, 48f, 24f)

    @Test
    fun invalidSizesGiveEmptyRect() {
        assertRect(CursorGeometry.fit(0, 40, 10, 10), 0f, 0f, 0f, 0f)
        assertRect(CursorGeometry.fit(40, 40, 0, 10), 0f, 0f, 0f, 0f)
        assertRect(CursorGeometry.fit(40, -1, 10, 10), 0f, 0f, 0f, 0f)
    }

    @Test
    fun hotspotMapsRelativeToImageRectNotBox() {
        val r = CursorGeometry.fit(40, 40, 200, 100) // image occupies y 10..30
        assertEquals(0f, CursorGeometry.hotspotX(r, 0f), 0.001f)
        assertEquals(40f, CursorGeometry.hotspotX(r, 1f), 0.001f)
        assertEquals(10f, CursorGeometry.hotspotY(r, 0f), 0.001f)
        assertEquals(20f, CursorGeometry.hotspotY(r, 0.5f), 0.001f)
        assertEquals(30f, CursorGeometry.hotspotY(r, 1f), 0.001f)
    }

    @Test
    fun hotspotIsClampedToImage() {
        val r = CursorGeometry.fit(40, 40, 100, 200)
        assertEquals(10f, CursorGeometry.hotspotX(r, -3f), 0.001f)
        assertEquals(30f, CursorGeometry.hotspotX(r, 7f), 0.001f)
    }

    @Test
    fun hotspotScalesWithResize() {
        val small = CursorGeometry.fit(24, 24, 100, 100)
        val large = CursorGeometry.fit(96, 96, 100, 100)
        assertEquals(6f, CursorGeometry.hotspotX(small, 0.25f), 0.001f)
        assertEquals(24f, CursorGeometry.hotspotX(large, 0.25f), 0.001f)
    }

    @Test
    fun cursorSettingsKeysAreClassifiedAsCursorRefresh() {
        assertEquals(PrefRefresh.CURSOR, PrefRefresh.classify(CURSOR_ASSET_KEY))
        assertEquals(PrefRefresh.CURSOR, PrefRefresh.classify(CURSOR_REVISION_KEY))
        assertEquals(PrefRefresh.CURSOR, PrefRefresh.classify(IntSetting.CURSOR_SIZE_DP.key))
        val cursorKeys = IntSetting.entries.filter {
            it.key.startsWith("cursor_") && it != IntSetting.CURSOR_FADE_TIMEOUT_MS
        }
        assertTrue(cursorKeys.all { PrefRefresh.classify(it.key) == PrefRefresh.CURSOR })
    }

    @Test
    fun sizeSettingRangeAndDefault() {
        assertEquals(36, IntSetting.CURSOR_SIZE_DP.default)
        assertEquals(12..96, IntSetting.CURSOR_SIZE_DP.range)
    }
}
