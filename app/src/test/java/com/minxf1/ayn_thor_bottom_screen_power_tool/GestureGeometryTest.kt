package com.minxf1.ayn_thor_bottom_screen_power_tool

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GestureGeometryTest {
    private fun plan(zoomIn: Boolean, x: Float = 500f, y: Float = 400f, w: Int = 1000, h: Int = 800, pct: Int = 100) =
        GestureGeometry.pinchPlan(x, y, w, h, zoomIn, pct)

    @Test
    fun zoomInSpreadsFingersLeftAndRight() {
        val p = assertNotNull(plan(true))
        assertTrue(p.leftStartX < p.rightStartX)
        assertTrue(p.leftEndX < p.leftStartX)
        assertTrue(p.rightEndX > p.rightStartX)
        assertEquals(400f, p.y, 0f)
    }

    @Test
    fun zoomOutPinchesFingersTogether() {
        val p = assertNotNull(plan(false))
        assertTrue(p.leftEndX > p.leftStartX)
        assertTrue(p.rightEndX < p.rightStartX)
        assertTrue(p.leftEndX < p.rightEndX)
    }

    @Test
    fun zoomInAndOutAreReverses() {
        val a = assertNotNull(plan(true))
        val b = assertNotNull(plan(false))
        assertEquals(a.leftStartX, b.leftEndX, 0f)
        assertEquals(a.rightEndX, b.rightStartX, 0f)
    }

    @Test
    fun centerNearEdgeIsKeptInsideSafeBounds() {
        val p = assertNotNull(plan(true, x = 0f, y = 0f))
        assertEquals(GestureGeometry.PINCH_SAFE_MARGIN, p.y, 0f)
        assertTrue(p.leftStartX >= 0f && p.rightEndX <= 999f)
        val q = assertNotNull(plan(true, x = 5000f, y = 5000f))
        assertEquals(799f - GestureGeometry.PINCH_SAFE_MARGIN, q.y, 0f)
        assertTrue(q.rightEndX <= 999f)
    }

    @Test
    fun smallDisplayDoesNotThrowAndStaysInBounds() {
        for (size in listOf(1, 20, 56, 57, 58)) {
            val p = GestureGeometry.pinchPlan(10f, 10f, size, size, true, 100)
            if (p != null) {
                val max = (size - 1).toFloat()
                for (v in listOf(p.leftStartX, p.leftEndX, p.rightStartX, p.rightEndX)) {
                    assertTrue(v in 0f..max)
                }
                assertTrue(p.y in 0f..max)
            }
        }
    }

    @Test
    fun invalidDisplayReturnsNull() {
        assertNull(GestureGeometry.pinchPlan(1f, 1f, 0, 100, true, 100))
        assertNull(GestureGeometry.pinchPlan(1f, 1f, 100, -1, false, 100))
    }

    @Test
    fun strengthScalesRadiusWithinClamps() {
        val weak = assertNotNull(plan(true, pct = 1))
        val strong = assertNotNull(plan(true, pct = 1000))
        assertTrue(strong.rightEndX - strong.leftEndX > weak.rightEndX - weak.leftEndX)
        assertEquals(500f - 60f, weak.leftEndX, 0f)
        assertEquals(500f - 240f, strong.leftEndX, 0f)
    }

    @Test
    fun tapThresholdsAreExclusive() {
        assertTrue(GestureGeometry.isTap(99, 4f, -5f, 100, 10, false))
        assertFalse(GestureGeometry.isTap(100, 0f, 0f, 100, 10, false))
        assertFalse(GestureGeometry.isTap(50, 5f, 5f, 100, 10, false))
        assertFalse(GestureGeometry.isTap(50, 6f, 5f, 100, 10, false))
    }

    @Test
    fun multiTouchSuppressesTap() {
        assertFalse(GestureGeometry.isTap(10, 0f, 0f, 100, 10, true))
    }

    private fun <T> assertNotNull(v: T?): T {
        org.junit.Assert.assertNotNull(v)
        return v!!
    }
}
