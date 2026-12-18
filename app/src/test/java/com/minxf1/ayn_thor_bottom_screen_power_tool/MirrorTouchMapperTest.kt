package com.minxf1.ayn_thor_bottom_screen_power_tool

import org.junit.Assert.*
import org.junit.Test

class MirrorTouchMapperTest {
    // 1000x500 cast at offset (100, 50) mapping to a 2000x1000 primary display.
    private val cast = MirrorCastRect(100f, 50f, 1000f, 500f)

    private fun map(x: Float, y: Float) = MirrorTouchMapper.map(x, y, cast, 2000, 1000)

    @Test
    fun centerMapsToPrimaryCenter() {
        val p = map(600f, 300f)
        assertEquals(1000f, p.x, 0.001f)
        assertEquals(500f, p.y, 0.001f)
        assertFalse(p.outsideX)
        assertFalse(p.outsideY)
    }

    @Test
    fun topLeftCornerMapsToOrigin() {
        val p = map(100f, 50f)
        assertEquals(0f, p.x, 0.001f)
        assertEquals(0f, p.y, 0.001f)
        assertFalse(p.outsideX)
        assertFalse(p.outsideY)
    }

    @Test
    fun bottomRightCornerClampsToLastPixel() {
        val p = map(1100f, 550f)
        assertEquals(1999f, p.x, 0.001f)
        assertEquals(999f, p.y, 0.001f)
        assertFalse(p.outsideX)
        assertFalse(p.outsideY)
    }

    @Test
    fun beforeTopLeftIsOutsideAndClampedToZero() {
        val p = map(-20f, 10f)
        assertEquals(0f, p.x, 0.001f)
        assertEquals(0f, p.y, 0.001f)
        assertTrue(p.outsideX)
        assertTrue(p.outsideY)
    }

    @Test
    fun beyondBottomRightIsOutsideAndClampedToLastPixel() {
        val p = map(5000f, 5000f)
        assertEquals(1999f, p.x, 0.001f)
        assertEquals(999f, p.y, 0.001f)
        assertTrue(p.outsideX)
        assertTrue(p.outsideY)
    }

    @Test
    fun outsideOnOneAxisOnly() {
        val p = map(50f, 300f)
        assertTrue(p.outsideX)
        assertFalse(p.outsideY)
        assertEquals(0f, p.x, 0.001f)
        assertEquals(500f, p.y, 0.001f)
    }

    @Test
    fun offsetIsSubtractedBeforeScaling() {
        val p = map(350f, 175f)
        assertEquals(500f, p.x, 0.001f)
        assertEquals(250f, p.y, 0.001f)
    }

    @Test
    fun degenerateCastAndPrimaryDoNotDivideByZeroOrGoNegative() {
        val p = MirrorTouchMapper.map(5f, 5f, MirrorCastRect(0f, 0f, 0f, 0f), 0, 0)
        assertEquals(0f, p.x, 0.001f)
        assertEquals(0f, p.y, 0.001f)
        assertTrue(p.outsideX)
        assertTrue(p.outsideY)
    }
}
