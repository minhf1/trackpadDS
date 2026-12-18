package com.minxf1.ayn_thor_bottom_screen_power_tool

import kotlin.math.abs

/** Pure gesture math kept free of Android types so it can run in host tests. */
object GestureGeometry {
    const val PINCH_SAFE_MARGIN = 28f

    /** Horizontal two-finger pinch. Left/right are relative to the center, y is shared. */
    data class PinchPlan(
        val y: Float,
        val leftStartX: Float,
        val leftEndX: Float,
        val rightStartX: Float,
        val rightEndX: Float
    )

    /**
     * Coerces [value] into [margin, max - margin]. When the range is empty (small display)
     * it falls back to the midpoint of [0, max] instead of throwing.
     */
    fun safeCoerce(value: Float, max: Float, margin: Float): Float {
        val upper = max - margin
        return if (upper < margin) (max / 2f).coerceAtLeast(0f) else value.coerceIn(margin, upper)
    }

    /** Returns null when the display is invalid or the gesture would not move either finger. */
    fun pinchPlan(
        x: Float,
        y: Float,
        displayW: Int,
        displayH: Int,
        zoomIn: Boolean,
        strengthPct: Int
    ): PinchPlan? {
        if (displayW <= 0 || displayH <= 0) return null
        val maxX = (displayW - 1).toFloat()
        val maxY = (displayH - 1).toFloat()
        val cx = safeCoerce(x, maxX, PINCH_SAFE_MARGIN)
        val cy = safeCoerce(y, maxY, PINCH_SAFE_MARGIN)

        val minDim = minOf(displayW, displayH).toFloat()
        val strength = strengthPct / 100f
        val smallRadius = ((minDim * 0.05f) * strength).coerceIn(22f, 96f)
        val largeRadius = ((minDim * 0.14f) * strength).coerceIn(60f, 240f)
        val startRadius = if (zoomIn) smallRadius else largeRadius
        val endRadius = if (zoomIn) largeRadius else smallRadius

        val leftStartX = (cx - startRadius).coerceIn(0f, maxX)
        val rightStartX = (cx + startRadius).coerceIn(0f, maxX)
        val leftEndX = (cx - endRadius).coerceIn(0f, maxX)
        val rightEndX = (cx + endRadius).coerceIn(0f, maxX)
        if (leftStartX == leftEndX && rightStartX == rightEndX) return null
        return PinchPlan(cy, leftStartX, leftEndX, rightStartX, rightEndX)
    }

    /**
     * A release is a tap when it is fast and short, and the touch never became multi-touch.
     * [multiTouchSeen] suppresses the stray tap that follows the final lift of a two-finger gesture.
     */
    fun isTap(
        elapsedMs: Long,
        dx: Float,
        dy: Float,
        timeoutMs: Int,
        distancePx: Int,
        multiTouchSeen: Boolean
    ): Boolean {
        if (multiTouchSeen) return false
        return elapsedMs < timeoutMs && abs(dx) + abs(dy) < distancePx
    }
}
