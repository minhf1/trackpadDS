package com.minxf1.ayn_thor_bottom_screen_power_tool

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayOpacityTest {
    private val box = Box(0, 0, 100, 100)
    private val threshold = 0.8f

    @Test
    fun stackedWindowsStayWithinCombinedThreshold() {
        for (depth in 2..18) {
            val limits = OverlayOpacity.limits(List(depth) { box }, threshold)
            val combined = combinedOpacity(limits)
            assertTrue("Depth $depth combined to $combined", combined <= threshold)
            assertEquals(threshold, combined, 0.00001f)
        }
    }

    @Test
    fun disjointButtonsOverTheSamePadOnlyRequireTwoWindowLimits() {
        val left = Box(5, 10, 20, 20)
        val right = Box(75, 10, 20, 20)
        val limits = OverlayOpacity.limits(listOf(box, left, right), threshold)
        val expected = OverlayOpacity.limits(listOf(box, left), threshold).first()
        assertEquals(List(3) { expected }, limits)
    }

    @Test
    fun windowsUseTheirOwnMaximumOverlapDepth() {
        val otherPad = Box(50, 0, 100, 100)
        val center = Box(60, 10, 20, 20)
        val left = Box(5, 10, 20, 20)
        val limits = OverlayOpacity.limits(listOf(box, otherPad, center, left), threshold)
        assertEquals(List(3) { limits.first() }, limits.take(3))
        assertTrue(limits.last() > limits.first())
        assertTrue(combinedOpacity(limits.take(3)) <= threshold)
        assertTrue(combinedOpacity(listOf(limits.first(), limits.last())) <= threshold)
    }

    @Test
    fun touchingEdgesAndEmptyWindowsDoNotCountAsOverlaps() {
        val boxes = listOf(box, Box(100, 0, 50, 50), Box(0, 100, 50, 50),
            Box(20, 20, 0, 100), Box(20, 20, 100, -1))
        assertEquals(List(boxes.size) { threshold }, OverlayOpacity.limits(boxes, threshold))
    }

    @Test
    fun clampsThresholdAndAllowsFullOpacityAtOne() {
        val boxes = listOf(box, box)
        assertEquals(listOf(0f, 0f), OverlayOpacity.limits(boxes, -0.1f))
        assertEquals(listOf(1f, 1f), OverlayOpacity.limits(boxes, 1f))
        assertEquals(listOf(1f, 1f), OverlayOpacity.limits(boxes, 1.1f))
    }

    private fun combinedOpacity(limits: List<Float>): Float =
        limits.fold(0f) { combined, alpha -> 1f - (1f - combined) * (1f - alpha) }
}
